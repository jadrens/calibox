use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64};
use std::sync::Arc;
use serde::{Deserialize, Serialize};
use tokio::process::Child;
use tokio::sync::Mutex;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum CoreRunState {
    Stopped,
    Starting,
    Running,
    Stopping,
    Error,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum ControllerSource {
    Managed,
    Profile,
    Manual,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ControllerConfig {
    pub host: String,
    pub port: u16,
    pub secret: String,
    pub source: ControllerSource,
}

impl Default for ControllerConfig {
    fn default() -> Self {
        Self {
            host: "127.0.0.1".to_string(),
            port: 9090,
            secret: String::new(),
            source: ControllerSource::Managed,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreStatus {
    pub state: CoreRunState,
    pub pid: Option<u32>,
    pub version: Option<String>,
    pub binary_path: Option<String>,
    pub started_at: Option<String>,
    pub controller: ControllerConfig,
    pub tun_enabled: bool,
    pub system_proxy_enabled: bool,
    pub error: Option<String>,
}

impl Default for CoreStatus {
    fn default() -> Self {
        Self {
            state: CoreRunState::Stopped,
            pid: None,
            version: None,
            binary_path: None,
            started_at: None,
            controller: ControllerConfig::default(),
            tun_enabled: false,
            system_proxy_enabled: false,
            error: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemProxyStatus {
    pub enabled: bool,
    pub host: String,
    pub port: u16,
    pub bypass: String,
    #[serde(default = "default_manual_mode")]
    pub mode: String,
    #[serde(default)]
    pub pac_url: Option<String>,
}

impl Default for SystemProxyStatus {
    fn default() -> Self {
        Self {
            enabled: false,
            host: "127.0.0.1".to_string(),
            port: 7890,
            bypass: String::new(),
            mode: default_manual_mode(),
            pac_url: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TunStatus {
    pub enabled: bool,
    pub elevated: bool,
    pub available: bool,
    pub method: String,
    pub detail: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum ProfileSourceKind {
    Local,
    Subscription,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum DownloadProxyMode {
    Direct,
    Mihomo,
    Custom,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadProxyConfig {
    pub mode: DownloadProxyMode,
    pub custom_url: Option<String>,
}

impl Default for DownloadProxyConfig {
    fn default() -> Self {
        Self {
            mode: DownloadProxyMode::Direct,
            custom_url: None,
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileSubscriptionInfo {
    #[serde(default)]
    pub upload: Option<u64>,
    #[serde(default)]
    pub download: Option<u64>,
    #[serde(default)]
    pub total: Option<u64>,
    #[serde(default)]
    pub expire: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileMeta {
    pub id: String,
    pub name: String,
    pub source: ProfileSourceKind,
    pub url: Option<String>,
    pub headers: HashMap<String, String>,
    pub download_proxy: DownloadProxyConfig,
    pub updated_at: String,
    pub active: bool,
    pub byte_size: u64,
    #[serde(default)]
    pub subscription_info: Option<ProfileSubscriptionInfo>,
    #[serde(default)]
    pub update_interval_hours: Option<u64>,
    #[serde(default = "default_true")]
    pub auto_update: bool,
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
    #[serde(default)]
    pub activate: Option<bool>,
    #[serde(default)]
    pub auto_update: Option<bool>,
    #[serde(default)]
    pub update_interval_hours: Option<u64>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportLocalProfileInput {
    pub name: String,
    pub file_path: Option<String>,
    pub content: Option<String>,
    #[serde(default)]
    pub activate: Option<bool>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateProfileInput {
    pub id: String,
    pub name: Option<String>,
    pub url: Option<Option<String>>,
    pub headers: Option<HashMap<String, String>>,
    pub download_proxy: Option<DownloadProxyConfig>,
    #[serde(default)]
    pub update_interval_hours: Option<Option<u64>>,
    #[serde(default)]
    pub auto_update: Option<bool>,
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

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LogTailResult {
    pub lines: Vec<String>,
    pub path: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreStatusEvent {
    pub status: CoreStatus,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CoreLogLineEvent {
    pub line: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GeoSourceConfig {
    pub preset: String,
    pub geoip_url: Option<String>,
    pub geosite_url: Option<String>,
    pub mmdb_url: Option<String>,
    pub asn_url: Option<String>,
}

impl Default for GeoSourceConfig {
    fn default() -> Self {
        Self {
            preset: "profile".to_string(),
            geoip_url: None,
            geosite_url: None,
            mmdb_url: None,
            asn_url: None,
        }
    }
}

fn default_true() -> bool {
    true
}

fn default_proxy_view_mode() -> String {
    "tab".to_string()
}

fn default_proxy_card_density() -> String {
    "standard".to_string()
}

fn default_manual_mode() -> String {
    "manual".to_string()
}

fn default_webdav_file_name() -> String {
    "calibox-backup.json".to_string()
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebDavConfig {
    #[serde(default)]
    pub url: String,
    #[serde(default)]
    pub username: String,
    #[serde(default)]
    pub password: String,
    #[serde(default = "default_webdav_file_name")]
    pub file_name: String,
}

impl Default for WebDavConfig {
    fn default() -> Self {
        Self {
            url: String::new(),
            username: String::new(),
            password: String::new(),
            file_name: default_webdav_file_name(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WindowGeometry {
    pub width: u32,
    pub height: u32,
    #[serde(default)]
    pub x: Option<i32>,
    #[serde(default)]
    pub y: Option<i32>,
    #[serde(default)]
    pub maximized: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConfigOverrides {
    #[serde(default)]
    pub prepend_rules: Vec<String>,
    #[serde(default)]
    pub append_rules: Vec<String>,
    #[serde(default)]
    pub tun_stack: Option<String>,
    #[serde(default)]
    pub custom_yaml: Option<String>,
    #[serde(default)]
    pub bypass_private_route: bool,
    #[serde(default)]
    pub unified_delay: Option<bool>,
    #[serde(default)]
    pub tcp_concurrent: Option<bool>,
    #[serde(default)]
    pub find_process_mode: Option<String>,
    #[serde(default)]
    pub global_client_fingerprint: Option<String>,
    #[serde(default)]
    pub sniffer_enabled: Option<bool>,
    #[serde(default)]
    pub dns_enhanced_mode: Option<String>,
    #[serde(default)]
    pub dns_nameservers: Vec<String>,
    #[serde(default)]
    pub dns_fallback: Vec<String>,
    #[serde(default)]
    pub fake_ip_filter: Vec<String>,
    #[serde(default)]
    pub sniffer_skip_domain: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompiledProfilePreview {
    pub yaml: String,
    pub proxy_port: u16,
    pub controller_url: String,
    pub tun_enabled: bool,
    pub rules_count: usize,
    pub proxies_count: usize,
    pub groups_count: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectivityTargetResult {
    pub name: String,
    pub url: String,
    pub ok: bool,
    pub status: Option<u16>,
    pub latency_ms: Option<u64>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResourceFileInfo {
    pub name: String,
    pub path: String,
    pub exists: bool,
    pub byte_size: u64,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepLinkImportPayload {
    pub url: String,
    pub name: Option<String>,
    pub raw_link: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OutboundIpInfo {
    pub ip: String,
    #[serde(default)]
    pub country: Option<String>,
    #[serde(default)]
    pub org: Option<String>,
    pub latency_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    pub fill_compatible_defaults: bool,
    pub core_binary_override: Option<String>,
    pub auto_start_core: bool,
    pub auto_start_app: bool,
    #[serde(default = "default_true")]
    pub minimize_to_tray: bool,
    #[serde(default)]
    pub lightweight_mode: bool,
    #[serde(default)]
    pub lightweight_mode_delay_secs: u64,
    #[serde(default)]
    pub silent_start: bool,
    #[serde(default = "default_true")]
    pub auto_update_profiles: bool,
    #[serde(default)]
    pub config_overrides: ConfigOverrides,
    pub system_proxy_bypass: String,
    #[serde(default = "default_manual_mode")]
    pub system_proxy_mode: String,
    #[serde(default)]
    pub pac_script: Option<String>,
    #[serde(default)]
    pub window_geometry: Option<WindowGeometry>,
    pub geo_source: GeoSourceConfig,
    pub manual_controller: Option<ControllerConfig>,
    pub proxy_layout: String,
    #[serde(default = "default_proxy_view_mode")]
    pub proxy_view_mode: String,
    #[serde(default = "default_proxy_card_density")]
    pub proxy_card_density: String,
    pub fold_groups: bool,
    pub fold_relays: bool,
    pub allow_direct_landing: bool,
    pub test_url: String,
    pub test_timeout_ms: u32,
    pub auto_close_connections: bool,
    pub theme_mode: String,
    #[serde(default)]
    pub pure_black: bool,
    pub accent_preset: String,
    #[serde(default)]
    pub custom_accent_hex: Option<String>,
    pub language: String,
    #[serde(default)]
    pub tun_enabled: Option<bool>,
    #[serde(default)]
    pub webdav: WebDavConfig,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            fill_compatible_defaults: true,
            core_binary_override: None,
            auto_start_core: false,
            auto_start_app: false,
            minimize_to_tray: true,
            lightweight_mode: false,
            lightweight_mode_delay_secs: 0,
            silent_start: false,
            auto_update_profiles: true,
            config_overrides: ConfigOverrides::default(),
            system_proxy_bypass:
                "localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16".to_string(),
            system_proxy_mode: default_manual_mode(),
            pac_script: None,
            window_geometry: None,
            geo_source: GeoSourceConfig::default(),
            manual_controller: None,
            proxy_layout: "auto".to_string(),
            proxy_view_mode: default_proxy_view_mode(),
            proxy_card_density: default_proxy_card_density(),
            fold_groups: true,
            fold_relays: true,
            allow_direct_landing: false,
            test_url: "https://www.gstatic.com/generate_204".to_string(),
            test_timeout_ms: 5000,
            auto_close_connections: true,
            theme_mode: "system".to_string(),
            pure_black: false,
            accent_preset: "calibox".to_string(),
            custom_accent_hex: None,
            language: "system".to_string(),
            tun_enabled: None,
            webdav: WebDavConfig::default(),
        }
    }
}

#[derive(Debug, Clone)]
pub struct AppPaths {
    pub config_dir: PathBuf,
    pub data_dir: PathBuf,
    pub profiles_dir: PathBuf,
    pub work_dir: PathBuf,
}

impl AppPaths {
    pub fn resolve() -> Self {
        let config_dir = dirs::config_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join("calibox");
        let data_dir = dirs::data_local_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join("calibox");
        Self {
            config_dir,
            profiles_dir: data_dir.join("profiles"),
            work_dir: data_dir.join("work-dir"),
            data_dir,
        }
    }

    pub fn settings_file(&self) -> PathBuf {
        self.config_dir.join("settings.json")
    }

    pub fn runtime_config_file(&self) -> PathBuf {
        self.work_dir.join("config.yaml")
    }

    pub fn core_log_file(&self) -> PathBuf {
        self.work_dir.join("mihomo.log")
    }

    pub fn core_pid_file(&self) -> PathBuf {
        self.work_dir.join("mihomo.pid")
    }

    pub fn profiles_index_file(&self) -> PathBuf {
        self.profiles_dir.join("profiles.json")
    }
}

pub struct AppState {
    pub paths: AppPaths,
    pub core_status: Arc<Mutex<CoreStatus>>,
    pub settings: Arc<Mutex<AppSettings>>,
    pub child: Arc<Mutex<Option<Child>>>,
    pub active_proxy_port: Arc<Mutex<u16>>,
    pub system_proxy_managed: Arc<Mutex<bool>>,
    pub profile_lock: Arc<Mutex<()>>,
    pub lifecycle_lock: Arc<Mutex<()>>,
    pub is_quitting: AtomicBool,
    pub minimize_to_tray_flag: Arc<AtomicBool>,
    pub lightweight_gen: AtomicU64,
    pub window_geom_gen: Arc<AtomicU64>,
    pub core_generation: Arc<AtomicU64>,
    pub http_client: reqwest::Client,
    pub current_outbound_mode: Arc<Mutex<Option<String>>>,
    pub pending_deep_links: Arc<Mutex<Vec<DeepLinkImportPayload>>>,
    pub system_proxy_pac_url: Arc<Mutex<Option<String>>>,
}

impl AppState {
    pub fn new(paths: AppPaths, settings: AppSettings) -> Self {
        let mut core_status = CoreStatus::default();
        core_status.tun_enabled = settings.tun_enabled.unwrap_or(false);
        let minimize_to_tray = settings.minimize_to_tray;

        let http_client = reqwest::Client::builder()
            .no_proxy()
            .timeout(std::time::Duration::from_secs(10))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new());

        Self {
            paths,
            core_status: Arc::new(Mutex::new(core_status)),
            settings: Arc::new(Mutex::new(settings)),
            child: Arc::new(Mutex::new(None)),
            active_proxy_port: Arc::new(Mutex::new(7890)),
            system_proxy_managed: Arc::new(Mutex::new(false)),
            profile_lock: Arc::new(Mutex::new(())),
            lifecycle_lock: Arc::new(Mutex::new(())),
            is_quitting: AtomicBool::new(false),
            minimize_to_tray_flag: Arc::new(AtomicBool::new(minimize_to_tray)),
            lightweight_gen: AtomicU64::new(0),
            window_geom_gen: Arc::new(AtomicU64::new(0)),
            core_generation: Arc::new(AtomicU64::new(0)),
            http_client,
            current_outbound_mode: Arc::new(Mutex::new(None)),
            pending_deep_links: Arc::new(Mutex::new(Vec::new())),
            system_proxy_pac_url: Arc::new(Mutex::new(None)),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn deserializes_legacy_app_settings_with_defaults() {
        let legacy_json = r#"{
            "fillCompatibleDefaults": true,
            "coreBinaryOverride": null,
            "autoStartCore": false,
            "autoStartApp": false,
            "systemProxyBypass": "localhost,127.0.0.1",
            "geoSource": {
                "preset": "profile",
                "geoipUrl": null,
                "geositeUrl": null,
                "mmdbUrl": null,
                "asnUrl": null
            },
            "manualController": null,
            "proxyLayout": "auto",
            "foldGroups": true,
            "foldRelays": true,
            "allowDirectLanding": false,
            "testUrl": "https://www.gstatic.com/generate_204",
            "testTimeoutMs": 5000,
            "autoCloseConnections": true,
            "themeMode": "system",
            "accentPreset": "calibox",
            "language": "system"
        }"#;

        let parsed: AppSettings =
            serde_json::from_str(legacy_json).expect("legacy AppSettings should deserialize");
        assert_eq!(parsed.tun_enabled, None);
        assert!(parsed.minimize_to_tray);
        assert!(!parsed.lightweight_mode);
        assert_eq!(parsed.lightweight_mode_delay_secs, 0);
        assert!(!parsed.silent_start);
        assert!(parsed.auto_update_profiles);
        assert_eq!(parsed.config_overrides, ConfigOverrides::default());
        assert_eq!(parsed.system_proxy_mode, "manual");
        assert_eq!(parsed.pac_script, None);
        assert_eq!(parsed.window_geometry, None);
        assert!(!parsed.pure_black);
        assert_eq!(parsed.custom_accent_hex, None);
        assert_eq!(parsed.proxy_view_mode, "tab");
        assert_eq!(parsed.proxy_card_density, "standard");
        assert_eq!(parsed.webdav, WebDavConfig::default());
    }
}
