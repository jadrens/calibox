use std::path::PathBuf;
use chrono::Utc;
use uuid::Uuid;

use crate::error::{AppError, AppResult};
use crate::state::{
    AppPaths, DownloadProxyConfig, ProfileMeta, ProfileSourceKind, ProfileSubscriptionInfo,
    UpdateProfileInput,
};

pub fn validate_profile_id(id: &str) -> AppResult<()> {
    if id.is_empty()
        || id == "."
        || id == ".."
        || id.contains('/')
        || id.contains('\\')
        || id.contains('\0')
        || id.contains("..")
    {
        return Err(AppError::InvalidInput(format!(
            "Invalid profile id: {}",
            id
        )));
    }
    Ok(())
}

pub fn profile_yaml_path(paths: &AppPaths, id: &str) -> AppResult<PathBuf> {
    validate_profile_id(id)?;
    Ok(paths.profiles_dir.join(format!("{}.yaml", id)))
}

pub fn profile_bak_path(paths: &AppPaths, id: &str) -> AppResult<PathBuf> {
    validate_profile_id(id)?;
    Ok(paths.profiles_dir.join(format!("{}.yaml.bak", id)))
}

pub async fn list_profiles(paths: &AppPaths) -> AppResult<Vec<ProfileMeta>> {
    let idx = paths.profiles_index_file();
    if !idx.is_file() {
        return Ok(Vec::new());
    }
    let raw = tokio::fs::read_to_string(&idx).await?;
    if raw.trim().is_empty() {
        return Ok(Vec::new());
    }
    let list: Vec<ProfileMeta> = serde_json::from_str(&raw)?;
    Ok(list)
}

pub async fn save_profiles_index(paths: &AppPaths, list: &[ProfileMeta]) -> AppResult<()> {
    tokio::fs::create_dir_all(&paths.profiles_dir).await?;
    let idx = paths.profiles_index_file();
    let tmp = idx.with_extension("json.tmp");
    let json = serde_json::to_string_pretty(list)?;
    tokio::fs::write(&tmp, json.as_bytes()).await?;
    tokio::fs::rename(&tmp, &idx).await?;
    Ok(())
}

pub async fn write_profile_file_atomic(
    paths: &AppPaths,
    id: &str,
    yaml_content: &str,
) -> AppResult<u64> {
    validate_profile_id(id)?;
    tokio::fs::create_dir_all(&paths.profiles_dir).await?;
    let target = profile_yaml_path(paths, id)?;
    if target.is_file() {
        let bak = profile_bak_path(paths, id)?;
        let _ = tokio::fs::copy(&target, &bak).await;
    }
    let tmp = paths.profiles_dir.join(format!("{}.yaml.tmp", id));
    tokio::fs::write(&tmp, yaml_content.as_bytes()).await?;
    tokio::fs::rename(&tmp, &target).await?;
    Ok(yaml_content.len() as u64)
}

pub async fn read_profile_yaml(paths: &AppPaths, id: &str) -> AppResult<String> {
    validate_profile_id(id)?;
    let target = profile_yaml_path(paths, id)?;
    if !target.is_file() {
        return Err(AppError::Profile(format!("Profile YAML not found: {}", id)));
    }
    Ok(tokio::fs::read_to_string(&target).await?)
}

pub async fn read_active_profile_yaml(paths: &AppPaths) -> AppResult<String> {
    let list = list_profiles(paths).await?;
    let active = list
        .into_iter()
        .find(|p| p.active)
        .ok_or_else(|| AppError::Profile("No active profile selected".to_string()))?;
    read_profile_yaml(paths, &active.id).await
}

#[allow(clippy::too_many_arguments)]
pub async fn insert_new_profile(
    paths: &AppPaths,
    id: Option<String>,
    name: String,
    source: ProfileSourceKind,
    url: Option<String>,
    headers: std::collections::HashMap<String, String>,
    download_proxy: DownloadProxyConfig,
    yaml_content: &str,
    activate: bool,
    subscription_info: Option<ProfileSubscriptionInfo>,
    update_interval_hours: Option<u64>,
    auto_update: bool,
) -> AppResult<ProfileMeta> {
    let profile_id = id.unwrap_or_else(|| Uuid::new_v4().to_string());
    validate_profile_id(&profile_id)?;
    let mut list = list_profiles(paths).await?;
    let byte_size = write_profile_file_atomic(paths, &profile_id, yaml_content).await?;

    let should_activate = activate || list.is_empty();
    if should_activate {
        for item in &mut list {
            item.active = false;
        }
    }

    let meta = ProfileMeta {
        id: profile_id,
        name: name.trim().to_string(),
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
    let item = list
        .iter_mut()
        .find(|p| p.id == input.id)
        .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", input.id)))?;

    if let Some(name) = input.name {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return Err(AppError::InvalidInput("Profile name cannot be empty".to_string()));
        }
        item.name = trimmed.to_string();
    }
    if let Some(url) = input.url {
        item.url = url;
    }
    if let Some(headers) = input.headers {
        item.headers = headers;
    }
    if let Some(download_proxy) = input.download_proxy {
        item.download_proxy = download_proxy;
    }
    if let Some(update_interval_hours) = input.update_interval_hours {
        item.update_interval_hours = update_interval_hours;
    }
    if let Some(auto_update) = input.auto_update {
        item.auto_update = auto_update;
    }
    let updated = item.clone();
    save_profiles_index(paths, &list).await?;
    Ok(updated)
}

pub async fn duplicate_profile(
    paths: &AppPaths,
    id: &str,
    new_name: Option<String>,
) -> AppResult<ProfileMeta> {
    validate_profile_id(id)?;
    let list = list_profiles(paths).await?;
    let meta = list
        .into_iter()
        .find(|p| p.id == id)
        .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", id)))?;
    let yaml_content = read_profile_yaml(paths, id).await?;
    let target_name = new_name
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| format!("{} (Copy)", meta.name));

    insert_new_profile(
        paths,
        None,
        target_name,
        meta.source,
        meta.url,
        meta.headers,
        meta.download_proxy,
        &yaml_content,
        false,
        meta.subscription_info,
        meta.update_interval_hours,
        meta.auto_update,
    )
    .await
}

pub async fn activate_profile(paths: &AppPaths, id: &str) -> AppResult<ProfileMeta> {
    validate_profile_id(id)?;
    let mut list = list_profiles(paths).await?;
    if !list.iter().any(|p| p.id == id) {
        return Err(AppError::Profile(format!("Profile not found: {}", id)));
    }
    let mut activated = None;
    for item in &mut list {
        if item.id == id {
            item.active = true;
            activated = Some(item.clone());
        } else {
            item.active = false;
        }
    }
    save_profiles_index(paths, &list).await?;
    activated.ok_or_else(|| AppError::Profile("Profile activation failed".to_string()))
}

pub async fn delete_profile(paths: &AppPaths, id: &str) -> AppResult<()> {
    validate_profile_id(id)?;
    let mut list = list_profiles(paths).await?;
    let idx = list
        .iter()
        .position(|p| p.id == id)
        .ok_or_else(|| AppError::Profile(format!("Profile not found: {}", id)))?;

    if list[idx].active {
        return Err(AppError::Profile(
            "Cannot delete the active profile; switch to another profile first".to_string(),
        ));
    }

    list.remove(idx);
    save_profiles_index(paths, &list).await?;

    let _ = tokio::fs::remove_file(profile_yaml_path(paths, id)?).await;
    let _ = tokio::fs::remove_file(profile_bak_path(paths, id)?).await;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    fn temp_paths(suffix: &str) -> AppPaths {
        let base = std::env::temp_dir().join(format!("mihomo_desktop_test_{}_{}", suffix, Uuid::new_v4()));
        AppPaths {
            config_dir: base.join("config"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work-dir"),
            data_dir: base.join("data"),
        }
    }

    #[tokio::test]
    async fn profile_crud_and_bak_works() {
        let paths = temp_paths("crud");
        let p1 = insert_new_profile(
            &paths,
            None,
            "Primary".to_string(),
            ProfileSourceKind::Local,
            None,
            HashMap::new(),
            DownloadProxyConfig::default(),
            "mixed-port: 7890\n",
            false,
            None,
            None,
            true,
        )
        .await
        .unwrap();
        assert!(p1.active);

        let p2 = insert_new_profile(
            &paths,
            None,
            "Secondary".to_string(),
            ProfileSourceKind::Subscription,
            Some("https://example.com/sub".to_string()),
            HashMap::new(),
            DownloadProxyConfig::default(),
            "mixed-port: 7891\n",
            false,
            Some(ProfileSubscriptionInfo {
                upload: Some(10),
                download: Some(20),
                total: Some(100),
                expire: Some(1700000000),
            }),
            Some(24),
            false,
        )
        .await
        .unwrap();
        assert!(!p2.active);
        assert_eq!(p2.update_interval_hours, Some(24));
        assert!(!p2.auto_update);

        // Cannot delete active profile
        assert!(delete_profile(&paths, &p1.id).await.is_err());

        // Overwrite p1 creates .bak
        write_profile_file_atomic(&paths, &p1.id, "mixed-port: 7892\n")
            .await
            .unwrap();
        assert!(profile_bak_path(&paths, &p1.id).unwrap().is_file());
        assert_eq!(
            read_active_profile_yaml(&paths).await.unwrap(),
            "mixed-port: 7892\n"
        );

        // Switch active to p2 then delete p1
        let activated = activate_profile(&paths, &p2.id).await.unwrap();
        assert!(activated.active);
        delete_profile(&paths, &p1.id).await.unwrap();
        assert_eq!(list_profiles(&paths).await.unwrap().len(), 1);

        let _ = std::fs::remove_dir_all(paths.data_dir.parent().unwrap());
    }

    #[tokio::test]
    async fn validate_profile_id_rejects_path_traversal() {
        for bad in ["", ".", "..", "../evil", "a/b", "a\\b", "foo\0bar", "a..b"] {
            assert!(
                validate_profile_id(bad).is_err(),
                "expected '{}' to be rejected",
                bad
            );
        }
        assert!(validate_profile_id("550e8400-e29b-41d4-a716-446655440000").is_ok());

        let paths = temp_paths("traversal");
        assert!(profile_yaml_path(&paths, "../etc/passwd").is_err());
        assert!(read_profile_yaml(&paths, "../etc/passwd").await.is_err());
        assert!(write_profile_file_atomic(&paths, "..", "x: 1").await.is_err());
    }

    #[tokio::test]
    async fn deserializes_legacy_profiles_json() {
        let paths = temp_paths("legacy");
        tokio::fs::create_dir_all(&paths.profiles_dir).await.unwrap();
        let legacy = r#"[
            {
                "id": "legacy-1",
                "name": "Legacy",
                "source": "subscription",
                "url": "https://example.com/sub",
                "headers": {},
                "downloadProxy": { "mode": "direct", "customUrl": null },
                "updatedAt": "2026-01-01T00:00:00Z",
                "active": true,
                "byteSize": 42
            }
        ]"#;
        tokio::fs::write(paths.profiles_index_file(), legacy)
            .await
            .unwrap();

        let list = list_profiles(&paths).await.unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].id, "legacy-1");
        assert_eq!(list[0].subscription_info, None);
        assert_eq!(list[0].update_interval_hours, None);
        assert!(list[0].auto_update);

        let _ = std::fs::remove_dir_all(paths.data_dir.parent().unwrap());
    }

    #[tokio::test]
    async fn duplicate_profile_preserves_metadata_and_stays_inactive() {
        let paths = temp_paths("duplicate");
        let mut headers = HashMap::new();
        headers.insert("User-Agent".to_string(), "clash.meta".to_string());

        let orig = insert_new_profile(
            &paths,
            None,
            "Main Sub".to_string(),
            ProfileSourceKind::Subscription,
            Some("https://example.com/sub".to_string()),
            headers.clone(),
            DownloadProxyConfig::default(),
            "mixed-port: 7890\n",
            true,
            Some(ProfileSubscriptionInfo {
                upload: Some(1),
                download: Some(2),
                total: Some(10),
                expire: Some(1800000000),
            }),
            Some(12),
            false,
        )
        .await
        .unwrap();
        assert!(orig.active);

        let copy_default = duplicate_profile(&paths, &orig.id, None).await.unwrap();
        assert_ne!(copy_default.id, orig.id);
        assert!(!copy_default.active);
        assert_eq!(copy_default.name, "Main Sub (Copy)");
        assert_eq!(copy_default.source, ProfileSourceKind::Subscription);
        assert_eq!(copy_default.url, orig.url);
        assert_eq!(copy_default.headers, headers);
        assert_eq!(copy_default.update_interval_hours, Some(12));
        assert!(!copy_default.auto_update);
        assert_eq!(
            read_profile_yaml(&paths, &copy_default.id).await.unwrap(),
            "mixed-port: 7890\n"
        );

        let copy_custom = duplicate_profile(&paths, &orig.id, Some("  Custom Copy  ".to_string()))
            .await
            .unwrap();
        assert_eq!(copy_custom.name, "Custom Copy");
        assert!(!copy_custom.active);

        let _ = std::fs::remove_dir_all(paths.data_dir.parent().unwrap());
    }
}
