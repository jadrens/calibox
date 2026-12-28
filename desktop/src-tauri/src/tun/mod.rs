use tauri::{AppHandle, Emitter};

use crate::core::compiler::default_tun_stack_for_os;
use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::i18n::Language;
use crate::platform;
use crate::settings;
use crate::state::{AppState, TunPrivilegeRequest, TunStatus};

async fn build_tun_status(
    state: &AppState,
    settings_snap: &crate::state::AppSettings,
    caps: platform::PlatformCapabilities,
) -> TunStatus {
    let core_tun_enabled = state.core_status.lock().await.tun_enabled;
    let enabled = settings_snap.tun_enabled.unwrap_or(core_tun_enabled);
    let default_stack = default_tun_stack_for_os(cfg!(target_os = "windows"));
    let stack = if cfg!(target_os = "windows") {
        "smoltcp".to_string()
    } else {
        settings_snap
            .config_overrides
            .tun_stack
            .clone()
            .unwrap_or_else(|| default_stack.to_string())
    };
    let device = settings_snap
        .config_overrides
        .tun_device
        .clone()
        .unwrap_or_else(|| "calibox0".to_string());

    TunStatus {
        enabled,
        supported: caps.tun_supported,
        privilege_ready: caps.privilege_ready,
        service_installed: caps.service_installed,
        stack,
        device,
        capabilities: caps.capabilities_summary,
        hint: caps.hint,
    }
}

pub async fn get_tun_status(state: &AppState) -> TunStatus {
    let settings_snap = state.settings.lock().await.clone();
    let custom = settings_snap.core_binary_path.clone();
    let caps = tokio::task::spawn_blocking(move || {
        match manager::resolve_binary_for_state(custom.as_deref()) {
            Ok(bin) => platform::check_core_privileges(&bin),
            Err(err) => platform::PlatformCapabilities {
                platform: platform::PLATFORM_NAME,
                tun_supported: cfg!(any(target_os = "linux", target_os = "windows")),
                privilege_ready: false,
                service_installed: false,
                capabilities_summary: Vec::new(),
                hint: err,
            },
        }
    })
    .await
    .unwrap_or_else(|e| platform::PlatformCapabilities {
        platform: platform::PLATFORM_NAME,
        tun_supported: cfg!(any(target_os = "linux", target_os = "windows")),
        privilege_ready: false,
        service_installed: false,
        capabilities_summary: Vec::new(),
        hint: format!("Privilege check failed: {e}"),
    });
    build_tun_status(state, &settings_snap, caps).await
}

/// The request is kept until the window takes it, because the window may still be loading.
pub async fn request_privilege(app: &AppHandle, state: &AppState, request: TunPrivilegeRequest) {
    *state.pending_tun_privilege.lock().await = Some(request);
    crate::show_or_recreate_main_window(app);
    let _ = app.emit("tun-privilege-required", ());
}

pub async fn prepare_tun_privilege(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    let _maintenance = state.enter_core_maintenance();
    let settings_snap = state.settings.lock().await.clone();
    let language = Language::from_setting(&settings_snap.language);
    let listen_addr = format!(
        "{}:{}",
        settings_snap.controller_host.trim(),
        settings_snap.controller_port
    );
    let api_secret = settings_snap.controller_secret.clone();
    let binary = manager::bundled_binary_for_state(settings_snap.core_binary_path.as_deref())
        .map_err(AppError::Core)?;

    #[cfg(target_os = "windows")]
    manager::fetch_rule_databases(app, state).await;
    let work_dir = state.paths.work_dir.clone();

    let caps = tokio::task::spawn_blocking(move || {
        platform::elevate_core_privileges(&binary, &listen_addr, &api_secret, &work_dir)
    })
    .await
    .map_err(|e| AppError::Platform(format!("Privilege task failed: {e}")))?
    .map_err(|e| AppError::Platform(e.localized_message(language)))?;

    let status = build_tun_status(state, &settings_snap, caps).await;
    let _ = app.emit("tun-status-changed", &status);
    Ok(status)
}

pub async fn remove_tun_service(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    let _maintenance = state.enter_core_maintenance();
    let should_stop = *state.windows_service_managed.lock().await
        || (cfg!(target_os = "windows") && {
            let st = state.core_status.lock().await;
            st.state == crate::state::CoreRunState::Running && st.pid.is_none()
        });
    if should_stop {
        manager::stop_core(app, state).await?;
    }

    let settings_snap = state.settings.lock().await.clone();
    let language = Language::from_setting(&settings_snap.language);
    let custom = settings_snap.core_binary_path.clone();

    let caps = tokio::task::spawn_blocking(move || {
        let binary = manager::resolve_binary_for_state(custom.as_deref()).ok();
        platform::remove_core_privileges(binary.as_deref())
    })
    .await
    .map_err(|e| AppError::Platform(format!("Service removal task failed: {e}")))?
    .map_err(|e| AppError::Platform(e.localized_message(language)))?;

    let status = build_tun_status(state, &settings_snap, caps).await;
    let _ = app.emit("tun-status-changed", &status);
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(status)
}

pub async fn set_tun_enabled(
    app: &AppHandle,
    state: &AppState,
    enabled: bool,
) -> AppResult<TunStatus> {
    if enabled && !platform::is_tun_supported() {
        return Err(AppError::Platform(
            "Virtual adapter (TUN) is not available on this host.".to_string(),
        ));
    }

    if enabled {
        let status = get_tun_status(state).await;
        if status.supported && !status.privilege_ready {
            request_privilege(app, state, TunPrivilegeRequest::Enable).await;
            return Ok(status);
        }
    }

    settings::update_and_save_settings(state, |s| {
        s.tun_enabled = Some(enabled);
    })
    .await?;

    manager::reload_core_config(app, state).await?;

    let status = get_tun_status(state).await;
    let _ = app.emit("tun-status-changed", &status);
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(status)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{AppPaths, AppSettings};
    use uuid::Uuid;

    #[tokio::test]
    async fn build_tun_status_merges_settings_overrides_and_capabilities() {
        let base = std::env::temp_dir().join(format!("calibox-tun-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: base.join("cfg"),
            data_dir: base.join("data"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work"),
        };
        let mut settings = AppSettings::default();
        let state = AppState::new(paths, settings.clone());
        state.core_status.lock().await.tun_enabled = true;

        let caps = platform::PlatformCapabilities {
            platform: "linux",
            tun_supported: true,
            privilege_ready: true,
            service_installed: false,
            capabilities_summary: vec!["cap_net_admin".to_string()],
            hint: "ready".to_string(),
        };

        // None in settings falls back to core_status.tun_enabled
        let fallback_status = build_tun_status(&state, &settings, caps.clone()).await;
        assert!(fallback_status.enabled);
        assert!(fallback_status.privilege_ready);
        assert_eq!(fallback_status.device, "calibox0");
        assert_eq!(fallback_status.capabilities, vec!["cap_net_admin"]);

        // Explicit settings override wins over core_status
        settings.tun_enabled = Some(false);
        settings.config_overrides.tun_stack = Some("system".to_string());
        settings.config_overrides.tun_device = Some("tun9".to_string());
        let overridden = build_tun_status(&state, &settings, caps).await;
        assert!(!overridden.enabled);
        assert_eq!(overridden.device, "tun9");
        if cfg!(target_os = "windows") {
            assert_eq!(overridden.stack, "smoltcp");
        } else {
            assert_eq!(overridden.stack, "system");
        }
    }
}
