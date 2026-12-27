use std::io::Write;
use std::path::Path;
use uuid::Uuid;

use crate::error::{AppError, AppResult};
use crate::state::{AppPaths, AppSettings, AppState};

pub fn generate_controller_secret() -> String {
    format!("{}{}", Uuid::new_v4().simple(), Uuid::new_v4().simple())
}

fn write_private_atomic(path: &Path, bytes: &[u8], tighten_parent: bool) -> std::io::Result<()> {
    let parent = path.parent().unwrap_or_else(|| Path::new("."));
    if !parent.as_os_str().is_empty() {
        std::fs::create_dir_all(parent)?;
        #[cfg(unix)]
        if tighten_parent {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(parent, std::fs::Permissions::from_mode(0o700));
        }
    }
    let file_name = path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("calibox");
    let tmp = parent.join(format!(".{file_name}.{}.tmp", Uuid::new_v4().simple()));
    let write_res = (|| -> std::io::Result<()> {
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            let mut f = std::fs::OpenOptions::new()
                .write(true)
                .create_new(true)
                .mode(0o600)
                .open(&tmp)?;
            f.write_all(bytes)?;
            f.sync_all()?;
        }
        #[cfg(not(unix))]
        {
            let mut f = std::fs::OpenOptions::new()
                .write(true)
                .create_new(true)
                .open(&tmp)?;
            f.write_all(bytes)?;
            f.sync_all()?;
        }
        std::fs::rename(&tmp, path)?;
        Ok(())
    })();
    if write_res.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    write_res
}

pub fn write_private_file_sync(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    write_private_atomic(path, bytes, true)
}

pub fn write_private_export_file_sync(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    write_private_atomic(path, bytes, false)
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

pub async fn update_and_save_settings<F>(state: &AppState, mutate: F) -> AppResult<AppSettings>
where
    F: FnOnce(&mut AppSettings),
{
    let _save_guard = state.settings_save_lock.lock().await;
    let mut next = state.settings.lock().await.clone();
    mutate(&mut next);
    if next.controller_secret.trim().is_empty() {
        next.controller_secret = generate_controller_secret();
    }
    let paths = state.paths.clone();
    let to_write = next.clone();
    tokio::task::spawn_blocking(move || save_settings(&paths, &to_write))
        .await
        .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
    *state.settings.lock().await = next.clone();
    Ok(next)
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

    #[test]
    fn concurrent_private_file_writes_are_atomic_and_leave_no_temp_files() {
        use std::sync::{Arc, Barrier};

        let (base, paths) = temp_paths();
        std::fs::create_dir_all(&paths.config_dir).unwrap();
        let target = Arc::new(paths.settings_file());
        let barrier = Arc::new(Barrier::new(2));

        let mut handles = Vec::new();
        for ch in [b'A', b'B'] {
            let target = Arc::clone(&target);
            let barrier = Arc::clone(&barrier);
            handles.push(std::thread::spawn(move || {
                let payload = vec![ch; 65_536];
                for _ in 0..40 {
                    barrier.wait();
                    write_private_file_sync(&target, &payload).expect("concurrent atomic write");
                }
            }));
        }
        for h in handles {
            h.join().expect("writer thread panicked");
        }

        let final_bytes = std::fs::read(&*target).unwrap();
        assert_eq!(final_bytes.len(), 65_536);
        assert!(
            final_bytes.iter().all(|&b| b == b'A') || final_bytes.iter().all(|&b| b == b'B'),
            "partial or torn file contents observed"
        );
        let remaining: Vec<_> = std::fs::read_dir(&paths.config_dir)
            .unwrap()
            .filter_map(Result::ok)
            .collect();
        assert_eq!(remaining.len(), 1, "temporary staging files leaked");

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn export_private_file_sets_0600_without_altering_parent_dir_permissions() {
        let (base, _paths) = temp_paths();
        let shared_dir = base.join("shared");
        std::fs::create_dir_all(&shared_dir).unwrap();
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&shared_dir, std::fs::Permissions::from_mode(0o755)).unwrap();
        }
        let dest = shared_dir.join("backup.json");
        write_private_export_file_sync(&dest, b"{\"secret\":\"1\"}").unwrap();
        assert_eq!(std::fs::read(&dest).unwrap(), b"{\"secret\":\"1\"}");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let parent_mode = std::fs::metadata(&shared_dir).unwrap().permissions().mode() & 0o777;
            let file_mode = std::fs::metadata(&dest).unwrap().permissions().mode() & 0o777;
            assert_eq!(parent_mode, 0o755);
            assert_eq!(file_mode, 0o600);
        }
        let _ = std::fs::remove_dir_all(&base);
    }

    #[tokio::test]
    async fn update_and_save_settings_persists_serialized_updates() {
        let (base, paths) = temp_paths();
        let state = AppState::new(paths.clone(), AppSettings::default());
        let saved = update_and_save_settings(&state, |s| {
            s.language = "zh-CN".to_string();
            s.pure_black = true;
        })
        .await
        .unwrap();
        assert_eq!(saved.language, "zh-CN");
        assert!(saved.pure_black);
        assert_eq!(state.settings.lock().await.language, "zh-CN");
        let reloaded = load_settings(&paths);
        assert_eq!(reloaded.language, "zh-CN");
        assert!(reloaded.pure_black);
        let _ = std::fs::remove_dir_all(&base);
    }
}
