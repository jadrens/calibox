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
    use crate::state::{CaliboxConfigOverrides, WindowGeometry};
    use uuid::Uuid;

    fn temp_paths() -> (std::path::PathBuf, AppPaths) {
        let base = std::env::temp_dir().join(format!("calibox-desktop-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: base.join("config"),
            data_dir: base.join("data"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work"),
        };
        (base, paths)
    }

    #[test]
    fn settings_round_trip() {
        let (base, paths) = temp_paths();
        let mut settings = AppSettings::default();
        settings.language = "en-US".to_string();
        settings.pure_black = true;
        settings.tun_enabled = Some(true);
        settings.window_geometry = Some(WindowGeometry {
            width: 1280,
            height: 820,
            x: Some(40),
            y: Some(60),
            maximized: false,
        });
        settings.config_overrides = CaliboxConfigOverrides {
            prepend_rules: vec!["DOMAIN,local.test,DIRECT".to_string()],
            tun_stack: Some("mixed".to_string()),
            tun_mtu: Some(1420),
            unified_delay: Some(true),
            bypass_private_route: true,
            ..CaliboxConfigOverrides::default()
        };

        save_settings(&paths, &settings).expect("save should succeed");
        let loaded = load_settings(&paths);

        assert_eq!(loaded.language, "en-US");
        assert!(loaded.pure_black);
        assert_eq!(loaded.tun_enabled, Some(true));
        assert_eq!(loaded.window_geometry, settings.window_geometry);
        assert_eq!(loaded.config_overrides, settings.config_overrides);

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn corrupt_settings_falls_back_to_default() {
        let (base, paths) = temp_paths();
        std::fs::create_dir_all(&paths.config_dir).unwrap();
        std::fs::write(paths.settings_file(), "{bad json").unwrap();

        let loaded = load_settings(&paths);
        assert_eq!(loaded.language, AppSettings::default().language);
        assert_eq!(loaded.controller_port, AppSettings::default().controller_port);

        let _ = std::fs::remove_dir_all(&base);
    }
}
