use crate::error::AppResult;
use crate::state::{AppPaths, AppSettings};

pub fn load_settings(paths: &AppPaths) -> AppSettings {
    let path = paths.settings_file();
    if let Ok(raw) = std::fs::read_to_string(&path) {
        if let Ok(parsed) = serde_json::from_str::<AppSettings>(&raw) {
            return parsed;
        }
    }
    AppSettings::default()
}

pub fn save_settings(paths: &AppPaths, settings: &AppSettings) -> AppResult<()> {
    std::fs::create_dir_all(&paths.config_dir)?;
    let path = paths.settings_file();
    let tmp = path.with_extension("json.tmp");
    let json = serde_json::to_string_pretty(settings)?;
    std::fs::write(&tmp, json)?;
    std::fs::rename(&tmp, &path)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{ConfigOverrides, WindowGeometry};
    use uuid::Uuid;

    fn temp_paths() -> (std::path::PathBuf, AppPaths) {
        let base = std::env::temp_dir().join(format!("calibox-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: base.join("config"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work-dir"),
            data_dir: base.join("data"),
        };
        (base, paths)
    }

    #[test]
    fn save_and_load_settings_round_trip() {
        let (base, paths) = temp_paths();

        let mut settings = AppSettings::default();
        settings.system_proxy_mode = "pac".to_string();
        settings.pac_script = Some("function FindProxyForURL(u,h){return \"DIRECT\";}".to_string());
        settings.window_geometry = Some(WindowGeometry {
            width: 1280,
            height: 820,
            x: Some(120),
            y: Some(80),
            maximized: true,
        });
        settings.config_overrides = ConfigOverrides {
            prepend_rules: vec!["DOMAIN,local.test,DIRECT".to_string()],
            append_rules: vec!["IP-CIDR,10.0.0.0/8,DIRECT".to_string()],
            tun_stack: Some("gvisor".to_string()),
            custom_yaml: Some("log-level: debug\n".to_string()),
            bypass_private_route: true,
            unified_delay: Some(true),
            tcp_concurrent: Some(true),
            find_process_mode: Some("strict".to_string()),
            global_client_fingerprint: Some("chrome".to_string()),
            sniffer_enabled: Some(true),
            dns_enhanced_mode: Some("redir-host".to_string()),
            dns_nameservers: vec!["223.5.5.5".to_string()],
            dns_fallback: vec!["https://1.1.1.1/dns-query".to_string()],
            fake_ip_filter: vec!["*.lan".to_string()],
            sniffer_skip_domain: vec!["Mijia Cloud".to_string()],
        };
        settings.tun_enabled = Some(true);
        settings.language = "zh-CN".to_string();
        settings.pure_black = true;
        settings.custom_accent_hex = Some("#ff5500".to_string());

        save_settings(&paths, &settings).expect("save_settings should succeed");
        let loaded = load_settings(&paths);

        assert_eq!(loaded.system_proxy_mode, "pac");
        assert_eq!(
            loaded.pac_script.as_deref(),
            Some("function FindProxyForURL(u,h){return \"DIRECT\";}")
        );
        assert_eq!(loaded.window_geometry, settings.window_geometry);
        assert_eq!(loaded.config_overrides, settings.config_overrides);
        assert_eq!(loaded.tun_enabled, Some(true));
        assert_eq!(loaded.language, "zh-CN");
        assert!(loaded.pure_black);
        assert_eq!(loaded.custom_accent_hex.as_deref(), Some("#ff5500"));

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn corrupt_settings_json_falls_back_to_default() {
        let (base, paths) = temp_paths();
        std::fs::create_dir_all(&paths.config_dir).unwrap();
        std::fs::write(paths.settings_file(), "{not valid json!!!").unwrap();

        let loaded = load_settings(&paths);
        let defaults = AppSettings::default();
        assert_eq!(loaded.system_proxy_mode, defaults.system_proxy_mode);
        assert_eq!(loaded.pac_script, defaults.pac_script);
        assert_eq!(loaded.window_geometry, defaults.window_geometry);
        assert_eq!(loaded.config_overrides, defaults.config_overrides);
        assert_eq!(loaded.tun_enabled, defaults.tun_enabled);
        assert_eq!(loaded.language, defaults.language);

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn missing_settings_json_returns_default() {
        let (base, paths) = temp_paths();
        assert!(!paths.settings_file().exists());

        let loaded = load_settings(&paths);
        let defaults = AppSettings::default();
        assert_eq!(loaded.system_proxy_mode, defaults.system_proxy_mode);
        assert_eq!(loaded.pac_script, defaults.pac_script);
        assert_eq!(loaded.window_geometry, defaults.window_geometry);
        assert_eq!(loaded.config_overrides, defaults.config_overrides);
        assert_eq!(loaded.tun_enabled, defaults.tun_enabled);
        assert_eq!(loaded.fill_compatible_defaults, defaults.fill_compatible_defaults);

        let _ = std::fs::remove_dir_all(&base);
    }
}
