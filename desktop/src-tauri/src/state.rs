use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use tokio::process::Child;
use tokio::sync::{Mutex, Notify};

#[derive(Debug, Clone)]
pub struct AppPaths {
    pub config_dir: PathBuf,
    pub data_dir: PathBuf,
    pub profiles_dir: PathBuf,
    pub work_dir: PathBuf,
}

impl AppPaths {
    pub fn resolve() -> Self {
        let base_cfg = dirs::config_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join("dev.calibox.desktop");
        let base_data = dirs::data_local_dir()
            .or_else(dirs::data_dir)
            .unwrap_or_else(|| PathBuf::from("."))
            .join("dev.calibox.desktop");
        Self {
            config_dir: base_cfg,
            profiles_dir: base_data.join("profiles"),
            work_dir: base_data.join("work"),
            data_dir: base_data,
        }
    }

    pub fn ensure_dirs(&self) -> std::io::Result<()> {
        for dir in [
            &self.config_dir,
            &self.data_dir,
            &self.profiles_dir,
            &self.work_dir,
        ] {
            std::fs::create_dir_all(dir)?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = std::fs::set_permissions(dir, std::fs::Permissions::from_mode(0o700));
            }
        }
        Ok(())
    }

    pub fn sysproxy_backup_file(&self) -> PathBuf {
        self.work_dir.join(".desktop-sysproxy-backup.json")
    }

    pub fn settings_file(&self) -> PathBuf {
        self.config_dir.join("settings.json")
    }

    pub fn profiles_index_file(&self) -> PathBuf {
        self.profiles_dir.join("profiles.json")
    }

    pub fn profile_yaml_file(&self, id: &str) -> PathBuf {
        self.profiles_dir.join(format!("{}.yaml", id))
    }

    pub fn runtime_config_file(&self) -> PathBuf {
        self.work_dir.join("runtime.yaml")
    }

    pub fn core_log_file(&self) -> PathBuf {
        self.work_dir.join("calibox-core.log")
    }

    pub fn core_session_file(&self) -> PathBuf {
        self.work_dir.join("calibox-core.session.json")
    }

    pub fn core_pid_file(&self) -> PathBuf {
        self.work_dir.join("calibox-core.pid")
    }

    pub fn core_check_cache_file(&self) -> PathBuf {
        self.work_dir.join("calibox-core.check.json")
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum CoreRunState {
    Stopped,
    Starting,
    Running,
    Stopping,
    Error,
}

impl Default for CoreRunState {
    fn default() -> Self {
        Self::Stopped
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum ControllerSource {
    Profile,
    Manual,
}

impl Default for ControllerSource {
    fn default() -> Self {
        Self::Profile
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ControllerConfig {
    pub host: String,
    pub port: u16,
    pub secret: String,
    #[serde(default)]
    pub use_tls: bool,
    #[serde(default)]
    pub source: ControllerSource,
}

impl Default for ControllerConfig {
    fn default() -> Self {
        Self {
            host: "127.0.0.1".to_string(),
            port: 9090,
            secret: String::new(),
            use_tls: false,
            source: ControllerSource::Profile,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GeodataDownload {
    pub name: String,
    pub received: u64,
    /// 0 if it is not known.
    pub total: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreStatus {
    pub state: CoreRunState,
    pub pid: Option<u32>,
    pub binary_path: Option<String>,
    pub version: Option<String>,
    pub uptime_secs: u64,
    pub started_at: Option<String>,
    pub active_profile_id: Option<String>,
    pub active_profile_name: Option<String>,
    pub controller: ControllerConfig,
    pub proxy_port: u16,
    pub tun_enabled: bool,
    pub error: Option<String>,
}

impl Default for CoreStatus {
    fn default() -> Self {
        Self {
            state: CoreRunState::Stopped,
            pid: None,
            binary_path: None,
            version: None,
            uptime_secs: 0,
            started_at: None,
            active_profile_id: None,
            active_profile_name: None,
            controller: ControllerConfig::default(),
            proxy_port: 7890,
            tun_enabled: false,
            error: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlatformInfo {
    pub platform: String,
    pub arch: String,
    pub core_binary_name: String,
    pub core_binary_path: Option<String>,
    pub tun_supported: bool,
    pub privilege_ready: bool,
    #[serde(default)]
    pub service_installed: bool,
    pub capabilities: Vec<String>,
    pub hint: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemProxyStatus {
    pub enabled: bool,
    #[serde(default)]
    pub active: bool,
    pub host: String,
    pub port: u16,
    pub mode: String,
    pub pac_url: Option<String>,
    pub bypass: String,
    pub managed: bool,
}

impl Default for SystemProxyStatus {
    fn default() -> Self {
        Self {
            enabled: false,
            active: false,
            host: "127.0.0.1".to_string(),
            port: 7890,
            mode: "manual".to_string(),
            pac_url: None,
            bypass: "localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16".to_string(),
            managed: false,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TunStatus {
    pub enabled: bool,
    pub supported: bool,
    pub privilege_ready: bool,
    #[serde(default)]
    pub service_installed: bool,
    pub stack: String,
    pub device: String,
    pub capabilities: Vec<String>,
    pub hint: String,
}

impl Default for TunStatus {
    fn default() -> Self {
        Self {
            enabled: false,
            supported: cfg!(any(target_os = "linux", target_os = "windows")),
            privilege_ready: false,
            service_installed: false,
            stack: if cfg!(target_os = "windows") {
                "smoltcp".to_string()
            } else {
                "mixed".to_string()
            },
            device: "calibox0".to_string(),
            capabilities: Vec::new(),
            hint: String::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreUpdate {
    pub current: String,
    pub next: String,
    pub needs_password: bool,
    pub asked: bool,
}

/// A core that can be downloaded.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreRelease {
    pub current: String,
    pub version: String,
    pub size: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct CaliboxConfigOverrides {
    pub prepend_rules: Vec<String>,
    pub append_rules: Vec<String>,
    pub tun_stack: Option<String>,
    pub tun_device: Option<String>,
    pub tun_mtu: Option<u16>,
    pub tun_strict_route: Option<bool>,
    pub tun_auto_redirect: Option<bool>,
    pub bypass_private_route: bool,
    pub unified_delay: Option<bool>,
    pub find_process_mode: Option<String>,
    pub sniffer_enabled: Option<bool>,
    pub dns_mode: Option<String>,
    pub dns_ipv6: Option<bool>,
    pub persist_runtime_config: Option<bool>,
    pub on_unprivileged: Option<String>,
    pub custom_yaml: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct WindowGeometry {
    pub width: u32,
    pub height: u32,
    pub x: Option<i32>,
    pub y: Option<i32>,
    pub maximized: bool,
}

impl Default for WindowGeometry {
    fn default() -> Self {
        Self {
            width: 1180,
            height: 780,
            x: None,
            y: None,
            maximized: false,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct WebDavConfig {
    pub url: String,
    pub username: String,
    pub password: String,
    pub file_name: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct NetworkSwitchRule {
    pub id: String,
    pub name: String,
    pub enabled: bool,
    pub transport: String,
    pub cidr: String,
    pub gateway: String,
    pub ssid: String,
    pub fingerprint: String,
    pub target_kind: String,
    pub target_name: String,
    pub choice: String,
    pub fallback_choice: String,
}

#[derive(Debug, Clone, Copy, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum CloseAction {
    Hide,
    #[default]
    Light,
    Detach,
    Quit,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct AppSettings {
    pub language: String,
    pub theme_mode: String,
    pub accent_preset: String,
    pub pure_black: bool,
    pub custom_accent_hex: Option<String>,
    pub start_core_on_launch: bool,
    pub close_action: CloseAction,
    pub auto_update_profiles: bool,
    pub auto_convert_clash_profiles: bool,
    pub show_region_flags: bool,
    pub fold_relay_nodes: bool,
    pub core_binary_path: Option<String>,
    pub check_core_updates: bool,
    pub capture_connection_size: Option<u64>,
    pub node_min_width: u32,
    /// What delays are measured to.
    pub delay_test_url: String,
    pub controller_host: String,
    pub controller_port: u16,
    pub controller_secret: String,
    /// The API listens only on this device, with the secret above, whatever the profile says.
    pub protect_api: bool,
    pub manual_controller: Option<ControllerConfig>,
    pub system_proxy_enabled: bool,
    pub system_proxy_mode: String,
    pub system_proxy_bypass: String,
    pub pac_script: Option<String>,
    pub tun_enabled: Option<bool>,
    pub allow_lan: bool,
    pub traffic_history: Option<bool>,
    pub geoip_url: Option<String>,
    pub geosite_url: Option<String>,
    pub config_overrides: CaliboxConfigOverrides,
    pub window_geometry: Option<WindowGeometry>,
    pub webdav: WebDavConfig,
    pub auto_background_probe: bool,
    #[serde(default = "default_probe_interval_mins")]
    pub background_probe_interval_mins: u32,
    pub network_switch_rules: Vec<NetworkSwitchRule>,
}

fn default_probe_interval_mins() -> u32 {
    15
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            language: "system".to_string(),
            theme_mode: "system".to_string(),
            accent_preset: "calibox".to_string(),
            pure_black: false,
            custom_accent_hex: None,
            start_core_on_launch: false,
            close_action: CloseAction::default(),
            auto_update_profiles: true,
            auto_convert_clash_profiles: true,
            show_region_flags: true,
            fold_relay_nodes: true,
            core_binary_path: None,
            check_core_updates: true,
            capture_connection_size: None,
            node_min_width: 175,
            delay_test_url: "https://www.gstatic.com/generate_204".to_string(),
            controller_host: "127.0.0.1".to_string(),
            controller_port: 9090,
            controller_secret: crate::settings::generate_controller_secret(),
            protect_api: true,
            manual_controller: None,
            system_proxy_enabled: false,
            system_proxy_mode: "manual".to_string(),
            system_proxy_bypass: "localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16"
                .to_string(),
            pac_script: None,
            tun_enabled: None,
            allow_lan: false,
            traffic_history: None,
            geoip_url: None,
            geosite_url: None,
            config_overrides: CaliboxConfigOverrides::default(),
            window_geometry: None,
            webdav: WebDavConfig {
                file_name: "calibox-backup.json".to_string(),
                ..WebDavConfig::default()
            },
            auto_background_probe: false,
            background_probe_interval_mins: 15,
            network_switch_rules: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum ProfileSourceKind {
    Subscription,
    Local,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SubscriptionInfo {
    pub upload: u64,
    pub download: u64,
    pub total: u64,
    pub expire: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum DownloadProxyMode {
    Direct,
    Core,
    Custom,
}

impl Default for DownloadProxyMode {
    fn default() -> Self {
        Self::Direct
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct DownloadProxyConfig {
    pub mode: DownloadProxyMode,
    pub custom_url: Option<String>,
}

/// What `calibox-core add-nodes` prints.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AddedNodes {
    pub nodes: Vec<String>,
    /// The group that the nodes joined, if there is one.
    pub group: Option<String>,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileMeta {
    pub id: String,
    pub name: String,
    pub source: ProfileSourceKind,
    pub url: Option<String>,
    #[serde(default)]
    pub headers: HashMap<String, String>,
    #[serde(default)]
    pub download_proxy: DownloadProxyConfig,
    pub updated_at: String,
    pub active: bool,
    pub byte_size: u64,
    pub subscription_info: Option<SubscriptionInfo>,
    pub update_interval_hours: Option<u64>,
    #[serde(default = "default_true")]
    pub auto_update: bool,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CreateSubscriptionProfileInput {
    pub name: String,
    pub url: String,
    #[serde(default)]
    pub headers: HashMap<String, String>,
    #[serde(default)]
    pub download_proxy: DownloadProxyConfig,
    pub activate: Option<bool>,
    pub update_interval_hours: Option<u64>,
    pub auto_update: Option<bool>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportLocalProfileInput {
    pub name: String,
    pub content: String,
    pub activate: Option<bool>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateProfileInput {
    pub id: String,
    pub name: Option<String>,
    pub url: Option<String>,
    pub headers: Option<HashMap<String, String>>,
    pub download_proxy: Option<DownloadProxyConfig>,
    pub update_interval_hours: Option<Option<u64>>,
    pub auto_update: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompiledProfilePreview {
    pub yaml: String,
    pub proxy_port: u16,
    pub controller_url: String,
    pub tun_enabled: bool,
    pub rules_count: usize,
    pub outbounds_count: usize,
    pub groups_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LogTailResult {
    pub path: String,
    pub lines: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OutboundIpInfo {
    pub ip: String,
    pub country: Option<String>,
    pub org: Option<String>,
    pub latency_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectivityTargetResult {
    pub name: String,
    pub url: String,
    pub ok: bool,
    pub status: Option<u16>,
    pub latency_ms: Option<u64>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResourceFileInfo {
    pub name: String,
    pub path: String,
    pub exists: bool,
    pub byte_size: u64,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepLinkImportPayload {
    pub raw_url: String,
    pub url: String,
    pub name: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreStatusEvent {
    pub status: CoreStatus,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileProgressEvent {
    pub profile_id: Option<String>,
    pub stage: String,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
    pub message: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum TunPrivilegeRequest {
    Start,
    Enable,
}

pub struct CoreMaintenanceGuard<'a> {
    state: &'a AppState,
}

impl Drop for CoreMaintenanceGuard<'_> {
    fn drop(&mut self) {
        self.state
            .core_maintenance_depth
            .fetch_sub(1, Ordering::SeqCst);
        self.state.lifecycle_notify.notify_waiters();
    }
}

pub struct AppState {
    pub paths: AppPaths,
    pub settings: Mutex<AppSettings>,
    pub core_status: Mutex<CoreStatus>,
    pub core_child: Mutex<Option<Child>>,
    pub core_started_at: Mutex<Option<DateTime<Utc>>>,
    pub core_lock: Mutex<()>,
    pub profile_lock: Mutex<()>,
    pub sysproxy_lock: Mutex<()>,
    pub settings_save_lock: Mutex<()>,
    pub active_proxy_port: Mutex<u16>,
    pub system_proxy_managed: Mutex<bool>,
    pub sysproxy_guard_stdin: Mutex<Option<std::process::ChildStdin>>,
    pub windows_service_managed: Mutex<bool>,
    pub pac_server_url: Mutex<Option<String>>,
    pub pac_shutdown_tx: Mutex<Option<tokio::sync::oneshot::Sender<()>>>,
    pub pending_deep_links: Mutex<Vec<DeepLinkImportPayload>>,
    pub pending_tun_privilege: Mutex<Option<TunPrivilegeRequest>>,
    pub geodata_download: std::sync::Mutex<Option<GeodataDownload>>,
    pub close_action: std::sync::Mutex<CloseAction>,
    pub core_lifecycle_gen: AtomicU64,
    pub core_maintenance_depth: AtomicUsize,
    pub auto_restart_failures: AtomicU32,
    pub lifecycle_notify: Notify,
    pub initial_placement_pending: AtomicBool,
    pub detached: AtomicBool,
    pub quitting_flag: Arc<AtomicBool>,
}

impl AppState {
    pub fn new(paths: AppPaths, settings: AppSettings) -> Self {
        let close_action = settings.close_action;
        let controller = settings
            .manual_controller
            .clone()
            .unwrap_or_else(|| ControllerConfig {
                host: settings.controller_host.clone(),
                port: settings.controller_port,
                secret: settings.controller_secret.clone(),
                use_tls: false,
                source: ControllerSource::Profile,
            });
        let core_status = CoreStatus {
            controller,
            ..CoreStatus::default()
        };
        Self {
            paths,
            settings: Mutex::new(settings),
            core_status: Mutex::new(core_status),
            core_child: Mutex::new(None),
            core_started_at: Mutex::new(None),
            core_lock: Mutex::new(()),
            profile_lock: Mutex::new(()),
            sysproxy_lock: Mutex::new(()),
            settings_save_lock: Mutex::new(()),
            active_proxy_port: Mutex::new(7890),
            system_proxy_managed: Mutex::new(false),
            sysproxy_guard_stdin: Mutex::new(None),
            windows_service_managed: Mutex::new(false),
            pac_server_url: Mutex::new(None),
            pac_shutdown_tx: Mutex::new(None),
            pending_deep_links: Mutex::new(Vec::new()),
            pending_tun_privilege: Mutex::new(None),
            geodata_download: std::sync::Mutex::new(None),
            close_action: std::sync::Mutex::new(close_action),
            core_lifecycle_gen: AtomicU64::new(0),
            core_maintenance_depth: AtomicUsize::new(0),
            auto_restart_failures: AtomicU32::new(0),
            lifecycle_notify: Notify::new(),
            initial_placement_pending: AtomicBool::new(false),
            detached: AtomicBool::new(false),
            quitting_flag: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn bump_core_lifecycle(&self) -> u64 {
        let next = self.core_lifecycle_gen.fetch_add(1, Ordering::SeqCst) + 1;
        self.lifecycle_notify.notify_waiters();
        next
    }

    pub fn enter_core_maintenance(&self) -> CoreMaintenanceGuard<'_> {
        self.core_maintenance_depth.fetch_add(1, Ordering::SeqCst);
        self.lifecycle_notify.notify_waiters();
        CoreMaintenanceGuard { state: self }
    }

    pub fn is_in_core_maintenance(&self) -> bool {
        self.core_maintenance_depth.load(Ordering::SeqCst) > 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use uuid::Uuid;

    #[test]
    fn app_paths_ensure_dirs_and_file_helpers() {
        let root = std::env::temp_dir().join(format!("calibox-paths-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data").join("profiles"),
            work_dir: root.join("data").join("work"),
        };
        paths.ensure_dirs().unwrap();
        for dir in [
            &paths.config_dir,
            &paths.data_dir,
            &paths.profiles_dir,
            &paths.work_dir,
        ] {
            assert!(dir.is_dir());
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let mode = std::fs::metadata(dir).unwrap().permissions().mode() & 0o777;
                assert_eq!(mode, 0o700);
            }
        }
        assert_eq!(
            paths.settings_file(),
            paths.config_dir.join("settings.json")
        );
        assert_eq!(
            paths.profiles_index_file(),
            paths.profiles_dir.join("profiles.json")
        );
        assert_eq!(
            paths.profile_yaml_file("abc"),
            paths.profiles_dir.join("abc.yaml")
        );
        assert_eq!(
            paths.runtime_config_file(),
            paths.work_dir.join("runtime.yaml")
        );
        assert_eq!(
            paths.core_log_file(),
            paths.work_dir.join("calibox-core.log")
        );
        assert_eq!(
            paths.core_session_file(),
            paths.work_dir.join("calibox-core.session.json")
        );
        assert_eq!(
            paths.core_pid_file(),
            paths.work_dir.join("calibox-core.pid")
        );
        assert_eq!(
            paths.core_check_cache_file(),
            paths.work_dir.join("calibox-core.check.json")
        );
        assert_eq!(
            paths.sysproxy_backup_file(),
            paths.work_dir.join(".desktop-sysproxy-backup.json")
        );
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn app_state_prefers_manual_controller_and_preserves_close_action() {
        let root = std::env::temp_dir().join(format!("calibox-state-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };

        let mut settings = AppSettings::default();
        settings.controller_host = "127.0.0.1".to_string();
        settings.controller_port = 9191;
        settings.controller_secret = "auto-secret".to_string();
        settings.close_action = CloseAction::Detach;

        let auto_state = AppState::new(paths.clone(), settings.clone());
        let auto_status = auto_state.core_status.lock().await.clone();
        assert_eq!(auto_status.controller.port, 9191);
        assert_eq!(auto_status.controller.secret, "auto-secret");
        assert_eq!(auto_status.controller.source, ControllerSource::Profile);
        assert_eq!(
            *auto_state.close_action.lock().unwrap(),
            CloseAction::Detach
        );

        settings.manual_controller = Some(ControllerConfig {
            host: "10.0.0.2".to_string(),
            port: 9999,
            secret: "manual-secret".to_string(),
            use_tls: true,
            source: ControllerSource::Manual,
        });
        let manual_state = AppState::new(paths, settings);
        let manual_status = manual_state.core_status.lock().await.clone();
        assert_eq!(manual_status.controller.host, "10.0.0.2");
        assert_eq!(manual_status.controller.port, 9999);
        assert!(manual_status.controller.use_tls);
        assert_eq!(manual_status.controller.source, ControllerSource::Manual);
    }
}
