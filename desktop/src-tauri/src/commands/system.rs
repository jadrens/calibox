use chrono::{DateTime, Utc};
use serde::Deserialize;
#[cfg(test)]
use serde::Serialize;
use std::collections::HashMap;
#[cfg(test)]
use std::collections::HashSet;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, State};
use tauri_plugin_dialog::DialogExt;
use tauri_plugin_opener::OpenerExt;

use crate::backup::{self, BackupRestoreResult, WebDavSnapshotInfo, MAX_WEBDAV_SNAPSHOTS};
use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::network::{self, NetworkEnvironment, NodeHealthSnapshot};
use crate::platform;
#[cfg(test)]
use crate::profile::store as profile_store;
use crate::settings;
#[cfg(test)]
use crate::state::ProfileMeta;
use crate::state::{
    AppSettings, AppState, ConnectivityTargetResult, CoreRunState, OutboundIpInfo,
    ResourceFileInfo, SystemProxyStatus, TunPrivilegeRequest, TunStatus, WebDavConfig,
};
use crate::sysproxy;
use crate::tun;

#[tauri::command]
pub async fn get_system_proxy_status(state: State<'_, AppState>) -> AppResult<SystemProxyStatus> {
    sysproxy::get_system_proxy_status(&state).await
}

#[tauri::command]
pub async fn set_system_proxy(
    app: AppHandle,
    state: State<'_, AppState>,
    enabled: bool,
) -> AppResult<SystemProxyStatus> {
    sysproxy::set_system_proxy(&app, &state, enabled).await
}

#[tauri::command]
pub async fn get_tun_status(state: State<'_, AppState>) -> AppResult<TunStatus> {
    Ok(tun::get_tun_status(&state).await)
}

#[tauri::command]
pub async fn set_tun_enabled(
    app: AppHandle,
    state: State<'_, AppState>,
    enabled: bool,
) -> AppResult<TunStatus> {
    tun::set_tun_enabled(&app, &state, enabled).await
}

#[tauri::command]
pub async fn take_tun_privilege_request(
    state: State<'_, AppState>,
) -> AppResult<Option<TunPrivilegeRequest>> {
    Ok(state.pending_tun_privilege.lock().await.take())
}

#[tauri::command]
pub async fn prepare_tun_privilege(
    app: AppHandle,
    state: State<'_, AppState>,
) -> AppResult<TunStatus> {
    tun::prepare_tun_privilege(&app, &state).await
}

#[tauri::command]
pub async fn remove_tun_service(
    app: AppHandle,
    state: State<'_, AppState>,
) -> AppResult<TunStatus> {
    tun::remove_tun_service(&app, &state).await
}

#[tauri::command]
pub async fn get_app_settings(state: State<'_, AppState>) -> AppResult<AppSettings> {
    Ok(state.settings.lock().await.clone())
}

fn validate_custom_yaml(custom_yaml: &Option<String>) -> AppResult<()> {
    if let Some(ref raw) = custom_yaml {
        if !raw.trim().is_empty() {
            let parsed: serde_yaml_ng::Value = serde_yaml_ng::from_str(raw)?;
            if !parsed.is_mapping() {
                return Err(AppError::InvalidInput(
                    "customYaml override must be a YAML mapping".to_string(),
                ));
            }
        }
    }
    Ok(())
}

pub(crate) fn sanitize_dialog_file_name(name: &str, fallback: &str) -> String {
    let base = name.trim();
    if base.is_empty() {
        return fallback.to_string();
    }
    let cleaned: String = base
        .chars()
        .map(|c| {
            if matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|') || c.is_control() {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_start_matches('.');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        fallback.to_string()
    } else {
        trimmed.to_string()
    }
}

pub(crate) async fn pick_save_path(
    app: &AppHandle,
    default_name: &str,
) -> AppResult<Option<PathBuf>> {
    let file_name = sanitize_dialog_file_name(default_name, "export.txt");
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog()
        .file()
        .set_file_name(&file_name)
        .save_file(move |file_path| {
            let _ = tx.send(file_path);
        });
    let Some(file_path) = rx
        .await
        .map_err(|_| AppError::Core("Save dialog closed unexpectedly".to_string()))?
    else {
        return Ok(None);
    };
    let path = file_path
        .into_path()
        .map_err(|e| AppError::InvalidInput(format!("Unsupported file path: {e}")))?;
    Ok(Some(path))
}

pub(crate) async fn pick_open_path(app: &AppHandle) -> AppResult<Option<PathBuf>> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog().file().pick_file(move |file_path| {
        let _ = tx.send(file_path);
    });
    let Some(file_path) = rx
        .await
        .map_err(|_| AppError::Core("Open dialog closed unexpectedly".to_string()))?
    else {
        return Ok(None);
    };
    let path = file_path
        .into_path()
        .map_err(|e| AppError::InvalidInput(format!("Unsupported file path: {e}")))?;
    Ok(Some(path))
}

fn normalize_opt_path(path: Option<&str>) -> Option<&str> {
    path.map(str::trim).filter(|s| !s.is_empty())
}

fn validate_settings_update(current: &AppSettings, next: &AppSettings) -> AppResult<()> {
    validate_custom_yaml(&next.config_overrides.custom_yaml)?;
    let cur_bin = normalize_opt_path(current.core_binary_path.as_deref());
    let next_bin = normalize_opt_path(next.core_binary_path.as_deref());
    if next_bin.is_some() && next_bin != cur_bin {
        return Err(AppError::InvalidInput(
            "Core binary path must be selected from the file dialog".to_string(),
        ));
    }
    Ok(())
}

fn validate_selected_core_binary(path: &Path) -> AppResult<String> {
    if !path.is_file() {
        return Err(AppError::InvalidInput(
            "Selected core binary does not exist or is not a file".to_string(),
        ));
    }
    Ok(path.to_string_lossy().to_string())
}

#[tauri::command]
pub async fn select_core_binary(
    app: AppHandle,
    state: State<'_, AppState>,
) -> AppResult<Option<AppSettings>> {
    let Some(path) = pick_open_path(&app).await? else {
        return Ok(None);
    };
    let selected = tokio::task::spawn_blocking(move || validate_selected_core_binary(&path))
        .await
        .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
    let saved = settings::update_and_save_settings(&state, |cur| {
        cur.core_binary_path = Some(selected);
    })
    .await?;
    Ok(Some(saved))
}

#[tauri::command]
pub async fn update_app_settings(
    app: AppHandle,
    state: State<'_, AppState>,
    settings: AppSettings,
) -> AppResult<AppSettings> {
    let current = state.settings.lock().await.clone();
    validate_settings_update(&current, &settings)?;

    let mut should_reload = false;
    let mut proxy_changed = false;
    let mut language_changed = false;

    let saved = settings::update_and_save_settings(&state, |cur| {
        let mut next = settings;
        let cur_bin = normalize_opt_path(cur.core_binary_path.as_deref());
        let next_bin = normalize_opt_path(next.core_binary_path.as_deref());
        next.core_binary_path = match next_bin {
            None => None,
            Some(p) if Some(p) == cur_bin => cur.core_binary_path.clone(),
            Some(_) => cur.core_binary_path.clone(),
        };
        next.controller_host =
            crate::core::compiler::normalize_loopback_host(&next.controller_host);
        next.tun_enabled = cur.tun_enabled;
        next.system_proxy_enabled = cur.system_proxy_enabled;
        if next.window_geometry.is_none() {
            next.window_geometry = cur.window_geometry.clone();
        }
        should_reload = cur.geoip_url != next.geoip_url
            || cur.geosite_url != next.geosite_url
            || cur.allow_lan != next.allow_lan
            || cur.config_overrides != next.config_overrides;
        proxy_changed = cur.system_proxy_bypass != next.system_proxy_bypass
            || cur.system_proxy_mode != next.system_proxy_mode
            || cur.pac_script != next.pac_script;
        language_changed = cur.language != next.language;
        *cur = next;
    })
    .await?;

    if let Ok(mut action) = state.close_action.lock() {
        *action = saved.close_action;
    }

    if should_reload {
        let _ = manager::reload_core_config(&app, &state).await;
    }
    if proxy_changed && *state.system_proxy_managed.lock().await {
        let core_running = state.core_status.lock().await.state == CoreRunState::Running;
        sysproxy::sync_system_proxy_with_core(&app, &state, core_running).await;
    }
    if language_changed {
        crate::tray::rebuild_or_sync_tray(&app).await;
    }
    Ok(saved)
}

#[tauri::command]
pub async fn sync_outbound_mode(app: AppHandle, _mode: String) -> AppResult<()> {
    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(())
}

#[tauri::command]
pub async fn sync_tray_proxies(app: AppHandle) -> AppResult<()> {
    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(())
}

/// Makes the title bar match the page. `mode` is `light`, `dark` or `system`.
#[tauri::command]
pub async fn set_window_theme(
    window: tauri::WebviewWindow,
    mode: String,
    background: String,
    text: String,
) -> AppResult<()> {
    let _ = window.set_theme(match mode.as_str() {
        "light" => Some(tauri::Theme::Light),
        "dark" => Some(tauri::Theme::Dark),
        _ => None,
    });
    #[cfg(target_os = "windows")]
    if let Ok(hwnd) = window.hwnd() {
        platform::windows::color_title_bar(hwnd.0 as isize, &background, &text);
    }
    #[cfg(not(target_os = "windows"))]
    let _ = (background, text);
    Ok(())
}

#[tauri::command]
pub async fn hide_to_tray(app: AppHandle) -> AppResult<()> {
    crate::hide_main_window_to_tray(&app);
    Ok(())
}

#[tauri::command]
pub async fn enter_lightweight_mode(app: AppHandle) -> AppResult<()> {
    crate::enter_lightweight_mode_now(&app);
    Ok(())
}

#[tauri::command]
pub async fn quit_app(app: AppHandle, keep_core: bool) -> AppResult<()> {
    crate::quit_app(&app, keep_core);
    Ok(())
}

#[derive(Deserialize)]
struct IpSbResponse {
    ip: Option<String>,
    country: Option<String>,
    organization: Option<String>,
    isp: Option<String>,
}

#[derive(Deserialize)]
struct IpApiResponse {
    status: Option<String>,
    query: Option<String>,
    country: Option<String>,
    isp: Option<String>,
}

fn non_empty(opt: Option<String>) -> Option<String> {
    opt.map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

#[tauri::command]
pub async fn probe_outbound_ip(state: State<'_, AppState>) -> AppResult<OutboundIpInfo> {
    let core_running = state.core_status.lock().await.state == CoreRunState::Running;
    let port = *state.active_proxy_port.lock().await;

    let mut builder = reqwest::Client::builder().timeout(Duration::from_secs(5));
    if core_running {
        let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{port}"))
            .map_err(|e| AppError::Core(format!("Invalid local proxy URL: {e}")))?;
        builder = builder.proxy(proxy);
    } else {
        builder = builder.no_proxy();
    }
    let client = builder.build()?;

    let t1 = Instant::now();
    if let Ok(resp) = client.get("https://api.ip.sb/geoip").send().await {
        if resp.status().is_success() {
            if let Ok(body) = resp.json::<IpSbResponse>().await {
                if let Some(ip) = non_empty(body.ip) {
                    return Ok(OutboundIpInfo {
                        ip,
                        country: non_empty(body.country),
                        org: non_empty(body.organization).or_else(|| non_empty(body.isp)),
                        latency_ms: t1.elapsed().as_millis() as u64,
                    });
                }
            }
        }
    }

    let t2 = Instant::now();
    if let Ok(resp) = client
        .get("http://ip-api.com/json/?fields=status,country,isp,query")
        .send()
        .await
    {
        if resp.status().is_success() {
            if let Ok(body) = resp.json::<IpApiResponse>().await {
                if body.status.as_deref() != Some("fail") {
                    if let Some(ip) = non_empty(body.query) {
                        return Ok(OutboundIpInfo {
                            ip,
                            country: non_empty(body.country),
                            org: non_empty(body.isp),
                            latency_ms: t2.elapsed().as_millis() as u64,
                        });
                    }
                }
            }
        }
    }

    let t3 = Instant::now();
    let resp = client.get("https://ifconfig.me/ip").send().await?;
    if !resp.status().is_success() {
        return Err(AppError::Core(format!(
            "Outbound IP probe failed with HTTP {}",
            resp.status()
        )));
    }
    let ip_str = resp.text().await?.trim().to_string();
    if ip_str.parse::<IpAddr>().is_err() {
        return Err(AppError::Core(
            "Outbound IP probe returned invalid IP address".to_string(),
        ));
    }
    Ok(OutboundIpInfo {
        ip: ip_str,
        country: None,
        org: None,
        latency_ms: t3.elapsed().as_millis() as u64,
    })
}

#[tauri::command]
pub async fn get_lan_ips() -> AppResult<Vec<String>> {
    tokio::task::spawn_blocking(platform::collect_lan_ips)
        .await
        .map_err(|e| AppError::Core(format!("Failed to collect LAN IPs: {e}")))
}

#[tauri::command]
pub async fn get_proxy_env_command(state: State<'_, AppState>) -> AppResult<String> {
    let port = *state.active_proxy_port.lock().await;
    Ok(platform::format_proxy_env_command(port))
}

#[tauri::command]
pub async fn export_text_file(
    app: AppHandle,
    default_name: String,
    content: String,
) -> AppResult<bool> {
    let Some(dest) = pick_save_path(&app, &default_name).await? else {
        return Ok(false);
    };
    tokio::task::spawn_blocking(move || -> AppResult<()> {
        settings::write_private_export_file_sync(&dest, content.as_bytes())?;
        Ok(())
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
    Ok(true)
}

async fn probe_single_target(
    client: &reqwest::Client,
    name: &str,
    url: &str,
) -> ConnectivityTargetResult {
    let start = Instant::now();
    match client.get(url).send().await {
        Ok(resp) => {
            let code = resp.status().as_u16();
            let ok = resp.status().is_success() || resp.status().is_redirection();
            ConnectivityTargetResult {
                name: name.to_string(),
                url: url.to_string(),
                ok,
                status: Some(code),
                latency_ms: Some(start.elapsed().as_millis() as u64),
                error: if ok {
                    None
                } else {
                    Some(format!("HTTP {}", resp.status()))
                },
            }
        }
        Err(e) => ConnectivityTargetResult {
            name: name.to_string(),
            url: url.to_string(),
            ok: false,
            status: None,
            latency_ms: None,
            error: Some(e.to_string()),
        },
    }
}

#[tauri::command]
pub async fn probe_connectivity(
    state: State<'_, AppState>,
) -> AppResult<Vec<ConnectivityTargetResult>> {
    let core_running = state.core_status.lock().await.state == CoreRunState::Running;
    let port = *state.active_proxy_port.lock().await;

    let mut builder = reqwest::Client::builder().timeout(Duration::from_secs(5));
    if core_running {
        let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{port}"))
            .map_err(|e| AppError::Core(format!("Invalid local proxy URL: {e}")))?;
        builder = builder.proxy(proxy);
    } else {
        builder = builder.no_proxy();
    }
    let client = builder.build()?;

    let (r1, r2, r3, r4) = tokio::join!(
        probe_single_target(
            &client,
            "Google 204",
            "https://www.gstatic.com/generate_204"
        ),
        probe_single_target(&client, "GitHub", "https://github.com"),
        probe_single_target(
            &client,
            "Cloudflare",
            "https://cp.cloudflare.com/generate_204"
        ),
        probe_single_target(
            &client,
            "Apple",
            "http://captive.apple.com/hotspot-detect.html"
        ),
    );

    Ok(vec![r1, r2, r3, r4])
}

#[tauri::command]
pub async fn list_geo_resources(state: State<'_, AppState>) -> AppResult<Vec<ResourceFileInfo>> {
    let binary = state.settings.lock().await.core_binary_path.clone();
    let binary = manager::resolve_binary_for_state(binary.as_deref()).ok();
    let mut results = Vec::with_capacity(crate::platform::RULE_DATABASES.len());
    for name in crate::platform::RULE_DATABASES {
        let mut path = state.paths.work_dir.join(name);
        let installed = binary.as_ref().map(|binary| binary.with_file_name(name));
        if let Some(installed) = installed.filter(|file| !path.is_file() && file.is_file()) {
            path = installed;
        }
        let path_str = path.to_string_lossy().to_string();
        match tokio::fs::metadata(&path).await {
            Ok(meta) if meta.is_file() => {
                let modified_at = meta
                    .modified()
                    .ok()
                    .map(|t| DateTime::<Utc>::from(t).to_rfc3339());
                results.push(ResourceFileInfo {
                    name: name.to_string(),
                    path: path_str,
                    exists: true,
                    byte_size: meta.len(),
                    modified_at,
                });
            }
            _ => results.push(ResourceFileInfo {
                name: name.to_string(),
                path: path_str,
                exists: false,
                byte_size: 0,
                modified_at: None,
            }),
        }
    }
    Ok(results)
}

#[tauri::command]
pub async fn open_app_dir(
    app: AppHandle,
    state: State<'_, AppState>,
    target: String,
) -> AppResult<()> {
    let dir = match target.trim().to_ascii_lowercase().as_str() {
        "config" => state.paths.config_dir.clone(),
        "profiles" => state.paths.profiles_dir.clone(),
        "work" | "logs" => state.paths.work_dir.clone(),
        other => {
            return Err(AppError::InvalidInput(format!(
                "Unknown directory target: {other}"
            )))
        }
    };
    tokio::fs::create_dir_all(&dir).await?;
    app.opener()
        .open_path(dir.to_string_lossy().as_ref(), None::<&str>)
        .map_err(|e| AppError::Core(format!("Failed to open directory: {e}")))?;
    Ok(())
}

#[tauri::command]
pub async fn open_dns_leak_docs(app: AppHandle, zh: bool) -> AppResult<()> {
    let locale = if zh { "zh" } else { "en" };
    let url = format!("https://jadrens.github.io/calibox-core/{locale}/docs/config/dns/leak/");
    app.opener()
        .open_url(url, None::<&str>)
        .map_err(|e| AppError::Core(format!("Failed to open the browser: {e}")))
}

#[cfg(test)]
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BackupBundle {
    version: u32,
    exported_at: String,
    settings: AppSettings,
    profiles: Vec<ProfileMeta>,
    yamls: HashMap<String, String>,
}

#[cfg(test)]
async fn build_backup_bundle(
    paths: &crate::state::AppPaths,
    mut settings: AppSettings,
) -> AppResult<BackupBundle> {
    settings.webdav.password.clear();
    settings.controller_secret.clear();
    let profiles = profile_store::list_profiles(paths).await?;
    let mut yamls = HashMap::new();
    for p in &profiles {
        if let Ok(yaml) = profile_store::read_profile_yaml(paths, &p.id).await {
            yamls.insert(p.id.clone(), yaml);
        }
    }
    Ok(BackupBundle {
        version: 1,
        exported_at: Utc::now().to_rfc3339(),
        settings,
        profiles,
        yamls,
    })
}

fn merge_preserved_webdav(restored: &mut AppSettings, existing: &WebDavConfig) {
    if restored.webdav.url.trim().is_empty() && !existing.url.trim().is_empty() {
        restored.webdav = existing.clone();
        return;
    }
    if restored.webdav.password.is_empty()
        && !existing.password.is_empty()
        && restored.webdav.url.trim() == existing.url.trim()
        && restored.webdav.username.trim() == existing.username.trim()
    {
        restored.webdav.password = existing.password.clone();
    }
}

fn merge_preserved_device_settings(restored: &mut AppSettings, existing: &AppSettings) {
    restored.core_binary_path = existing.core_binary_path.clone();
    restored.manual_controller = existing.manual_controller.clone();
    restored.controller_host =
        crate::core::compiler::normalize_loopback_host(&existing.controller_host);
    restored.controller_port = existing.controller_port;
    restored.controller_secret = if existing.controller_secret.trim().is_empty() {
        settings::generate_controller_secret()
    } else {
        existing.controller_secret.clone()
    };
    restored.start_core_on_launch = existing.start_core_on_launch;
    restored.close_action = existing.close_action;
    restored.system_proxy_enabled = existing.system_proxy_enabled;
    restored.system_proxy_mode = existing.system_proxy_mode.clone();
    restored.system_proxy_bypass = existing.system_proxy_bypass.clone();
    restored.pac_script = existing.pac_script.clone();
    restored.tun_enabled = existing.tun_enabled;
    restored.allow_lan = existing.allow_lan;
    restored.geoip_url = existing.geoip_url.clone();
    restored.geosite_url = existing.geosite_url.clone();
    restored.check_core_updates = existing.check_core_updates;
    restored.window_geometry = existing.window_geometry.clone();
}

/// The custom YAML of a backup must not decide who can reach this device.
fn strip_device_overrides(custom_yaml: &mut Option<String>) -> AppResult<()> {
    validate_custom_yaml(custom_yaml)?;
    let Some(raw) = custom_yaml.as_deref().filter(|raw| !raw.trim().is_empty()) else {
        return Ok(());
    };
    let mut doc: serde_yaml_ng::Mapping = serde_yaml_ng::from_str(raw)?;
    let before = doc.len();
    doc.retain(|key, _| {
        !key.as_str()
            .is_some_and(|key| ["api", "config", "inbounds", "updates"].contains(&key))
    });
    if doc.len() != before {
        *custom_yaml = if doc.is_empty() {
            None
        } else {
            Some(serde_yaml_ng::to_string(&doc)?)
        };
    }
    Ok(())
}

#[cfg(test)]
async fn restore_backup_bundle(
    paths: &crate::state::AppPaths,
    mut bundle: BackupBundle,
    existing_settings: Option<&AppSettings>,
) -> AppResult<(AppSettings, usize)> {
    strip_device_overrides(&mut bundle.settings.config_overrides.custom_yaml)?;
    if let Some(prev) = existing_settings {
        merge_preserved_webdav(&mut bundle.settings, &prev.webdav);
        merge_preserved_device_settings(&mut bundle.settings, prev);
    } else {
        let defaults = AppSettings::default();
        merge_preserved_device_settings(&mut bundle.settings, &defaults);
    }

    let mut seen = HashSet::new();
    for p in &bundle.profiles {
        profile_store::validate_profile_id(&p.id)?;
        if !seen.insert(p.id.clone()) {
            return Err(AppError::InvalidInput(format!(
                "Duplicate profile id in backup: {}",
                p.id
            )));
        }
        if !bundle.yamls.contains_key(&p.id) {
            return Err(AppError::InvalidInput(format!(
                "Backup missing YAML for profile: {}",
                p.id
            )));
        }
    }

    if !bundle.profiles.is_empty() {
        let mut found_active = false;
        for p in &mut bundle.profiles {
            if p.active {
                if !found_active {
                    found_active = true;
                } else {
                    p.active = false;
                }
            }
        }
        if !found_active {
            bundle.profiles[0].active = true;
        }
    }

    let count = bundle.profiles.len();
    for p in &bundle.profiles {
        if let Some(yaml) = bundle.yamls.get(&p.id) {
            profile_store::write_profile_file_atomic(paths, &p.id, yaml).await?;
        }
    }
    profile_store::save_profiles_index(paths, &bundle.profiles).await?;
    let paths_for_save = paths.clone();
    let settings_for_save = bundle.settings.clone();
    tokio::task::spawn_blocking(move || {
        settings::save_settings(&paths_for_save, &settings_for_save)
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
    Ok((bundle.settings, count))
}

async fn apply_restored_state(
    app: &AppHandle,
    state: &AppState,
    restored: AppSettings,
    count: usize,
) -> AppSettings {
    {
        let _save_guard = state.settings_save_lock.lock().await;
        *state.settings.lock().await = restored.clone();
    }
    if let Ok(mut action) = state.close_action.lock() {
        *action = restored.close_action;
    }
    let _ = app.emit("profiles-updated", serde_json::json!({ "imported": count }));
    if state.core_status.lock().await.state == CoreRunState::Running {
        let _ = manager::reload_core_config(app, state).await;
    }
    crate::tray::rebuild_or_sync_tray(app).await;
    restored
}

#[tauri::command]
pub async fn export_backup(
    app: AppHandle,
    state: State<'_, AppState>,
    password: Option<String>,
) -> AppResult<bool> {
    let has_pwd = password
        .as_deref()
        .map(str::trim)
        .is_some_and(|s| !s.is_empty());
    let default_name = if has_pwd {
        "calibox-backup.enc.json"
    } else {
        "calibox-backup.json"
    };
    let Some(dest) = pick_save_path(&app, default_name).await? else {
        return Ok(false);
    };
    let settings = state.settings.lock().await.clone();
    let envelope = {
        let _guard = state.profile_lock.lock().await;
        backup::build_v2_envelope(&state.paths, settings).await?
    };
    tokio::task::spawn_blocking(move || -> AppResult<()> {
        let bytes = backup::serialize_backup_bytes(&envelope, password.as_deref())?;
        settings::write_private_export_file_sync(&dest, &bytes)?;
        Ok(())
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
    Ok(true)
}

#[tauri::command]
pub async fn import_backup(
    app: AppHandle,
    state: State<'_, AppState>,
    password: Option<String>,
    skip_invalid: Option<bool>,
) -> AppResult<Option<BackupRestoreResult>> {
    let Some(src) = pick_open_path(&app).await? else {
        return Ok(None);
    };
    let existing_settings = state.settings.lock().await.clone();
    let skip = skip_invalid.unwrap_or(true);
    let (restored, count, skipped_profiles) = {
        let _guard = state.profile_lock.lock().await;
        let raw = tokio::fs::read(&src).await?;
        let pwd = password.clone();
        let envelope =
            tokio::task::spawn_blocking(move || backup::decode_any_backup(&raw, pwd.as_deref()))
                .await
                .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
        backup::restore_v2_envelope(
            &state.paths,
            envelope,
            Some(&existing_settings),
            skip,
            strip_device_overrides,
            |target, prev| {
                if let Some(p) = prev {
                    merge_preserved_webdav(target, &p.webdav);
                    merge_preserved_device_settings(target, p);
                } else {
                    let defaults = AppSettings::default();
                    merge_preserved_device_settings(target, &defaults);
                }
            },
        )
        .await?
    };
    let applied = apply_restored_state(&app, &state, restored, count).await;
    Ok(Some(BackupRestoreResult {
        settings: applied,
        imported_count: count,
        skipped_profiles,
    }))
}

fn is_private_ipv4(ip: std::net::Ipv4Addr) -> bool {
    let octets = ip.octets();
    ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || (octets[0] == 100 && (octets[1] & 0b1100_0000) == 64)
}

fn is_private_ipv6(ip: std::net::Ipv6Addr) -> bool {
    if let Some(v4) = ip.to_ipv4_mapped() {
        return is_private_ipv4(v4);
    }
    let seg0 = ip.segments()[0];
    ip.is_loopback() || (seg0 & 0xfe00) == 0xfc00 || (seg0 & 0xffc0) == 0xfe80
}

fn is_private_or_loopback_host(parsed: &url::Url) -> bool {
    match parsed.host() {
        Some(url::Host::Domain(d)) => d.eq_ignore_ascii_case("localhost"),
        Some(url::Host::Ipv4(ip)) => is_private_ipv4(ip),
        Some(url::Host::Ipv6(ip)) => is_private_ipv6(ip),
        None => false,
    }
}

fn resolve_webdav_urls(cfg: &WebDavConfig) -> AppResult<(String, String)> {
    let base = cfg.url.trim();
    let parsed = url::Url::parse(base)
        .map_err(|_| AppError::InvalidInput("WebDAV URL must be a valid URL".to_string()))?;
    if parsed.host().is_none() {
        return Err(AppError::InvalidInput(
            "WebDAV URL must include a host".to_string(),
        ));
    }
    let has_password = !cfg.password.is_empty() || parsed.password().is_some();
    match parsed.scheme() {
        "https" => {}
        "http" if !has_password || is_private_or_loopback_host(&parsed) => {}
        "http" => {
            return Err(AppError::InvalidInput(
                "WebDAV with a password requires https:// on public addresses".to_string(),
            ));
        }
        _ => {
            return Err(AppError::InvalidInput(
                "WebDAV URL must start with http:// or https://".to_string(),
            ));
        }
    }
    let file_name = if cfg.file_name.trim().is_empty() {
        "calibox-backup.json"
    } else {
        cfg.file_name.trim()
    };
    if file_name.contains('/') || file_name.contains('\\') || file_name.contains("..") {
        return Err(AppError::InvalidInput(
            "WebDAV backup filename must be a plain file name".to_string(),
        ));
    }
    let trimmed = base.trim_end_matches('/');
    let suffix = format!("/{file_name}");
    if trimmed.ends_with(&suffix) {
        let dir = trimmed[..trimmed.len() - file_name.len()].to_string();
        return Ok((dir, trimmed.to_string()));
    }
    Ok((format!("{trimmed}/"), format!("{trimmed}/{file_name}")))
}

fn apply_webdav_auth(req: reqwest::RequestBuilder, cfg: &WebDavConfig) -> reqwest::RequestBuilder {
    if cfg.username.trim().is_empty() && cfg.password.is_empty() {
        req
    } else {
        req.basic_auth(cfg.username.trim(), Some(cfg.password.as_str()))
    }
}

#[tauri::command]
pub async fn test_webdav_connection(config: WebDavConfig) -> AppResult<String> {
    let (dir_url, _) = resolve_webdav_urls(&config)?;
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(15))
        .build()?;
    let propfind = reqwest::Method::from_bytes(b"PROPFIND")
        .map_err(|e| AppError::Core(format!("Invalid PROPFIND method: {e}")))?;
    let resp = apply_webdav_auth(
        client.request(propfind, &dir_url).header("Depth", "0"),
        &config,
    )
    .send()
    .await?;
    let status = resp.status();
    if status.is_success() || status.as_u16() == 207 {
        return Ok(format!("HTTP {}", status.as_u16()));
    }
    if status.as_u16() == 405 {
        let opt = apply_webdav_auth(client.request(reqwest::Method::OPTIONS, &dir_url), &config)
            .send()
            .await?;
        if opt.status().is_success() {
            return Ok(format!("HTTP {}", opt.status().as_u16()));
        }
    }
    Err(AppError::Core(format!(
        "WebDAV connection failed with HTTP {}",
        status
    )))
}

async fn list_webdav_snapshots_inner(
    client: &reqwest::Client,
    cfg: &WebDavConfig,
    dir_url: &str,
    primary_file_name: &str,
) -> AppResult<Vec<WebDavSnapshotInfo>> {
    let propfind = reqwest::Method::from_bytes(b"PROPFIND")
        .map_err(|e| AppError::Core(format!("Invalid PROPFIND method: {e}")))?;
    let resp = apply_webdav_auth(client.request(propfind, dir_url).header("Depth", "1"), cfg)
        .send()
        .await?;
    let status = resp.status();
    if !(status.is_success() || status.as_u16() == 207) {
        return Err(AppError::Core(format!(
            "WebDAV directory listing failed with HTTP {}",
            status
        )));
    }
    let xml = resp.text().await?;
    Ok(backup::parse_webdav_propfind_snapshots(
        &xml,
        primary_file_name,
    ))
}

#[tauri::command]
pub async fn webdav_list_backups(
    state: State<'_, AppState>,
    config: Option<WebDavConfig>,
) -> AppResult<Vec<WebDavSnapshotInfo>> {
    let settings = state.settings.lock().await.clone();
    let cfg = config.unwrap_or_else(|| settings.webdav.clone());
    let (dir_url, file_url) = resolve_webdav_urls(&cfg)?;
    let primary_name = file_url.rsplit('/').next().unwrap_or("calibox-backup.json");
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(20))
        .build()?;
    list_webdav_snapshots_inner(&client, &cfg, &dir_url, primary_name).await
}

#[tauri::command]
pub async fn webdav_upload_backup(
    state: State<'_, AppState>,
    config: Option<WebDavConfig>,
    password: Option<String>,
) -> AppResult<String> {
    let settings = state.settings.lock().await.clone();
    let cfg = config.unwrap_or_else(|| settings.webdav.clone());
    let (dir_url, file_url) = resolve_webdav_urls(&cfg)?;
    let primary_name = file_url
        .rsplit('/')
        .next()
        .unwrap_or("calibox-backup.json")
        .to_string();
    let envelope = {
        let _guard = state.profile_lock.lock().await;
        backup::build_v2_envelope(&state.paths, settings).await?
    };
    let has_pwd = password
        .as_deref()
        .map(str::trim)
        .is_some_and(|s| !s.is_empty());
    let payload = tokio::task::spawn_blocking(move || {
        backup::serialize_backup_bytes(&envelope, password.as_deref())
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;

    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(30))
        .build()?;

    let mut resp = apply_webdav_auth(client.put(&file_url), &cfg)
        .header("Content-Type", "application/json")
        .body(payload.clone())
        .send()
        .await?;
    if resp.status().as_u16() == 404 || resp.status().as_u16() == 409 {
        if let Ok(mkcol) = reqwest::Method::from_bytes(b"MKCOL") {
            let _ = apply_webdav_auth(client.request(mkcol, &dir_url), &cfg)
                .send()
                .await;
            resp = apply_webdav_auth(client.put(&file_url), &cfg)
                .header("Content-Type", "application/json")
                .body(payload.clone())
                .send()
                .await?;
        }
    }
    if !resp.status().is_success() {
        return Err(AppError::Core(format!(
            "WebDAV upload failed with HTTP {}",
            resp.status()
        )));
    }

    // Best-effort timestamped snapshot upload + rolling 5-snapshot retention cleanup
    let snap_name = backup::snapshot_filename(has_pwd);
    if let Ok(snap_url) = backup::resolve_snapshot_url(&dir_url, &snap_name, &cfg) {
        let snap_ok = apply_webdav_auth(client.put(&snap_url), &cfg)
            .header("Content-Type", "application/json")
            .body(payload)
            .send()
            .await
            .is_ok_and(|r| r.status().is_success());
        if snap_ok {
            if let Ok(items) =
                list_webdav_snapshots_inner(&client, &cfg, &dir_url, &primary_name).await
            {
                for old_name in backup::snapshots_to_prune(&items, MAX_WEBDAV_SNAPSHOTS) {
                    if let Ok(del_url) = backup::resolve_snapshot_url(&dir_url, &old_name, &cfg) {
                        let _ = apply_webdav_auth(client.delete(&del_url), &cfg)
                            .send()
                            .await;
                    }
                }
            }
        }
    }

    Ok("ok".to_string())
}

#[tauri::command]
pub async fn sync_autostart_entry() -> AppResult<()> {
    #[cfg(target_os = "linux")]
    crate::platform::linux::fix_appimage_autostart_entry();
    Ok(())
}

#[tauri::command]
pub async fn webdav_restore_backup(
    app: AppHandle,
    state: State<'_, AppState>,
    config: Option<WebDavConfig>,
    snapshot_file: Option<String>,
    password: Option<String>,
    skip_invalid: Option<bool>,
) -> AppResult<BackupRestoreResult> {
    let existing_settings = state.settings.lock().await.clone();
    let cfg = config.unwrap_or_else(|| existing_settings.webdav.clone());
    let (dir_url, default_file_url) = resolve_webdav_urls(&cfg)?;
    let target_url = match snapshot_file
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(snap) => backup::resolve_snapshot_url(&dir_url, snap, &cfg)?,
        None => default_file_url,
    };
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(30))
        .build()?;
    let mut resp = apply_webdav_auth(client.get(&target_url), &cfg)
        .send()
        .await?;
    if resp.status().as_u16() == 404
        && snapshot_file
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .is_none()
    {
        if let Ok(legacy_url) =
            backup::resolve_snapshot_url(&dir_url, "calibox-android-backup.zip", &cfg)
        {
            if let Ok(fallback_resp) = apply_webdav_auth(client.get(&legacy_url), &cfg)
                .send()
                .await
            {
                if fallback_resp.status().is_success() {
                    resp = fallback_resp;
                }
            }
        }
    }
    if !resp.status().is_success() {
        return Err(AppError::Core(format!(
            "WebDAV restore failed with HTTP {}",
            resp.status()
        )));
    }
    let raw = resp.bytes().await?.to_vec();
    let skip = skip_invalid.unwrap_or(true);
    let pwd = password.clone();
    let envelope =
        tokio::task::spawn_blocking(move || backup::decode_any_backup(&raw, pwd.as_deref()))
            .await
            .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;

    let (restored, count, skipped_profiles) = {
        let _guard = state.profile_lock.lock().await;
        backup::restore_v2_envelope(
            &state.paths,
            envelope,
            Some(&existing_settings),
            skip,
            strip_device_overrides,
            |target, prev| {
                if let Some(p) = prev {
                    merge_preserved_webdav(target, &p.webdav);
                    merge_preserved_device_settings(target, p);
                } else {
                    let defaults = AppSettings::default();
                    merge_preserved_device_settings(target, &defaults);
                }
            },
        )
        .await?
    };
    let applied = apply_restored_state(&app, &state, restored, count).await;
    Ok(BackupRestoreResult {
        settings: applied,
        imported_count: count,
        skipped_profiles,
    })
}

#[tauri::command]
pub async fn get_network_environment() -> AppResult<NetworkEnvironment> {
    tokio::task::spawn_blocking(network::detect_network_environment)
        .await
        .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))
}

#[tauri::command]
pub async fn get_node_health(
    state: State<'_, AppState>,
    fingerprint: Option<String>,
) -> AppResult<NodeHealthSnapshot> {
    let paths = state.paths.clone();
    tokio::task::spawn_blocking(move || {
        let env = network::detect_network_environment();
        network::summarize_bucket(&paths, env, fingerprint.as_deref())
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))
}

#[tauri::command]
pub async fn record_node_probes(
    state: State<'_, AppState>,
    samples: HashMap<String, u32>,
    fingerprint: Option<String>,
) -> AppResult<NodeHealthSnapshot> {
    let paths = state.paths.clone();
    let now_ms = Utc::now().timestamp_millis();
    tokio::task::spawn_blocking(move || {
        let env = network::detect_network_environment();
        let fp = fingerprint
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&env.fingerprint)
            .to_string();
        let _ = network::record_probes_sync(&paths, &fp, &samples, now_ms)?;
        Ok(network::summarize_bucket(&paths, env, Some(&fp)))
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))?
}

#[tauri::command]
pub async fn clear_node_health(state: State<'_, AppState>) -> AppResult<()> {
    let paths = state.paths.clone();
    tokio::task::spawn_blocking(move || network::clear_health_store_sync(&paths))
        .await
        .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))?
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{AppPaths, DownloadProxyConfig, ProfileSourceKind};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;
    use uuid::Uuid;

    fn temp_paths() -> (std::path::PathBuf, AppPaths) {
        let root = std::env::temp_dir().join(format!("calibox-sys-cmd-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();
        (root, paths)
    }

    #[test]
    fn validates_custom_yaml_mapping_requirement() {
        assert!(validate_custom_yaml(&None).is_ok());
        assert!(validate_custom_yaml(&Some("   \n ".to_string())).is_ok());
        assert!(validate_custom_yaml(&Some("dns:\n  ipv6: false\n".to_string())).is_ok());
        assert!(validate_custom_yaml(&Some("- item1\n- item2\n".to_string())).is_err());
        assert!(validate_custom_yaml(&Some("scalar-value".to_string())).is_err());
        assert!(validate_custom_yaml(&Some("bad: [unterminated".to_string())).is_err());
    }

    #[test]
    fn resolves_webdav_urls_and_rejects_traversal_or_bad_schemes() {
        let mut cfg = WebDavConfig {
            url: "https://dav.example.com/backups/".to_string(),
            username: "u".to_string(),
            password: "p".to_string(),
            file_name: String::new(),
        };
        let (dir, file) = resolve_webdav_urls(&cfg).unwrap();
        assert_eq!(dir, "https://dav.example.com/backups/");
        assert_eq!(file, "https://dav.example.com/backups/calibox-backup.json");

        // Does not duplicate suffix when user pasted full file URL
        cfg.url = "https://dav.example.com/backups/custom.json".to_string();
        cfg.file_name = "custom.json".to_string();
        let (dir2, file2) = resolve_webdav_urls(&cfg).unwrap();
        assert_eq!(dir2, "https://dav.example.com/backups/");
        assert_eq!(file2, "https://dav.example.com/backups/custom.json");

        // Rejects non-HTTP(S) schemes and path traversal in file_name
        cfg.url = "ftp://dav.example.com/backups".to_string();
        assert!(resolve_webdav_urls(&cfg).is_err());

        cfg.url = "https://dav.example.com/backups".to_string();
        for bad_name in ["../secret.json", "sub/backup.json", "sub\\backup.json"] {
            cfg.file_name = bad_name.to_string();
            assert!(resolve_webdav_urls(&cfg).is_err(), "{bad_name}");
        }
    }

    #[test]
    fn merge_preserved_webdav_only_keeps_password_for_same_endpoint_and_user() {
        let existing = WebDavConfig {
            url: "https://dav.example.com/calibox".to_string(),
            username: "alice".to_string(),
            password: "top-secret-password".to_string(),
            file_name: "calibox-backup.json".to_string(),
        };

        // Matching URL + user with stripped password -> password restored
        let mut same = AppSettings::default();
        same.webdav.url = "https://dav.example.com/calibox".to_string();
        same.webdav.username = "alice".to_string();
        merge_preserved_webdav(&mut same, &existing);
        assert_eq!(same.webdav.password, "top-secret-password");

        // Different URL or username -> must NOT leak existing password
        let mut attacker = AppSettings::default();
        attacker.webdav.url = "https://evil.example.net/calibox".to_string();
        attacker.webdav.username = "alice".to_string();
        merge_preserved_webdav(&mut attacker, &existing);
        assert!(attacker.webdav.password.is_empty());

        // Blank URL in backup -> preserves existing WebDAV configuration
        let mut blank = AppSettings::default();
        merge_preserved_webdav(&mut blank, &existing);
        assert_eq!(blank.webdav, existing);
    }

    #[tokio::test]
    async fn backup_bundle_strips_webdav_password_and_validates_on_restore() {
        let (src_root, src_paths) = temp_paths();
        let (dst_root, dst_paths) = temp_paths();

        let p1 = profile_store::insert_new_profile(
            &src_paths,
            Some("alpha".to_string()),
            "Alpha".to_string(),
            ProfileSourceKind::Local,
            None,
            HashMap::new(),
            DownloadProxyConfig::default(),
            "outbounds:\n  - name: DIRECT\n    type: direct\n",
            true,
            None,
            None,
            true,
        )
        .await
        .unwrap();
        let p2 = profile_store::insert_new_profile(
            &src_paths,
            Some("beta".to_string()),
            "Beta".to_string(),
            ProfileSourceKind::Subscription,
            Some("https://sub.example.com/b.yaml".to_string()),
            HashMap::new(),
            DownloadProxyConfig::default(),
            "outbounds:\n  - name: DIRECT\n    type: direct\n",
            false,
            None,
            Some(12),
            true,
        )
        .await
        .unwrap();

        let mut exported_settings = AppSettings::default();
        exported_settings.language = "en-US".to_string();
        exported_settings.webdav = WebDavConfig {
            url: "https://dav.example.com/box".to_string(),
            username: "bob".to_string(),
            password: "must-not-be-exported".to_string(),
            file_name: "calibox-backup.json".to_string(),
        };

        let mut bundle = build_backup_bundle(&src_paths, exported_settings.clone())
            .await
            .unwrap();
        assert!(bundle.settings.webdav.password.is_empty());
        assert_eq!(bundle.profiles.len(), 2);
        assert!(bundle.yamls.contains_key(&p1.id));
        assert!(bundle.yamls.contains_key(&p2.id));

        // Force both profiles active in tampered bundle -> restore normalizes to single active
        bundle.profiles[0].active = true;
        bundle.profiles[1].active = true;

        let (restored, count) =
            restore_backup_bundle(&dst_paths, bundle.clone(), Some(&exported_settings))
                .await
                .unwrap();
        assert_eq!(count, 2);
        assert_eq!(restored.language, "en-US");
        assert_eq!(restored.webdav.password, "must-not-be-exported");

        let restored_profiles = profile_store::list_profiles(&dst_paths).await.unwrap();
        assert_eq!(restored_profiles.iter().filter(|p| p.active).count(), 1);

        // Reject duplicate profile IDs
        let mut dup_bundle = bundle.clone();
        dup_bundle.profiles[1].id = dup_bundle.profiles[0].id.clone();
        assert!(restore_backup_bundle(&dst_paths, dup_bundle, None)
            .await
            .is_err());

        // Reject missing YAML entry
        let mut missing_yaml = bundle.clone();
        missing_yaml.yamls.remove("beta");
        assert!(restore_backup_bundle(&dst_paths, missing_yaml, None)
            .await
            .is_err());

        // Reject path-traversal profile ID
        let mut traversal = bundle;
        traversal.profiles[0].id = "../escape".to_string();
        traversal
            .yamls
            .insert("../escape".to_string(), "outbounds: []\n".to_string());
        assert!(restore_backup_bundle(&dst_paths, traversal, None)
            .await
            .is_err());

        let _ = std::fs::remove_dir_all(&src_root);
        let _ = std::fs::remove_dir_all(&dst_root);
    }

    #[tokio::test]
    async fn probe_single_target_classifies_http_statuses() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            for status_line in [
                "HTTP/1.1 204 No Content",
                "HTTP/1.1 302 Found\r\nLocation: /next",
                "HTTP/1.1 503 Service Unavailable",
            ] {
                let (mut sock, _) = listener.accept().await.unwrap();
                let mut buf = [0u8; 512];
                let _ = sock.read(&mut buf).await;
                let resp =
                    format!("{status_line}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                let _ = sock.write_all(resp.as_bytes()).await;
            }
        });

        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .no_proxy()
            .build()
            .unwrap();
        let url = format!("http://{addr}/generate_204");

        let r204 = probe_single_target(&client, "T204", &url).await;
        assert!(r204.ok);
        assert_eq!(r204.status, Some(204));
        assert!(r204.error.is_none());

        let r302 = probe_single_target(&client, "T302", &url).await;
        assert!(r302.ok);
        assert_eq!(r302.status, Some(302));

        let r503 = probe_single_target(&client, "T503", &url).await;
        assert!(!r503.ok);
        assert_eq!(r503.status, Some(503));
        assert!(r503.error.as_deref().unwrap_or("").contains("503"));

        let _ = server.await;
    }

    #[tokio::test]
    async fn restore_backup_keeps_device_settings_and_clears_exported_controller_secret() {
        use crate::state::{CloseAction, ControllerConfig, ControllerSource, WindowGeometry};

        let (src_root, src_paths) = temp_paths();
        let (dst_root, dst_paths) = temp_paths();

        profile_store::insert_new_profile(
            &src_paths,
            Some("p1".to_string()),
            "P1".to_string(),
            ProfileSourceKind::Local,
            None,
            HashMap::new(),
            DownloadProxyConfig::default(),
            "outbounds:\n  - name: DIRECT\n    type: direct\n",
            true,
            None,
            None,
            true,
        )
        .await
        .unwrap();

        let mut backup_settings = AppSettings::default();
        backup_settings.language = "ja".to_string();
        backup_settings.pure_black = true;
        backup_settings.core_binary_path = Some("/backup/bin/calibox-core".to_string());
        backup_settings.manual_controller = Some(ControllerConfig {
            host: "10.0.0.2".to_string(),
            port: 9999,
            secret: "backup-manual".to_string(),
            use_tls: true,
            source: ControllerSource::Manual,
        });
        backup_settings.controller_host = "0.0.0.0".to_string();
        backup_settings.controller_port = 9998;
        backup_settings.controller_secret = "backup-secret".to_string();
        backup_settings.start_core_on_launch = true;
        backup_settings.close_action = CloseAction::Quit;
        backup_settings.system_proxy_enabled = true;
        backup_settings.system_proxy_mode = "pac".to_string();
        backup_settings.system_proxy_bypass = "backup.local".to_string();
        backup_settings.pac_script =
            Some("function FindProxyForURL(){return 'DIRECT';}".to_string());
        backup_settings.tun_enabled = Some(true);
        backup_settings.allow_lan = true;
        backup_settings.geoip_url = Some("https://backup.example/geoip.dat".to_string());
        backup_settings.geosite_url = Some("https://backup.example/geosite.dat".to_string());
        backup_settings.check_core_updates = false;
        backup_settings.window_geometry = Some(WindowGeometry {
            width: 800,
            height: 600,
            x: Some(1),
            y: Some(2),
            maximized: true,
        });

        let mut bundle = build_backup_bundle(&src_paths, backup_settings)
            .await
            .unwrap();
        assert!(bundle.settings.controller_secret.is_empty());
        bundle.settings.controller_secret = "injected-secret".to_string();

        let mut local = AppSettings::default();
        local.language = "en-US".to_string();
        local.pure_black = false;
        local.core_binary_path = Some("/local/bin/calibox-core".to_string());
        local.manual_controller = Some(ControllerConfig {
            host: "127.0.0.1".to_string(),
            port: 9191,
            secret: "local-manual".to_string(),
            use_tls: false,
            source: ControllerSource::Manual,
        });
        local.controller_host = "127.0.0.2".to_string();
        local.controller_port = 9091;
        local.controller_secret = "local-secret".to_string();
        local.start_core_on_launch = false;
        local.close_action = CloseAction::Hide;
        local.system_proxy_enabled = false;
        local.system_proxy_mode = "manual".to_string();
        local.system_proxy_bypass = "localhost".to_string();
        local.pac_script =
            Some("function FindProxyForURL(){return 'PROXY 127.0.0.1:7890';}".to_string());
        local.tun_enabled = Some(false);
        local.allow_lan = false;
        local.geoip_url = Some("https://local.example/geoip.dat".to_string());
        local.geosite_url = Some("https://local.example/geosite.dat".to_string());
        local.check_core_updates = true;
        local.window_geometry = Some(WindowGeometry {
            width: 1400,
            height: 900,
            x: Some(20),
            y: Some(30),
            maximized: false,
        });

        let (restored, count) = restore_backup_bundle(&dst_paths, bundle, Some(&local))
            .await
            .unwrap();
        assert_eq!(count, 1);
        assert_eq!(restored.language, "ja");
        assert!(restored.pure_black);
        assert_eq!(restored.core_binary_path, local.core_binary_path);
        assert_eq!(restored.manual_controller, local.manual_controller);
        assert_eq!(restored.controller_host, "127.0.0.2");
        assert_eq!(restored.controller_port, 9091);
        assert_eq!(restored.controller_secret, "local-secret");
        assert_eq!(restored.start_core_on_launch, local.start_core_on_launch);
        assert_eq!(restored.close_action, local.close_action);
        assert_eq!(restored.system_proxy_enabled, local.system_proxy_enabled);
        assert_eq!(restored.system_proxy_mode, local.system_proxy_mode);
        assert_eq!(restored.system_proxy_bypass, local.system_proxy_bypass);
        assert_eq!(restored.pac_script, local.pac_script);
        assert_eq!(restored.tun_enabled, local.tun_enabled);
        assert_eq!(restored.allow_lan, local.allow_lan);
        assert_eq!(restored.geoip_url, local.geoip_url);
        assert_eq!(restored.geosite_url, local.geosite_url);
        assert_eq!(restored.check_core_updates, local.check_core_updates);
        assert_eq!(restored.window_geometry, local.window_geometry);

        let _ = std::fs::remove_dir_all(&src_root);
        let _ = std::fs::remove_dir_all(&dst_root);
    }

    #[test]
    fn validate_settings_update_blocks_direct_core_binary_changes_and_sanitizes_names() {
        let mut current = AppSettings::default();
        current.core_binary_path = Some("/opt/calibox-core".to_string());

        let same = current.clone();
        assert!(validate_settings_update(&current, &same).is_ok());

        let mut cleared = current.clone();
        cleared.core_binary_path = None;
        assert!(validate_settings_update(&current, &cleared).is_ok());

        let mut changed = current.clone();
        changed.core_binary_path = Some("/tmp/other-binary".to_string());
        assert!(validate_settings_update(&current, &changed).is_err());

        let sanitized = sanitize_dialog_file_name("../dir/bad:name?.yaml", "fallback.yaml");
        assert!(!sanitized.contains('/'));
        assert!(!sanitized.contains('\\'));
        assert!(!sanitized.starts_with('.'));
        assert_eq!(
            sanitize_dialog_file_name("   ", "fallback.yaml"),
            "fallback.yaml"
        );

        let (root, _paths) = temp_paths();
        assert!(validate_selected_core_binary(&root).is_err());
        let file = root.join("calibox-core");
        std::fs::write(&file, b"bin").unwrap();
        assert!(validate_selected_core_binary(&file).is_ok());
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn backup_custom_yaml_cannot_change_listeners() {
        let strip = |raw: &str| {
            let mut yaml = Some(raw.to_string());
            strip_device_overrides(&mut yaml).unwrap();
            yaml
        };
        let kept = "# mine\ndns:\n  ipv6: false\n";
        assert_eq!(strip(kept).as_deref(), Some(kept));
        assert_eq!(strip("api: { listen: '0.0.0.0:1' }\n"), None);
        assert_eq!(
            strip("inbounds: []\nconfig: { updates: {} }\ndns: { ipv6: false }\n").as_deref(),
            Some("dns:\n  ipv6: false\n")
        );
    }

    #[test]
    fn resolve_webdav_urls_requires_https_for_public_password_endpoints() {
        let cfg = |url: &str, password: &str| WebDavConfig {
            url: url.to_string(),
            username: "u".to_string(),
            password: password.to_string(),
            file_name: "calibox-backup.json".to_string(),
        };

        assert!(resolve_webdav_urls(&cfg("http://dav.example.com/box", "pw")).is_err());
        assert!(resolve_webdav_urls(&cfg("http://u:pw@dav.example.com/box", "")).is_err());
        assert!(resolve_webdav_urls(&cfg("http://dav.example.com/box", "")).is_ok());
        assert!(resolve_webdav_urls(&cfg("https://dav.example.com/box", "pw")).is_ok());
        for private_url in [
            "http://127.0.0.1:8080/dav",
            "http://localhost:8080/dav",
            "http://192.168.1.10:8080/dav",
            "http://10.0.0.5:8080/dav",
            "http://172.16.0.5:8080/dav",
            "http://[::1]:8080/dav",
            "http://[fd00::1]:8080/dav",
        ] {
            assert!(
                resolve_webdav_urls(&cfg(private_url, "pw")).is_ok(),
                "{private_url}"
            );
        }
    }
}
