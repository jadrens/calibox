use chrono::{DateTime, Utc};
use tauri::{AppHandle, Emitter, State};
use uuid::Uuid;

use crate::core::compiler::{compile_profile, controller_base_url, redact_compiled_yaml_secret};
use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::profile::{download, store};
use crate::state::{
    AddedNodes, AppState, CompiledProfilePreview, ControllerSource, CreateSubscriptionProfileInput,
    DeepLinkImportPayload, ImportLocalProfileInput, ProfileMeta, ProfileSourceKind,
    UpdateProfileInput,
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
        "converting",
        downloaded.yaml.len() as u64,
        None,
        None,
    );
    let yaml_content = manager::convert_profile_if_needed(&state, &downloaded.yaml).await?;

    download::emit_progress(
        &app,
        Some(&id),
        "validating",
        yaml_content.len() as u64,
        None,
        None,
    );
    if let Err(e) = manager::validate_profile_yaml(&app, &state, &yaml_content).await {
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
    let update_interval_hours = input
        .update_interval_hours
        .or(downloaded.update_interval_hours);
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
            &yaml_content,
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

async fn import_local_profile_content(
    app: &AppHandle,
    state: &AppState,
    name: String,
    raw_yaml: String,
    activate: bool,
) -> AppResult<ProfileMeta> {
    if raw_yaml.trim().is_empty() {
        return Err(AppError::InvalidInput(
            "Profile content cannot be empty".to_string(),
        ));
    }
    let id = Uuid::new_v4().to_string();

    download::emit_progress(
        app,
        Some(&id),
        "converting",
        raw_yaml.len() as u64,
        None,
        None,
    );
    let yaml_content = manager::convert_profile_if_needed(state, &raw_yaml).await?;

    download::emit_progress(
        app,
        Some(&id),
        "validating",
        yaml_content.len() as u64,
        None,
        None,
    );
    if let Err(e) = manager::validate_profile_yaml(app, state, &yaml_content).await {
        download::emit_progress(app, Some(&id), "error", 0, None, Some(e.to_string()));
        return Err(e);
    }

    let meta = {
        let _guard = state.profile_lock.lock().await;
        store::insert_new_profile(
            &state.paths,
            Some(id.clone()),
            name,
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
        download::emit_progress(app, Some(&id), "reloading", meta.byte_size, None, None);
        let _ = manager::reload_core_config(app, state).await;
    }

    crate::tray::rebuild_or_sync_tray(app).await;
    download::emit_progress(app, Some(&id), "done", meta.byte_size, None, None);
    Ok(meta)
}

#[tauri::command]
pub async fn import_local_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    input: ImportLocalProfileInput,
) -> AppResult<ProfileMeta> {
    import_local_profile_content(
        &app,
        &state,
        input.name,
        input.content,
        input.activate.unwrap_or(false),
    )
    .await
}

#[tauri::command]
pub async fn import_local_profile_from_dialog(
    app: AppHandle,
    state: State<'_, AppState>,
    activate: Option<bool>,
) -> AppResult<Option<ProfileMeta>> {
    let Some(path) = crate::commands::system::pick_open_path(&app).await? else {
        return Ok(None);
    };
    let name = path
        .file_stem()
        .and_then(|s| s.to_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("config")
        .to_string();
    let raw_yaml = tokio::fs::read_to_string(&path).await?;
    let meta =
        import_local_profile_content(&app, &state, name, raw_yaml, activate.unwrap_or(false))
            .await?;
    Ok(Some(meta))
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
            .ok_or_else(|| AppError::Profile(format!("Profile not found: {id}")))?;
        let url = item
            .url
            .ok_or_else(|| AppError::Profile("Profile has no subscription URL".to_string()))?;
        (url, item.headers, item.download_proxy)
    };
    let proxy_port = *state.active_proxy_port.lock().await;

    let downloaded =
        download::download_subscription(app, Some(id), &url, &headers, &download_proxy, proxy_port)
            .await?;

    download::emit_progress(
        app,
        Some(id),
        "converting",
        downloaded.yaml.len() as u64,
        None,
        None,
    );
    let yaml_content = manager::convert_profile_if_needed(state, &downloaded.yaml).await?;

    download::emit_progress(
        app,
        Some(id),
        "validating",
        yaml_content.len() as u64,
        None,
        None,
    );
    if let Err(e) = manager::validate_profile_yaml(app, state, &yaml_content).await {
        download::emit_progress(app, Some(id), "error", 0, None, Some(e.to_string()));
        return Err(e);
    }

    let updated = {
        let _guard = state.profile_lock.lock().await;
        let mut list = store::list_profiles(&state.paths).await?;
        let idx = list
            .iter()
            .position(|p| p.id == id)
            .ok_or_else(|| AppError::Profile(format!("Profile not found: {id}")))?;
        let byte_size = store::write_profile_file_atomic(&state.paths, id, &yaml_content).await?;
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
    if !state.settings.lock().await.auto_update_profiles {
        return 0;
    }
    let due_ids: Vec<String> = {
        let _guard = state.profile_lock.lock().await;
        match store::list_profiles(&state.paths).await {
            Ok(list) => {
                let now = Utc::now();
                list.into_iter()
                    .filter(|m| is_profile_due_for_auto_update(m, now))
                    .map(|m| m.id)
                    .collect()
            }
            Err(_) => return 0,
        }
    };
    let mut updated = 0usize;
    for id in due_ids {
        if refresh_profile_subscription_inner(app, state, &id)
            .await
            .is_ok()
        {
            updated += 1;
        }
    }
    if updated > 0 {
        let _ = app.emit(
            "profiles-updated",
            serde_json::json!({ "updated": updated }),
        );
    }
    updated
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
    let reloaded = manager::reload_core_config(&app, &state).await;
    crate::tray::rebuild_or_sync_tray(&app).await;
    reloaded?;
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

/// Checks and saves new content. With `replaces`, only if the profile still has that content.
async fn save_profile_yaml(
    app: &AppHandle,
    state: &AppState,
    id: &str,
    yaml_content: &str,
    replaces: Option<&str>,
) -> AppResult<ProfileMeta> {
    store::validate_profile_id(id)?;
    manager::validate_profile_yaml(app, state, yaml_content).await?;

    let updated = {
        let _guard = state.profile_lock.lock().await;
        if replaces.is_some()
            && replaces != Some(store::read_profile_yaml(&state.paths, id).await?.as_str())
        {
            return Err(AppError::Profile(
                "The profile has just changed, try again".to_string(),
            ));
        }
        let mut list = store::list_profiles(&state.paths).await?;
        let idx = list
            .iter()
            .position(|p| p.id == id)
            .ok_or_else(|| AppError::Profile(format!("Profile not found: {id}")))?;
        let byte_size = store::write_profile_file_atomic(&state.paths, id, yaml_content).await?;
        list[idx].updated_at = Utc::now().to_rfc3339();
        list[idx].byte_size = byte_size;
        let updated = list[idx].clone();
        store::save_profiles_index(&state.paths, &list).await?;
        updated
    };

    if updated.active {
        let _ = manager::reload_core_config(app, state).await;
    }
    Ok(updated)
}

#[tauri::command]
pub async fn write_profile_yaml(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
    yaml_content: String,
) -> AppResult<ProfileMeta> {
    save_profile_yaml(&app, &state, &id, &yaml_content, None).await
}

#[tauri::command]
pub async fn add_profile_nodes(
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
    links: String,
) -> AppResult<AddedNodes> {
    let before = {
        let _guard = state.profile_lock.lock().await;
        store::read_profile_yaml(&state.paths, &id).await?
    };
    let (yaml, added) = manager::add_nodes_to_yaml(&state, &before, &links).await?;
    save_profile_yaml(&app, &state, &id, &yaml, Some(&before)).await?;
    Ok(added)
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
    app: AppHandle,
    state: State<'_, AppState>,
    id: String,
) -> AppResult<bool> {
    let (default_name, yaml) = {
        let _guard = state.profile_lock.lock().await;
        let list = store::list_profiles(&state.paths).await?;
        let name = list
            .into_iter()
            .find(|p| p.id == id)
            .map(|p| format!("{}.yaml", p.name))
            .unwrap_or_else(|| "profile.yaml".to_string());
        let yaml = store::read_profile_yaml(&state.paths, &id).await?;
        (name, yaml)
    };
    let safe_name =
        crate::commands::system::sanitize_dialog_file_name(&default_name, "profile.yaml");
    let Some(dest) = crate::commands::system::pick_save_path(&app, &safe_name).await? else {
        return Ok(false);
    };
    tokio::task::spawn_blocking(move || {
        crate::settings::write_private_export_file_sync(&dest, yaml.as_bytes())
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
    Ok(true)
}

#[tauri::command]
pub async fn preview_compiled_profile(
    state: State<'_, AppState>,
    id: Option<String>,
) -> AppResult<CompiledProfilePreview> {
    let raw_yaml = {
        let _guard = state.profile_lock.lock().await;
        match id.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            Some(pid) => store::read_effective_profile_yaml(&state.paths, pid).await?,
            None => store::read_active_effective_profile_yaml(&state.paths).await?,
        }
    };
    let settings = state.settings.lock().await.clone();
    let work_dir = state.paths.work_dir.clone();
    let manual_ctrl = settings.manual_controller.clone();

    let (compiled, safe_yaml) = tokio::task::spawn_blocking(move || -> AppResult<_> {
        let compiled = compile_profile(&raw_yaml, &settings, &work_dir)?;
        let safe_yaml = redact_compiled_yaml_secret(&compiled.yaml, &compiled.controller.secret);
        Ok((compiled, safe_yaml))
    })
    .await
    .map_err(|e| AppError::Core(format!("Profile compile task failed: {e}")))??;

    let controller = match manual_ctrl {
        Some(mut manual) => {
            manual.source = ControllerSource::Manual;
            manual
        }
        None => compiled.controller.clone(),
    };
    let controller_url = controller_base_url(&controller);

    Ok(CompiledProfilePreview {
        yaml: safe_yaml,
        proxy_port: compiled.proxy_port,
        controller_url,
        tun_enabled: compiled.tun_enabled,
        rules_count: compiled.rules_count,
        outbounds_count: compiled.outbounds_count,
        groups_count: compiled.groups_count,
    })
}

#[tauri::command]
pub async fn drain_pending_deep_links(
    state: State<'_, AppState>,
) -> AppResult<Vec<DeepLinkImportPayload>> {
    let mut guard = state.pending_deep_links.lock().await;
    Ok(std::mem::take(&mut *guard))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::DownloadProxyConfig;
    use chrono::TimeZone;
    use std::collections::HashMap;

    fn sample_meta(updated_at: &str) -> ProfileMeta {
        ProfileMeta {
            id: "prof-1".to_string(),
            name: "Sub".to_string(),
            source: ProfileSourceKind::Subscription,
            url: Some("https://example.com/sub.yaml".to_string()),
            headers: HashMap::new(),
            download_proxy: DownloadProxyConfig::default(),
            updated_at: updated_at.to_string(),
            active: true,
            byte_size: 128,
            subscription_info: None,
            update_interval_hours: None,
            auto_update: true,
        }
    }

    #[test]
    fn auto_update_due_checks_source_url_flags_and_boundaries() {
        let now = Utc.with_ymd_and_hms(2026, 6, 2, 12, 0, 0).unwrap();

        // Default 24h boundary
        let exact_24h = sample_meta("2026-06-01T12:00:00Z");
        assert!(is_profile_due_for_auto_update(&exact_24h, now));

        let just_under_24h = sample_meta("2026-06-01T12:00:01Z");
        assert!(!is_profile_due_for_auto_update(&just_under_24h, now));

        // Local profile is never due
        let mut local = exact_24h.clone();
        local.source = ProfileSourceKind::Local;
        assert!(!is_profile_due_for_auto_update(&local, now));

        // auto_update disabled
        let mut disabled = exact_24h.clone();
        disabled.auto_update = false;
        assert!(!is_profile_due_for_auto_update(&disabled, now));

        // Blank or missing URL
        let mut blank_url = exact_24h.clone();
        blank_url.url = Some("   ".to_string());
        assert!(!is_profile_due_for_auto_update(&blank_url, now));

        // Custom interval of 0 clamps to 1 hour
        let mut zero_interval = sample_meta("2026-06-02T11:00:00Z");
        zero_interval.update_interval_hours = Some(0);
        assert!(is_profile_due_for_auto_update(&zero_interval, now));
        zero_interval.updated_at = "2026-06-02T11:05:00Z".to_string();
        assert!(!is_profile_due_for_auto_update(&zero_interval, now));

        // Malformed or future timestamp
        let bad_ts = sample_meta("not-a-timestamp");
        assert!(!is_profile_due_for_auto_update(&bad_ts, now));
        let future_ts = sample_meta("2026-06-03T00:00:00Z");
        assert!(!is_profile_due_for_auto_update(&future_ts, now));
    }
}
