use std::collections::{BTreeSet, HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, State};
use tauri_plugin_opener::OpenerExt;

use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::profile::store as profile_store;
use crate::settings;
use crate::state::{
    AppSettings, AppState, ConnectivityTargetResult, CoreRunState, DeepLinkImportPayload,
    OutboundIpInfo, ProfileMeta, ResourceFileInfo, SystemProxyStatus, TunStatus,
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
pub async fn prepare_tun_privilege(
    app: AppHandle,
    state: State<'_, AppState>,
) -> AppResult<TunStatus> {
    tun::prepare_tun_privilege(&app, &state).await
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

#[tauri::command]
pub async fn update_app_settings(
    app: AppHandle,
    state: State<'_, AppState>,
    mut settings: AppSettings,
) -> AppResult<AppSettings> {
    validate_custom_yaml(&settings.config_overrides.custom_yaml)?;

    let (should_reload, proxy_changed, language_changed) = {
        let prev = state.settings.lock().await;
        settings.tun_enabled = prev.tun_enabled;
        if settings.window_geometry.is_none() {
            settings.window_geometry = prev.window_geometry.clone();
        }
        let reload = prev.fill_compatible_defaults != settings.fill_compatible_defaults
            || prev.geo_source.preset != settings.geo_source.preset
            || prev.geo_source.geoip_url != settings.geo_source.geoip_url
            || prev.geo_source.geosite_url != settings.geo_source.geosite_url
            || prev.geo_source.mmdb_url != settings.geo_source.mmdb_url
            || prev.geo_source.asn_url != settings.geo_source.asn_url
            || prev.config_overrides != settings.config_overrides;
        let proxy = prev.system_proxy_bypass != settings.system_proxy_bypass
            || prev.system_proxy_mode != settings.system_proxy_mode
            || prev.pac_script != settings.pac_script;
        let lang = prev.language != settings.language;
        (reload, proxy, lang)
    };

    settings::save_settings(&state.paths, &settings)?;
    *state.settings.lock().await = settings.clone();
    state
        .minimize_to_tray_flag
        .store(settings.minimize_to_tray, Ordering::SeqCst);

    if should_reload {
        let _ = manager::reload_core_config(&app, &state).await;
    }

    if proxy_changed && *state.system_proxy_managed.lock().await {
        let _ = sysproxy::set_system_proxy(&app, &state, true).await;
    }

    if language_changed {
        crate::tray::rebuild_or_sync_tray(&app).await;
    }

    Ok(settings)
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
pub async fn quit_app(app: AppHandle) -> AppResult<()> {
    crate::quit_app_cleanly(&app);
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
    opt.map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

#[tauri::command]
pub async fn probe_outbound_ip(state: State<'_, AppState>) -> AppResult<OutboundIpInfo> {
    let core_running = state.core_status.lock().await.state == CoreRunState::Running;
    let port = *state.active_proxy_port.lock().await;

    let mut builder = reqwest::Client::builder().timeout(Duration::from_secs(5));
    if core_running {
        let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{}", port))
            .map_err(|e| AppError::Core(format!("Invalid local proxy URL: {}", e)))?;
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
    let text = resp.text().await?;
    let ip_str = text.trim().to_string();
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

pub fn is_valid_lan_ipv4(ip: Ipv4Addr) -> bool {
    if ip.is_loopback()
        || ip.is_link_local()
        || ip.is_unspecified()
        || ip.is_multicast()
        || ip.is_broadcast()
    {
        return false;
    }
    let octets = ip.octets();
    // Exclude 127.*, 169.254.*, and TUN 198.18.*
    if octets[0] == 127
        || (octets[0] == 169 && octets[1] == 254)
        || (octets[0] == 198 && octets[1] == 18)
    {
        return false;
    }
    ip.is_private()
}

fn parse_ip_addr_linux(output: &str, set: &mut BTreeSet<Ipv4Addr>) {
    for line in output.lines() {
        let mut tokens = line.split_whitespace();
        while let Some(tok) = tokens.next() {
            if tok == "inet" {
                if let Some(cidr) = tokens.next() {
                    let ip_part = cidr.split('/').next().unwrap_or("");
                    if let Ok(ip) = ip_part.parse::<Ipv4Addr>() {
                        if is_valid_lan_ipv4(ip) {
                            set.insert(ip);
                        }
                    }
                }
            }
        }
    }
}

#[cfg_attr(not(any(target_os = "macos", test)), allow(dead_code))]
fn parse_ifconfig_macos(output: &str, set: &mut BTreeSet<Ipv4Addr>) {
    for line in output.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("inet ") {
            if let Some(ip_str) = rest.split_whitespace().next() {
                if let Ok(ip) = ip_str.parse::<Ipv4Addr>() {
                    if is_valid_lan_ipv4(ip) {
                        set.insert(ip);
                    }
                }
            }
        }
    }
}

#[cfg_attr(not(any(target_os = "windows", test)), allow(dead_code))]
fn parse_ipconfig_windows(output: &str, set: &mut BTreeSet<Ipv4Addr>) {
    for line in output.lines() {
        if !line.contains("IPv4") && !line.contains("IP Address") {
            continue;
        }
        if let Some((_, rhs)) = line.split_once(':') {
            let candidate = rhs
                .trim()
                .trim_end_matches("(Preferred)")
                .trim();
            if let Ok(ip) = candidate.parse::<Ipv4Addr>() {
                if is_valid_lan_ipv4(ip) {
                    set.insert(ip);
                }
            }
        }
    }
}

fn collect_lan_ips_blocking() -> Vec<String> {
    let mut set = BTreeSet::new();

    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
        if sock.connect("8.8.8.8:80").is_ok() {
            if let Ok(SocketAddr::V4(addr)) = sock.local_addr() {
                if is_valid_lan_ipv4(*addr.ip()) {
                    set.insert(*addr.ip());
                }
            }
        }
    }

    #[cfg(target_os = "linux")]
    {
        if let Ok(out) = std::process::Command::new("ip")
            .args(["-4", "-o", "addr"])
            .output()
        {
            if out.status.success() {
                parse_ip_addr_linux(&String::from_utf8_lossy(&out.stdout), &mut set);
            }
        }
    }

    #[cfg(target_os = "macos")]
    {
        if let Ok(out) = std::process::Command::new("ifconfig").output() {
            if out.status.success() {
                parse_ifconfig_macos(&String::from_utf8_lossy(&out.stdout), &mut set);
            }
        }
    }

    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x08000000;
        if let Ok(out) = std::process::Command::new("ipconfig")
            .creation_flags(CREATE_NO_WINDOW)
            .output()
        {
            if out.status.success() {
                parse_ipconfig_windows(&String::from_utf8_lossy(&out.stdout), &mut set);
            }
        }
    }

    set.into_iter().map(|ip| ip.to_string()).collect()
}

#[tauri::command]
pub async fn get_lan_ips() -> AppResult<Vec<String>> {
    let ips = tokio::task::spawn_blocking(collect_lan_ips_blocking)
        .await
        .map_err(|e| AppError::Core(format!("Failed to collect LAN IPs: {}", e)))?;
    Ok(ips)
}

#[tauri::command]
pub async fn export_text_file(dest_path: String, content: String) -> AppResult<()> {
    let trimmed = dest_path.trim();
    if trimmed.is_empty() {
        return Err(AppError::InvalidInput(
            "Destination path cannot be empty".to_string(),
        ));
    }
    tokio::fs::write(trimmed, content.as_bytes()).await?;
    Ok(())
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
            let error = if ok {
                None
            } else {
                Some(format!("HTTP {}", resp.status()))
            };
            ConnectivityTargetResult {
                name: name.to_string(),
                url: url.to_string(),
                ok,
                status: Some(code),
                latency_ms: Some(start.elapsed().as_millis() as u64),
                error,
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
        let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{}", port))
            .map_err(|e| AppError::Core(format!("Invalid local proxy URL: {}", e)))?;
        builder = builder.proxy(proxy);
    } else {
        builder = builder.no_proxy();
    }
    let client = builder.build()?;

    let (r1, r2, r3, r4) = tokio::join!(
        probe_single_target(&client, "Google 204", "https://www.gstatic.com/generate_204"),
        probe_single_target(&client, "GitHub", "https://github.com"),
        probe_single_target(&client, "Cloudflare", "https://cp.cloudflare.com/generate_204"),
        probe_single_target(&client, "Apple", "http://captive.apple.com/hotspot-detect.html"),
    );

    Ok(vec![r1, r2, r3, r4])
}

#[tauri::command]
pub async fn list_geo_resources(state: State<'_, AppState>) -> AppResult<Vec<ResourceFileInfo>> {
    const RESOURCE_FILES: &[&str] = &[
        "geoip.dat",
        "geosite.dat",
        "country.mmdb",
        "GeoLite2-ASN.mmdb",
        "cache.db",
    ];

    let mut results = Vec::with_capacity(RESOURCE_FILES.len());
    for name in RESOURCE_FILES {
        let path = state.paths.work_dir.join(name);
        let path_str = path.to_string_lossy().to_string();
        match tokio::fs::metadata(&path).await {
            Ok(meta) if meta.is_file() => {
                let modified_at = meta
                    .modified()
                    .ok()
                    .map(|t| DateTime::<Utc>::from(t).to_rfc3339());
                results.push(ResourceFileInfo {
                    name: (*name).to_string(),
                    path: path_str,
                    exists: true,
                    byte_size: meta.len(),
                    modified_at,
                });
            }
            _ => results.push(ResourceFileInfo {
                name: (*name).to_string(),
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
                "Unknown directory target: {}",
                other
            )))
        }
    };
    tokio::fs::create_dir_all(&dir).await?;
    app.opener()
        .open_path(dir.to_string_lossy().as_ref(), None::<&str>)
        .map_err(|e| AppError::Core(format!("Failed to open directory: {}", e)))?;
    Ok(())
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BackupBundle {
    version: u32,
    exported_at: String,
    settings: AppSettings,
    profiles: Vec<ProfileMeta>,
    yamls: HashMap<String, String>,
}

async fn build_backup_bundle(
    paths: &crate::state::AppPaths,
    settings: AppSettings,
) -> AppResult<BackupBundle> {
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

async fn export_backup_to_paths(
    paths: &crate::state::AppPaths,
    settings: AppSettings,
    dest_path: &str,
) -> AppResult<()> {
    let trimmed = dest_path.trim();
    if trimmed.is_empty() {
        return Err(AppError::InvalidInput(
            "Destination path cannot be empty".to_string(),
        ));
    }
    let bundle = build_backup_bundle(paths, settings).await?;
    let json = serde_json::to_string_pretty(&bundle)?;
    tokio::fs::write(trimmed, json.as_bytes()).await?;
    Ok(())
}

async fn restore_backup_bundle(
    paths: &crate::state::AppPaths,
    mut bundle: BackupBundle,
) -> AppResult<(AppSettings, usize)> {
    validate_custom_yaml(&bundle.settings.config_overrides.custom_yaml)?;

    let mut seen_ids = HashSet::new();
    for p in &bundle.profiles {
        profile_store::validate_profile_id(&p.id)?;
        if !seen_ids.insert(p.id.clone()) {
            return Err(AppError::InvalidInput(format!(
                "Duplicate profile id in backup: {}",
                p.id
            )));
        }
        if !bundle.yamls.contains_key(&p.id) {
            return Err(AppError::InvalidInput(format!(
                "Backup missing YAML content for profile: {}",
                p.id
            )));
        }
    }
    for id in bundle.yamls.keys() {
        profile_store::validate_profile_id(id)?;
    }

    // Ensure at most one active profile (and at least one if non-empty)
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

    let imported_count = bundle.profiles.len();
    for p in &bundle.profiles {
        if let Some(yaml) = bundle.yamls.get(&p.id) {
            profile_store::write_profile_file_atomic(paths, &p.id, yaml).await?;
        }
    }
    profile_store::save_profiles_index(paths, &bundle.profiles).await?;
    settings::save_settings(paths, &bundle.settings)?;

    Ok((bundle.settings, imported_count))
}

async fn import_backup_from_paths(
    paths: &crate::state::AppPaths,
    src_path: &str,
) -> AppResult<(AppSettings, usize)> {
    let trimmed = src_path.trim();
    if trimmed.is_empty() {
        return Err(AppError::InvalidInput(
            "Source path cannot be empty".to_string(),
        ));
    }

    let raw = tokio::fs::read_to_string(trimmed).await?;
    let bundle: BackupBundle = serde_json::from_str(&raw)?;
    restore_backup_bundle(paths, bundle).await
}

#[tauri::command]
pub async fn export_backup(state: State<'_, AppState>, dest_path: String) -> AppResult<()> {
    let trimmed = dest_path.trim();
    if trimmed.is_empty() {
        return Err(AppError::InvalidInput(
            "Destination path cannot be empty".to_string(),
        ));
    }

    let settings = state.settings.lock().await.clone();
    let _guard = state.profile_lock.lock().await;
    export_backup_to_paths(&state.paths, settings, trimmed).await
}

#[tauri::command]
pub async fn import_backup(
    app: AppHandle,
    state: State<'_, AppState>,
    src_path: String,
) -> AppResult<AppSettings> {
    let trimmed = src_path.trim();
    if trimmed.is_empty() {
        return Err(AppError::InvalidInput(
            "Source path cannot be empty".to_string(),
        ));
    }

    let (restored_settings, imported_count) = {
        let _guard = state.profile_lock.lock().await;
        import_backup_from_paths(&state.paths, trimmed).await?
    };

    *state.settings.lock().await = restored_settings.clone();
    state
        .minimize_to_tray_flag
        .store(restored_settings.minimize_to_tray, Ordering::SeqCst);

    let _ = app.emit(
        "profiles-updated",
        serde_json::json!({ "imported": imported_count }),
    );

    let is_running = matches!(state.core_status.lock().await.state, CoreRunState::Running);
    if is_running {
        let _ = manager::reload_core_config(&app, &state).await;
    }

    crate::tray::rebuild_or_sync_tray(&app).await;
    Ok(restored_settings)
}

#[tauri::command]
pub async fn drain_pending_deep_links(
    state: State<'_, AppState>,
) -> AppResult<Vec<DeepLinkImportPayload>> {
    let mut guard = state.pending_deep_links.lock().await;
    Ok(std::mem::take(&mut *guard))
}

#[tauri::command]
pub async fn sync_outbound_mode(
    app: AppHandle,
    state: State<'_, AppState>,
    mode: String,
) -> AppResult<()> {
    let normalized = mode.trim().to_ascii_lowercase();
    if !matches!(normalized.as_str(), "rule" | "global" | "direct") {
        return Err(AppError::InvalidInput(format!(
            "Invalid outbound mode: {}",
            mode
        )));
    }
    *state.current_outbound_mode.lock().await = Some(normalized);
    crate::tray::sync_tray_state(&app).await;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filters_lan_ipv4_addresses_correctly() {
        assert!(!is_valid_lan_ipv4(Ipv4Addr::new(127, 0, 0, 1)));
        assert!(!is_valid_lan_ipv4(Ipv4Addr::new(169, 254, 10, 5)));
        assert!(!is_valid_lan_ipv4(Ipv4Addr::new(198, 18, 0, 1)));
        assert!(!is_valid_lan_ipv4(Ipv4Addr::new(0, 0, 0, 0)));
        assert!(!is_valid_lan_ipv4(Ipv4Addr::new(8, 8, 8, 8)));

        assert!(is_valid_lan_ipv4(Ipv4Addr::new(192, 168, 1, 100)));
        assert!(is_valid_lan_ipv4(Ipv4Addr::new(10, 0, 0, 2)));
        assert!(is_valid_lan_ipv4(Ipv4Addr::new(172, 16, 0, 1)));
        assert!(is_valid_lan_ipv4(Ipv4Addr::new(172, 31, 255, 254)));
        assert!(!is_valid_lan_ipv4(Ipv4Addr::new(172, 32, 0, 1)));
    }

    #[test]
    fn parses_platform_interface_outputs_with_filtering_and_dedup() {
        let mut set = BTreeSet::new();
        let linux_out = "\
1: lo    inet 127.0.0.1/8 scope host lo\\       valid_lft forever preferred_lft forever
2: eth0    inet 192.168.1.42/24 brd 192.168.1.255 scope global dynamic eth0\\       valid_lft 86399sec
3: utun    inet 198.18.0.1/16 scope global utun\\       valid_lft forever
4: wlan0    inet 10.0.0.15/24 brd 10.0.0.255 scope global wlan0
5: eth1    inet 169.254.12.34/16 scope link eth1
";
        parse_ip_addr_linux(linux_out, &mut set);

        let macos_out = "\
\tinet 127.0.0.1 netmask 0xff000000
\tinet 192.168.1.42 netmask 0xffffff00 broadcast 192.168.1.255
\tinet 172.20.10.2 netmask 0xfffffff0 broadcast 172.20.10.15
\tinet 198.18.0.1 --> 198.18.0.1 netmask 0xffff0000
";
        parse_ifconfig_macos(macos_out, &mut set);

        let win_out = "\
   IPv4 Address. . . . . . . . . . . : 192.168.50.8(Preferred)
   IPv4 Address. . . . . . . . . . . : 169.254.1.2
";
        parse_ipconfig_windows(win_out, &mut set);

        let result: Vec<String> = set.into_iter().map(|ip| ip.to_string()).collect();
        assert_eq!(
            result,
            vec!["10.0.0.15", "172.20.10.2", "192.168.1.42", "192.168.50.8"]
        );
    }

    fn temp_backup_paths() -> (std::path::PathBuf, crate::state::AppPaths) {
        let base = std::env::temp_dir().join(format!("calibox-test-{}", uuid::Uuid::new_v4()));
        let paths = crate::state::AppPaths {
            config_dir: base.join("config"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work-dir"),
            data_dir: base.join("data"),
        };
        (base, paths)
    }

    #[tokio::test]
    async fn backup_export_wipe_import_round_trip_restores_all_state() {
        use crate::state::{DownloadProxyConfig, ProfileSourceKind};

        let (base, paths) = temp_backup_paths();
        let backup_file = base.join("backup.json");
        std::fs::create_dir_all(&base).unwrap();

        let mut orig_settings = AppSettings::default();
        orig_settings.system_proxy_mode = "pac".to_string();
        orig_settings.pac_script = Some("function FindProxyForURL(u,h){return \"DIRECT\";}".to_string());
        orig_settings.tun_enabled = Some(true);
        orig_settings.language = "en-US".to_string();
        settings::save_settings(&paths, &orig_settings).unwrap();

        let p1 = profile_store::insert_new_profile(
            &paths,
            None,
            "Local One".to_string(),
            ProfileSourceKind::Local,
            None,
            HashMap::new(),
            DownloadProxyConfig::default(),
            "mixed-port: 7890\nmode: rule\n",
            true,
            None,
            None,
            true,
        )
        .await
        .unwrap();

        let p2 = profile_store::insert_new_profile(
            &paths,
            None,
            "Sub Two".to_string(),
            ProfileSourceKind::Subscription,
            Some("https://example.com/sub".to_string()),
            HashMap::new(),
            DownloadProxyConfig::default(),
            "mixed-port: 7891\nmode: global\n",
            false,
            None,
            Some(12),
            true,
        )
        .await
        .unwrap();

        export_backup_to_paths(&paths, orig_settings.clone(), backup_file.to_str().unwrap())
            .await
            .expect("export_backup_to_paths should succeed");

        // Wipe config and data directories completely
        std::fs::remove_dir_all(&paths.config_dir).unwrap();
        std::fs::remove_dir_all(&paths.data_dir).unwrap();
        assert!(!paths.settings_file().exists());
        assert!(!paths.profiles_index_file().exists());

        let (restored_settings, count) =
            import_backup_from_paths(&paths, backup_file.to_str().unwrap())
                .await
                .expect("import_backup_from_paths should succeed");
        assert_eq!(count, 2);
        assert_eq!(restored_settings.system_proxy_mode, "pac");
        assert_eq!(restored_settings.tun_enabled, Some(true));

        // Verify settings.json, profiles.json, and each profile's .yaml file on disk
        let disk_settings = settings::load_settings(&paths);
        assert_eq!(disk_settings.system_proxy_mode, "pac");
        assert_eq!(disk_settings.pac_script, orig_settings.pac_script);
        assert_eq!(disk_settings.tun_enabled, Some(true));
        assert_eq!(disk_settings.language, "en-US");

        assert!(paths.profiles_index_file().is_file());
        let restored_profiles = profile_store::list_profiles(&paths).await.unwrap();
        assert_eq!(restored_profiles.len(), 2);
        assert_eq!(restored_profiles[0].id, p1.id);
        assert!(restored_profiles[0].active);
        assert_eq!(restored_profiles[1].id, p2.id);
        assert!(!restored_profiles[1].active);

        assert_eq!(
            profile_store::read_profile_yaml(&paths, &p1.id).await.unwrap(),
            "mixed-port: 7890\nmode: rule\n"
        );
        assert_eq!(
            profile_store::read_profile_yaml(&paths, &p2.id).await.unwrap(),
            "mixed-port: 7891\nmode: global\n"
        );

        let _ = std::fs::remove_dir_all(&base);
    }

    #[tokio::test]
    async fn backup_import_rejects_path_traversal_profile_ids() {
        use crate::state::{DownloadProxyConfig, ProfileSourceKind};

        let (base, paths) = temp_backup_paths();
        std::fs::create_dir_all(&base).unwrap();

        for bad_id in ["../evil", "a/b", "a\\b", "..", ""] {
            let mut yamls = HashMap::new();
            yamls.insert(bad_id.to_string(), "mixed-port: 7890\n".to_string());
            let bundle = BackupBundle {
                version: 1,
                exported_at: Utc::now().to_rfc3339(),
                settings: AppSettings::default(),
                profiles: vec![ProfileMeta {
                    id: bad_id.to_string(),
                    name: "Bad".to_string(),
                    source: ProfileSourceKind::Local,
                    url: None,
                    headers: HashMap::new(),
                    download_proxy: DownloadProxyConfig::default(),
                    updated_at: Utc::now().to_rfc3339(),
                    active: true,
                    byte_size: 17,
                    subscription_info: None,
                    update_interval_hours: None,
                    auto_update: true,
                }],
                yamls,
            };
            let backup_file = base.join("bad-backup.json");
            std::fs::write(&backup_file, serde_json::to_string(&bundle).unwrap()).unwrap();

            let err = import_backup_from_paths(&paths, backup_file.to_str().unwrap())
                .await
                .expect_err("path-traversal profile ID must be rejected");
            assert!(
                matches!(err, AppError::InvalidInput(_)),
                "expected InvalidInput error for '{}', got {:?}",
                bad_id,
                err
            );
        }

        // Also reject path-traversal key lurking only in yamls map
        let mut yamls = HashMap::new();
        yamls.insert("valid-id".to_string(), "mixed-port: 7890\n".to_string());
        yamls.insert("../escape".to_string(), "mixed-port: 7890\n".to_string());
        let bundle = BackupBundle {
            version: 1,
            exported_at: Utc::now().to_rfc3339(),
            settings: AppSettings::default(),
            profiles: vec![ProfileMeta {
                id: "valid-id".to_string(),
                name: "Valid".to_string(),
                source: ProfileSourceKind::Local,
                url: None,
                headers: HashMap::new(),
                download_proxy: DownloadProxyConfig::default(),
                updated_at: Utc::now().to_rfc3339(),
                active: true,
                byte_size: 17,
                subscription_info: None,
                update_interval_hours: None,
                auto_update: true,
            }],
            yamls,
        };
        let sneaky_file = base.join("sneaky-backup.json");
        std::fs::write(&sneaky_file, serde_json::to_string(&bundle).unwrap()).unwrap();
        assert!(import_backup_from_paths(&paths, sneaky_file.to_str().unwrap())
            .await
            .is_err());

        assert!(!paths.settings_file().exists());
        let _ = std::fs::remove_dir_all(&base);
    }

    #[tokio::test]
    async fn backup_import_normalizes_active_profile_flags() {
        use crate::state::{DownloadProxyConfig, ProfileSourceKind};

        let (base, paths) = temp_backup_paths();
        std::fs::create_dir_all(&base).unwrap();

        let make_meta = |id: &str, active: bool| ProfileMeta {
            id: id.to_string(),
            name: id.to_string(),
            source: ProfileSourceKind::Local,
            url: None,
            headers: HashMap::new(),
            download_proxy: DownloadProxyConfig::default(),
            updated_at: Utc::now().to_rfc3339(),
            active,
            byte_size: 17,
            subscription_info: None,
            update_interval_hours: None,
            auto_update: true,
        };

        let mut yamls = HashMap::new();
        yamls.insert("p1".to_string(), "mixed-port: 7890\n".to_string());
        yamls.insert("p2".to_string(), "mixed-port: 7891\n".to_string());

        // Both inactive -> first becomes active
        let bundle = BackupBundle {
            version: 1,
            exported_at: Utc::now().to_rfc3339(),
            settings: AppSettings::default(),
            profiles: vec![make_meta("p1", false), make_meta("p2", false)],
            yamls,
        };
        let path = base.join("no-active.json");
        std::fs::write(&path, serde_json::to_string(&bundle).unwrap()).unwrap();

        let (_, count) = import_backup_from_paths(&paths, path.to_str().unwrap())
            .await
            .unwrap();
        assert_eq!(count, 2);
        let list = profile_store::list_profiles(&paths).await.unwrap();
        assert!(list[0].active);
        assert!(!list[1].active);

        let _ = std::fs::remove_dir_all(&base);
    }
}
