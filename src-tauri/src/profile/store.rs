use std::collections::HashMap;
use chrono::Utc;
use uuid::Uuid;

use crate::error::{AppError, AppResult};
use crate::state::{
    AppPaths, DownloadProxyConfig, ProfileMeta, ProfileSourceKind, SubscriptionInfo,
    UpdateProfileInput,
};

pub fn validate_profile_id(id: &str) -> AppResult<()> {
    let trimmed = id.trim();
    if trimmed.is_empty()
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains("..")
        || trimmed.len() > 128
    {
        return Err(AppError::InvalidInput(format!("Invalid profile id: {id}")));
    }
    Ok(())
}

pub async fn list_profiles(paths: &AppPaths) -> AppResult<Vec<ProfileMeta>> {
    let index = paths.profiles_index_file();
    if !index.is_file() {
        return Ok(Vec::new());
    }
    let raw = tokio::fs::read_to_string(&index).await?;
    let list: Vec<ProfileMeta> = serde_json::from_str(&raw)?;
    Ok(list)
}

pub async fn save_profiles_index(paths: &AppPaths, list: &[ProfileMeta]) -> AppResult<()> {
    let json = serde_json::to_string_pretty(list)?;
    let index = paths.profiles_index_file();
    tokio::task::spawn_blocking(move || {
        crate::settings::write_private_file_sync(&index, json.as_bytes())
    })
    .await
    .map_err(|e| AppError::Profile(format!("Failed to write profiles index: {e}")))??;
    Ok(())
}

pub async fn write_profile_file_atomic(paths: &AppPaths, id: &str, yaml: &str) -> AppResult<u64> {
    validate_profile_id(id)?;
    let file = paths.profile_yaml_file(id);
    let owned = yaml.as_bytes().to_vec();
    let len = owned.len() as u64;
    tokio::task::spawn_blocking(move || crate::settings::write_private_file_sync(&file, &owned))
        .await
        .map_err(|e| AppError::Profile(format!("Failed to write profile file: {e}")))??;
    Ok(len)
}

pub async fn read_profile_yaml(paths: &AppPaths, id: &str) -> AppResult<String> {
    validate_profile_id(id)?;
    let file = paths.profile_yaml_file(id);
    if !file.is_file() {
        return Err(AppError::Profile(format!("Profile YAML not found: {id}")));
    }
    Ok(tokio::fs::read_to_string(&file).await?)
}

pub async fn read_active_profile_yaml(paths: &AppPaths) -> AppResult<String> {
    let list = list_profiles(paths).await?;
    let active = list
        .into_iter()
        .find(|p| p.active)
        .ok_or_else(|| AppError::Profile("No active profile found".to_string()))?;
    read_profile_yaml(paths, &active.id).await
}

#[allow(clippy::too_many_arguments)]
pub async fn insert_new_profile(
    paths: &AppPaths,
    id: Option<String>,
    name: String,
    source: ProfileSourceKind,
    url: Option<String>,
    headers: HashMap<String, String>,
    download_proxy: DownloadProxyConfig,
    yaml_content: &str,
    activate: bool,
    subscription_info: Option<SubscriptionInfo>,
    update_interval_hours: Option<u64>,
    auto_update: bool,
) -> AppResult<ProfileMeta> {
    let profile_id = id.unwrap_or_else(|| Uuid::new_v4().to_string());
    validate_profile_id(&profile_id)?;
    let byte_size = write_profile_file_atomic(paths, &profile_id, yaml_content).await?;

    let mut list = list_profiles(paths).await?;
    let should_activate = activate || list.is_empty();
    if should_activate {
        for item in &mut list {
            item.active = false;
        }
    }

    let meta = ProfileMeta {
        id: profile_id,
        name: if name.trim().is_empty() {
            "Profile".to_string()
        } else {
            name.trim().to_string()
        },
        source,
        url,
        headers,
        download_proxy,
        updated_at: Utc::now().to_rfc3339(),
        active: should_activate,
        byte_size,
        subscription_info,
        update_interval_hours,
        auto_update,
    };
    list.push(meta.clone());
    save_profiles_index(paths, &list).await?;
    Ok(meta)
}

pub async fn update_profile_meta(
    paths: &AppPaths,
    input: UpdateProfileInput,
) -> AppResult<ProfileMeta> {
    validate_profile_id(&input.id)?;
    let mut list = list_profiles(paths).await?;
    let idx = list
        .iter()
        .position(|p| p.id == input.id)
        .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", input.id)))?;

    if let Some(name) = input.name {
        let trimmed = name.trim();
        if !trimmed.is_empty() {
            list[idx].name = trimmed.to_string();
        }
    }
    if let Some(url) = input.url {
        list[idx].url = Some(url.trim().to_string());
    }
    if let Some(headers) = input.headers {
        list[idx].headers = headers;
    }
    if let Some(proxy) = input.download_proxy {
        list[idx].download_proxy = proxy;
    }
    if let Some(interval) = input.update_interval_hours {
        list[idx].update_interval_hours = interval;
    }
    if let Some(auto_update) = input.auto_update {
        list[idx].auto_update = auto_update;
    }

    let updated = list[idx].clone();
    save_profiles_index(paths, &list).await?;
    Ok(updated)
}

pub async fn activate_profile(paths: &AppPaths, id: &str) -> AppResult<ProfileMeta> {
    validate_profile_id(id)?;
    let mut list = list_profiles(paths).await?;
    let mut found = None;
    for item in &mut list {
        if item.id == id {
            item.active = true;
            found = Some(item.clone());
        } else {
            item.active = false;
        }
    }
    let meta = found.ok_or_else(|| AppError::Profile(format!("Profile not found: {id}")))?;
    save_profiles_index(paths, &list).await?;
    Ok(meta)
}

pub async fn delete_profile(paths: &AppPaths, id: &str) -> AppResult<()> {
    validate_profile_id(id)?;
    let mut list = list_profiles(paths).await?;
    let idx = list
        .iter()
        .position(|p| p.id == id)
        .ok_or_else(|| AppError::Profile(format!("Profile not found: {id}")))?;
    let was_active = list[idx].active;
    list.remove(idx);
    if was_active {
        if let Some(first) = list.first_mut() {
            first.active = true;
        }
    }
    save_profiles_index(paths, &list).await?;
    let file = paths.profile_yaml_file(id);
    if file.exists() {
        let _ = tokio::fs::remove_file(&file).await;
    }
    Ok(())
}

pub async fn duplicate_profile(
    paths: &AppPaths,
    id: &str,
    new_name: Option<String>,
) -> AppResult<ProfileMeta> {
    validate_profile_id(id)?;
    let list = list_profiles(paths).await?;
    let src = list
        .into_iter()
        .find(|p| p.id == id)
        .ok_or_else(|| AppError::Profile(format!("Profile not found: {id}")))?;
    let yaml = read_profile_yaml(paths, id).await?;
    let name = new_name
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| format!("{} (Copy)", src.name));
    insert_new_profile(
        paths,
        None,
        name,
        src.source,
        src.url,
        src.headers,
        src.download_proxy,
        &yaml,
        false,
        src.subscription_info,
        src.update_interval_hours,
        src.auto_update,
    )
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_path_traversal_ids() {
        assert!(validate_profile_id("../etc/passwd").is_err());
        assert!(validate_profile_id("a/b").is_err());
        assert!(validate_profile_id("").is_err());
        assert!(validate_profile_id("valid-uuid-123").is_ok());
    }
}
