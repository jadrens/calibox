use chrono::Utc;
use std::collections::HashMap;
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

fn merge_yaml_override_mapping(base: &mut serde_yaml_ng::Value, overlay: serde_yaml_ng::Value) {
    match (base, overlay) {
        (serde_yaml_ng::Value::Mapping(dst), serde_yaml_ng::Value::Mapping(src)) => {
            for (k, v) in src {
                if let Some(existing) = dst.get_mut(&k) {
                    if existing.is_mapping() && v.is_mapping() {
                        merge_yaml_override_mapping(existing, v);
                        continue;
                    }
                }
                dst.insert(k, v);
            }
        }
        (dst, src) => *dst = src,
    }
}

/// Reads `<id>.yaml` and overlays non-listener fields from `<id>.override.yaml` when present
/// (synced from cross-platform `calibox-backup.v2` per-profile overrides).
pub async fn read_effective_profile_yaml(paths: &AppPaths, id: &str) -> AppResult<String> {
    let base_raw = read_profile_yaml(paths, id).await?;
    let ov_path = paths.profiles_dir.join(format!("{id}.override.yaml"));
    if !ov_path.is_file() {
        return Ok(base_raw);
    }
    let Ok(ov_raw) = tokio::fs::read_to_string(&ov_path).await else {
        return Ok(base_raw);
    };
    if ov_raw.trim().is_empty() {
        return Ok(base_raw);
    }
    let (Ok(mut base_val), Ok(serde_yaml_ng::Value::Mapping(mut ov_map))) = (
        serde_yaml_ng::from_str::<serde_yaml_ng::Value>(&base_raw),
        serde_yaml_ng::from_str::<serde_yaml_ng::Value>(&ov_raw),
    ) else {
        return Ok(base_raw);
    };
    ov_map.retain(|k, _| {
        !k.as_str().is_some_and(|key| {
            [
                "api",
                "config",
                "inbounds",
                "updates",
                "external-controller",
                "secret",
            ]
            .contains(&key)
        })
    });
    if ov_map.is_empty() || !base_val.is_mapping() {
        return Ok(base_raw);
    }
    merge_yaml_override_mapping(&mut base_val, serde_yaml_ng::Value::Mapping(ov_map));
    serde_yaml_ng::to_string(&base_val).or(Ok(base_raw))
}

#[cfg(test)]
pub async fn read_active_profile_yaml(paths: &AppPaths) -> AppResult<String> {
    let list = list_profiles(paths).await?;
    let active = list
        .into_iter()
        .find(|p| p.active)
        .ok_or_else(|| AppError::Profile("No active profile found".to_string()))?;
    read_profile_yaml(paths, &active.id).await
}

pub async fn read_active_effective_profile_yaml(paths: &AppPaths) -> AppResult<String> {
    let list = list_profiles(paths).await?;
    let active = list
        .into_iter()
        .find(|p| p.active)
        .ok_or_else(|| AppError::Profile("No active profile found".to_string()))?;
    read_effective_profile_yaml(paths, &active.id).await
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
    let ov_file = paths.profiles_dir.join(format!("{id}.override.yaml"));
    if ov_file.exists() {
        let _ = tokio::fs::remove_file(&ov_file).await;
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
        assert!(validate_profile_id(r"a\b").is_err());
        assert!(validate_profile_id("   ").is_err());
        assert!(validate_profile_id(&"x".repeat(129)).is_err());
        assert!(validate_profile_id("").is_err());
        assert!(validate_profile_id("valid-uuid-123").is_ok());
    }

    #[tokio::test]
    async fn profile_store_crud_activation_duplication_and_deletion_fallback() {
        let base = std::env::temp_dir().join(format!("calibox-profile-store-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: base.join("config"),
            data_dir: base.join("data"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work"),
        };
        paths.ensure_dirs().unwrap();

        assert!(list_profiles(&paths).await.unwrap().is_empty());
        assert!(read_active_profile_yaml(&paths).await.is_err());

        // First inserted profile auto-activates even when activate=false; blank name -> "Profile"
        let first = insert_new_profile(
            &paths,
            Some("p-first".to_string()),
            "   ".to_string(),
            ProfileSourceKind::Local,
            None,
            HashMap::new(),
            DownloadProxyConfig::default(),
            "outbounds: []\nroute:\n  - MATCH,DIRECT\n",
            false,
            None,
            None,
            false,
        )
        .await
        .unwrap();
        assert_eq!(first.name, "Profile");
        assert!(first.active);
        assert!(read_active_profile_yaml(&paths)
            .await
            .unwrap()
            .contains("MATCH,DIRECT"));

        // Second profile with activate=true deactivates first
        let mut headers = HashMap::new();
        headers.insert("User-Agent".to_string(), "calibox-test".to_string());
        let second = insert_new_profile(
            &paths,
            Some("p-second".to_string()),
            "Main Sub".to_string(),
            ProfileSourceKind::Subscription,
            Some("https://example.com/sub.yaml".to_string()),
            headers,
            DownloadProxyConfig::default(),
            "outbounds:\n  - name: DIRECT\n    type: direct\n",
            true,
            Some(SubscriptionInfo {
                upload: 10,
                download: 20,
                total: 100,
                expire: Some(1_900_000_000),
            }),
            Some(12),
            true,
        )
        .await
        .unwrap();
        assert!(second.active);
        let all = list_profiles(&paths).await.unwrap();
        assert_eq!(all.len(), 2);
        assert!(!all[0].active && all[1].active);

        // Update metadata
        let updated = update_profile_meta(
            &paths,
            UpdateProfileInput {
                id: "p-second".to_string(),
                name: Some("  Main Sub Edited  ".to_string()),
                url: Some(" https://example.com/v2.yaml ".to_string()),
                headers: None,
                download_proxy: None,
                update_interval_hours: Some(Some(6)),
                auto_update: Some(false),
            },
        )
        .await
        .unwrap();
        assert_eq!(updated.name, "Main Sub Edited");
        assert_eq!(updated.url.as_deref(), Some("https://example.com/v2.yaml"));
        assert_eq!(updated.update_interval_hours, Some(6));
        assert!(!updated.auto_update);

        // Duplicate profile keeps YAML and metadata, defaults to "(Copy)" and inactive
        let copy = duplicate_profile(&paths, "p-second", None).await.unwrap();
        assert_eq!(copy.name, "Main Sub Edited (Copy)");
        assert!(!copy.active);
        assert_eq!(
            read_profile_yaml(&paths, &copy.id).await.unwrap(),
            read_profile_yaml(&paths, "p-second").await.unwrap()
        );

        // Deleting active profile promotes the first remaining profile to active & deletes YAML
        delete_profile(&paths, "p-second").await.unwrap();
        assert!(!paths.profile_yaml_file("p-second").exists());
        let after_del = list_profiles(&paths).await.unwrap();
        assert_eq!(after_del.len(), 2);
        assert_eq!(after_del.iter().filter(|p| p.active).count(), 1);
        assert_eq!(after_del[0].id, "p-first");
        assert!(after_del[0].active);

        // Explicit activation switches active flag
        activate_profile(&paths, &copy.id).await.unwrap();
        assert!(activate_profile(&paths, "non-existent").await.is_err());

        // Per-profile .override.yaml merges cleanly while stripping listener/controller keys
        let ov_path = paths
            .profiles_dir
            .join(format!("{}.override.yaml", copy.id));
        std::fs::write(
            &ov_path,
            "api:\n  listen: 0.0.0.0:9999\ninbounds:\n  - type: mixed\nexternal-controller: 0.0.0.0:9090\nsecret: hacked\ndns:\n  enable: true\n",
        )
        .unwrap();
        let eff = read_effective_profile_yaml(&paths, &copy.id).await.unwrap();
        assert!(eff.contains("dns:"), "non-listener override must merge");
        assert!(!eff.contains("9999") && !eff.contains("9090") && !eff.contains("hacked"));
        delete_profile(&paths, &copy.id).await.unwrap();
        assert!(
            !ov_path.exists(),
            "delete_profile must remove .override.yaml"
        );

        let _ = std::fs::remove_dir_all(&base);
    }
}
