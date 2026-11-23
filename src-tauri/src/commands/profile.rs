use chrono::{DateTime, Utc};
use tauri::{AppHandle, Emitter, State};
use uuid::Uuid;

use crate::core::compiler::{compile_profile, controller_base_url, count_compiled_entities};
use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::profile::{download, store};
use crate::state::{
    AppState, CompiledProfilePreview, ControllerSource, CreateSubscriptionProfileInput,
    ImportLocalProfileInput, ProfileMeta, ProfileSourceKind, UpdateProfileInput,
};

#[tauri::command]
pub async fn list_profiles(state: State<'_, AppState>) -> AppResult<Vec<ProfileMeta>> {
    let _guard = state.profile_lock.lock().await;
    store::list_profiles(&state.paths).await
}

#[tauri::command]
pub async fn create_subscription_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    input: CreateSubscriptionProfileInput,
) -> AppResult<ProfileMeta> {
    let id = Uuid::new_v4().to_string();
    let proxy_port = *state.active_proxy_port.lock().await;

    let downloaded = download::download_subscription(
        &app,
        Some(&id),
        &input.url,
        &input.headers,
        &input.download_proxy,
        proxy_port,
    )
    .await?;

    download::emit_progress(
        &app,
        Some(&id),
        "validating",
        downloaded.yaml.len() as u64,
        None,
        None,
    );
    if let Err(e) = manager::validate_profile_yaml(&state, &downloaded.yaml).await {
        download::emit_progress(&app, Some(&id), "error", 0, None, Some(e.to_string()));
        return Err(e);
    }

    let profile_name = if input.name.trim().is_empty() {
        downloaded
            .filename
            .clone()
            .unwrap_or_else(|| "Subscription".to_string())
    } else {
        input.name
    };

    let activate = input.activate.unwrap_or(false);
    let auto_update = input.auto_update.unwrap_or(true);
    let update_interval_hours = input.update_interval_hours.or(downloaded.update_interval_hours);
    let meta = {
        let _guard = state.profile_lock.lock().await;
        store::insert_new_profile(
            &state.paths,
            Some(id.clone()),
            profile_name,
            ProfileSourceKind::Subscription,
            Some(input.url),
            input.headers,
            input.download_proxy,
            &downloaded.yaml,
            activate,
            downloaded.subscription_info,
            update_interval_hours,
            auto_update,
        )
        .await?
    };

    if meta.active {
        download::emit_progress(&app, Some(&id), "reloading", meta.byte_size, None, None);
        let _ = manager::reload_core_config(&app, &state).await;
    }

    crate::tray::rebuild_or_sync_tray(&app).await;
    download::emit_progress(&app, Some(&id), "done", meta.byte_size, None, None);
    Ok(meta)
}

#[tauri::command]
pub async fn import_local_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    input: ImportLocalProfileInput,
) -> AppResult<ProfileMeta> {
    let id = Uuid::new_v4().to_string();

    let yaml_content = match (input.content, input.file_path) {
        (Some(c), _) if !c.trim().is_empty() => c,
        (_, Some(path)) if !path.trim().is_empty() => tokio::fs::read_to_string(path).await?,
        _ => {
            return Err(AppError::InvalidInput(
                "Either filePath or content must be provided".to_string(),
            ))
        }
    };

    download::emit_progress(&app, Some(&id), "validating", yaml_content.len() as u64, None, None);
    if let Err(e) = manager::validate_profile_yaml(&state, &yaml_content).await {
        download::emit_progress(&app, Some(&id), "error", 0, None, Some(e.to_string()));
        return Err(e);
    }

    let activate = input.activate.unwrap_or(false);
    let meta = {
        let _guard = state.profile_lock.lock().await;
        store::insert_new_profile(
            &state.paths,
            Some(id.clone()),
            input.name,
            ProfileSourceKind::Local,
            None,
            std::collections::HashMap::new(),
            Default::default(),
            &yaml_content,
            activate,
            None,
            None,
            true,
        )
        .await?
    };

    if meta.active {
        download::emit_progress(&app, Some(&id), "reloading", meta.byte_size, None, None);
        let _ = manager::reload_core_config(&app, &state).await;
    }

    crate::tray::rebuild_or_sync_tray(&app).await;
    download::emit_progress(&app, Some(&id), "done", meta.byte_size, None, None);
    Ok(meta)
}

#[tauri::command]
pub async fn update_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    input: UpdateProfileInput,
) -> AppResult<ProfileMeta> {
    let meta = {
        let _guard = state.profile_lock.lock().await;
        store::update_profile_meta(&state.paths, input).await?
    };
    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(meta)
}

async fn refresh_profile_subscription_inner(
    app: &AppHandle,
    state: &AppState,
    id: &str,
) -> AppResult<ProfileMeta> {
    store::validate_profile_id(id)?;
    let (url, headers, download_proxy) = {
        let _guard = state.profile_lock.lock().await;
        let list = store::list_profiles(&state.paths).await?;
        let item = list
            .into_iter()
            .find(|p| p.id == id)
            .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", id)))?;

        let url = item
            .url
            .ok_or_else(|| AppError::Profile("Profile has no subscription URL".to_string()))?;
        (url, item.headers, item.download_proxy)
    };
    let proxy_port = *state.active_proxy_port.lock().await;

    let downloaded = download::download_subscription(
        app,
        Some(id),
        &url,
        &headers,
        &download_proxy,
        proxy_port,
    )
    .await?;

    download::emit_progress(
        app,
        Some(id),
        "validating",
        downloaded.yaml.len() as u64,
        None,
        None,
    );
    if let Err(e) = manager::validate_profile_yaml(state, &downloaded.yaml).await {
        download::emit_progress(app, Some(id), "error", 0, None, Some(e.to_string()));
        return Err(e);
    }

    let updated = {
        let _guard = state.profile_lock.lock().await;
        let mut list = store::list_profiles(&state.paths).await?;
        let idx = list
            .iter()
            .position(|p| p.id == id)
            .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", id)))?;

        let byte_size = store::write_profile_file_atomic(&state.paths, id, &downloaded.yaml).await?;
        list[idx].updated_at = Utc::now().to_rfc3339();
        list[idx].byte_size = byte_size;
        if downloaded.subscription_info.is_some() {
            list[idx].subscription_info = downloaded.subscription_info;
        }
        if list[idx].update_interval_hours.is_none() {
            list[idx].update_interval_hours = downloaded.update_interval_hours;
        }
        let updated = list[idx].clone();
        store::save_profiles_index(&state.paths, &list).await?;
        updated
    };

    if updated.active {
        download::emit_progress(app, Some(id), "reloading", updated.byte_size, None, None);
        let _ = manager::reload_core_config(app, state).await;
    }

    crate::tray::rebuild_or_sync_tray(app).await;
    download::emit_progress(app, Some(id), "done", updated.byte_size, None, None);
    Ok(updated)
}

#[tauri::command]
pub async fn refresh_profile_subscription(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
) -> AppResult<ProfileMeta> {
    refresh_profile_subscription_inner(&app, &state, &id).await
}

fn is_profile_due_for_auto_update(meta: &ProfileMeta, now: DateTime<Utc>) -> bool {
    if meta.source != ProfileSourceKind::Subscription || !meta.auto_update {
        return false;
    }
    let has_url = meta
        .url
        .as_deref()
        .map(str::trim)
        .is_some_and(|s| !s.is_empty());
    if !has_url {
        return false;
    }
    let interval_secs = meta.update_interval_hours.unwrap_or(24).max(1) * 3600;
    let Ok(updated_at) = DateTime::parse_from_rfc3339(&meta.updated_at) else {
        return false;
    };
    let elapsed = now.signed_duration_since(updated_at.with_timezone(&Utc));
    elapsed
        .to_std()
        .is_ok_and(|d| d >= std::time::Duration::from_secs(interval_secs))
}

pub async fn run_auto_update_due_profiles(app: &AppHandle, state: &AppState) -> usize {
    let auto_update_enabled = state.settings.lock().await.auto_update_profiles;
    if !auto_update_enabled {
        return 0;
    }

    let due_ids: Vec<String> = {
        let _guard = state.profile_lock.lock().await;
        match store::list_profiles(&state.paths).await {
            Ok(list) => {
                let now = Utc::now();
                list.into_iter()
                    .filter(|meta| is_profile_due_for_auto_update(meta, now))
                    .map(|meta| meta.id)
                    .collect()
            }
            Err(e) => {
                tracing::warn!("Auto-update failed to list profiles: {}", e);
                return 0;
            }
        }
    };

    let mut updated_count = 0usize;
    for id in due_ids {
        match refresh_profile_subscription_inner(app, state, &id).await {
            Ok(_) => {
                updated_count += 1;
            }
            Err(e) => {
                tracing::warn!("Auto-update failed for profile {}: {}", id, e);
            }
        }
    }

    if updated_count > 0 {
        let _ = app.emit(
            "profiles-updated",
            serde_json::json!({ "updated": updated_count }),
        );
    }

    updated_count
}

#[tauri::command]
pub async fn activate_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
) -> AppResult<ProfileMeta> {
    let meta = {
        let _guard = state.profile_lock.lock().await;
        store::activate_profile(&state.paths, &id).await?
    };
    let _ = manager::reload_core_config(&app, &state).await;
    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(meta)
}

#[tauri::command]
pub async fn delete_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
) -> AppResult<()> {
    {
        let _guard = state.profile_lock.lock().await;
        store::delete_profile(&state.paths, &id).await?;
    }
    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(())
}

#[tauri::command]
pub async fn read_profile_yaml(state: State<'_, AppState>, id: String) -> AppResult<String> {
    let _guard = state.profile_lock.lock().await;
    store::read_profile_yaml(&state.paths, &id).await
}

#[tauri::command]
pub async fn write_profile_yaml(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
    yaml_content: String,
) -> AppResult<ProfileMeta> {
    store::validate_profile_id(&id)?;
    manager::validate_profile_yaml(&state, &yaml_content).await?;

    let updated = {
        let _guard = state.profile_lock.lock().await;
        let mut list = store::list_profiles(&state.paths).await?;
        let idx = list
            .iter()
            .position(|p| p.id == id)
            .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", id)))?;

        let byte_size = store::write_profile_file_atomic(&state.paths, &id, &yaml_content).await?;
        list[idx].updated_at = Utc::now().to_rfc3339();
        list[idx].byte_size = byte_size;
        let updated = list[idx].clone();
        store::save_profiles_index(&state.paths, &list).await?;
        updated
    };

    if updated.active {
        let _ = manager::reload_core_config(&app, &state).await;
    }
    Ok(updated)
}

#[tauri::command]
pub async fn duplicate_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
    new_name: Option<String>,
) -> AppResult<ProfileMeta> {
    let meta = {
        let _guard = state.profile_lock.lock().await;
        store::duplicate_profile(&state.paths, &id, new_name).await?
    };
    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(meta)
}

#[tauri::command]
pub async fn export_profile_yaml(
    state: State<'_, AppState>,
    id: String,
    dest_path: String,
) -> AppResult<()> {
    let trimmed_dest = dest_path.trim();
    if trimmed_dest.is_empty() {
        return Err(AppError::InvalidInput(
            "Destination path cannot be empty".to_string(),
        ));
    }
    let yaml = {
        let _guard = state.profile_lock.lock().await;
        store::read_profile_yaml(&state.paths, &id).await?
    };
    tokio::fs::write(trimmed_dest, yaml.as_bytes()).await?;
    Ok(())
}

#[tauri::command]
pub async fn preview_compiled_profile(
    state: State<'_, AppState>,
    id: Option<String>,
) -> AppResult<CompiledProfilePreview> {
    let raw_yaml = {
        let _guard = state.profile_lock.lock().await;
        match id.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            Some(pid) => store::read_profile_yaml(&state.paths, pid).await?,
            None => store::read_active_profile_yaml(&state.paths).await?,
        }
    };
    let settings = state.settings.lock().await.clone();
    let compiled = compile_profile(&raw_yaml, &settings)?;
    let controller = match &settings.manual_controller {
        Some(manual) => {
            let mut c = manual.clone();
            c.source = ControllerSource::Manual;
            c
        }
        None => compiled.controller.clone(),
    };
    let controller_url = controller_base_url(&controller);
    let (rules_count, proxies_count, groups_count) = count_compiled_entities(&compiled.yaml);

    Ok(CompiledProfilePreview {
        yaml: compiled.yaml,
        proxy_port: compiled.proxy_port,
        controller_url,
        tun_enabled: compiled.tun_enabled,
        rules_count,
        proxies_count,
        groups_count,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::DownloadProxyConfig;
    use chrono::Duration;
    use std::collections::HashMap;

    fn sample_meta(hours_ago: i64) -> ProfileMeta {
        let now = Utc::now();
        ProfileMeta {
            id: "test-profile".to_string(),
            name: "Test".to_string(),
            source: ProfileSourceKind::Subscription,
            url: Some("https://example.com/sub".to_string()),
            headers: HashMap::new(),
            download_proxy: DownloadProxyConfig::default(),
            updated_at: (now - Duration::hours(hours_ago)).to_rfc3339(),
            active: true,
            byte_size: 128,
            subscription_info: None,
            update_interval_hours: None,
            auto_update: true,
        }
    }

    #[test]
    fn due_subscription_past_default_24h_is_due() {
        let now = Utc::now();
        let mut meta = sample_meta(25);
        meta.updated_at = (now - Duration::hours(25)).to_rfc3339();
        assert!(is_profile_due_for_auto_update(&meta, now));
    }

    #[test]
    fn recent_subscription_within_interval_is_not_due() {
        let now = Utc::now();
        let mut meta = sample_meta(1);
        meta.updated_at = (now - Duration::hours(1)).to_rfc3339();
        assert!(!is_profile_due_for_auto_update(&meta, now));
    }

    #[test]
    fn subscription_with_auto_update_disabled_is_not_due() {
        let now = Utc::now();
        let mut meta = sample_meta(25);
        meta.updated_at = (now - Duration::hours(25)).to_rfc3339();
        meta.auto_update = false;
        assert!(!is_profile_due_for_auto_update(&meta, now));
    }

    #[test]
    fn local_profile_is_never_due_for_auto_update() {
        let now = Utc::now();
        let mut meta = sample_meta(48);
        meta.updated_at = (now - Duration::hours(48)).to_rfc3339();
        meta.source = ProfileSourceKind::Local;
        assert!(!is_profile_due_for_auto_update(&meta, now));
    }

    #[test]
    fn subscription_with_empty_or_missing_url_is_not_due() {
        let now = Utc::now();
        let mut meta = sample_meta(48);
        meta.updated_at = (now - Duration::hours(48)).to_rfc3339();
        meta.url = Some("   ".to_string());
        assert!(!is_profile_due_for_auto_update(&meta, now));

        meta.url = None;
        assert!(!is_profile_due_for_auto_update(&meta, now));
    }
}
