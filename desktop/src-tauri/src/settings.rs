use std::io::Write;
use std::path::Path;
use uuid::Uuid;

use crate::error::AppResult;
use crate::state::{AppPaths, AppSettings};

pub fn generate_controller_secret() -> String {
    format!("{}{}", Uuid::new_v4().simple(), Uuid::new_v4().simple())
}

pub fn write_private_file_sync(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(parent, std::fs::Permissions::from_mode(0o700));
        }
    }
    let tmp = path.with_extension("tmp");
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        let mut f = std::fs::OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(true)
            .mode(0o600)
            .open(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
    }
    #[cfg(not(unix))]
    {
        let mut f = std::fs::OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(true)
            .open(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
    }
    std::fs::rename(&tmp, path)?;
    Ok(())
}

pub fn load_settings(paths: &AppPaths) -> AppSettings {
    let path = paths.settings_file();
    let mut loaded = std::fs::read_to_string(&path)
        .ok()
        .and_then(|raw| serde_json::from_str::<AppSettings>(&raw).ok())
        .unwrap_or_default();

    if loaded.controller_secret.trim().is_empty() {
        loaded.controller_secret = generate_controller_secret();
        let _ = save_settings(paths, &loaded);
    } else if !path.is_file() {
        let _ = save_settings(paths, &loaded);
    }
    loaded
}

pub fn save_settings(paths: &AppPaths, settings: &AppSettings) -> AppResult<()> {
    let mut normalized = settings.clone();
    if normalized.controller_secret.trim().is_empty() {
        normalized.controller_secret = generate_controller_secret();
    }
    let json = serde_json::to_string_pretty(&normalized)?;
    write_private_file_sync(&paths.settings_file(), json.as_bytes())?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{CaliboxConfigOverrides, WindowGeometry};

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
    fn settings_round_trip_and_auto_generates_random_secret() {
        let (base, paths) = temp_paths();
        let mut settings = AppSettings::default();
        settings.language = "en-US".to_string();
        settings.pure_black = true;
        settings.tun_enabled = Some(true);
        settings.controller_secret.clear();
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
        assert_eq!(loaded.controller_secret.len(), 64);
        assert_eq!(loaded.window_geometry, settings.window_geometry);
        assert_eq!(loaded.config_overrides, settings.config_overrides);

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = std::fs::metadata(paths.settings_file())
                .unwrap()
                .permissions()
                .mode()
                & 0o777;
            assert_eq!(mode, 0o600);
        }

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn corrupt_settings_falls_back_to_default_with_secret() {
        let (base, paths) = temp_paths();
        std::fs::create_dir_all(&paths.config_dir).unwrap();
        std::fs::write(paths.settings_file(), "{bad json").unwrap();

        let loaded = load_settings(&paths);
        assert_eq!(loaded.language, AppSettings::default().language);
        assert_eq!(
            loaded.controller_port,
            AppSettings::default().controller_port
        );
        assert!(!loaded.controller_secret.is_empty());

        let _ = std::fs::remove_dir_all(&base);
    }
}
