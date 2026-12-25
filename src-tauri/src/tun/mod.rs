use tauri::{AppHandle, Emitter};

use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::platform;
use crate::settings;
use crate::state::{AppState, TunStatus};

pub async fn get_tun_status(state: &AppState) -> TunStatus {
    let settings_snap = state.settings.lock().await.clone();
    let core_tun_enabled = state.core_status.lock().await.tun_enabled;
    let enabled = settings_snap.tun_enabled.unwrap_or(core_tun_enabled);
    let stack = settings_snap
        .config_overrides
        .tun_stack
        .unwrap_or_else(|| "mixed".to_string());
    let device = settings_snap
        .config_overrides
        .tun_device
        .unwrap_or_else(|| "calibox0".to_string());

    let caps = match manager::resolve_binary_for_state(settings_snap.core_binary_path.as_deref()) {
        Ok(bin) => platform::check_core_privileges(&bin),
        Err(err) => platform::PlatformCapabilities {
            platform: platform::PLATFORM_NAME,
            tun_supported: cfg!(target_os = "linux"),
            privilege_ready: false,
            capabilities_summary: Vec::new(),
            hint: err,
        },
    };

    TunStatus {
        enabled,
        supported: caps.tun_supported,
        privilege_ready: caps.privilege_ready,
        stack,
        device,
        capabilities: caps.capabilities_summary,
        hint: caps.hint,
    }
}

pub async fn prepare_tun_privilege(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    let custom_path = state.settings.lock().await.core_binary_path.clone();
    let binary = manager::resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;

    let _ = tokio::task::spawn_blocking(move || platform::elevate_core_privileges(&binary))
        .await
        .map_err(|e| AppError::Platform(format!("Privilege task failed: {e}")))?
        .map_err(AppError::Platform)?;

    let status = get_tun_status(state).await;
    let _ = app.emit("tun-status-changed", &status);
    Ok(status)
}

pub async fn set_tun_enabled(
    app: &AppHandle,
    state: &AppState,
    enabled: bool,
) -> AppResult<TunStatus> {
    if enabled {
        let cur = get_tun_status(state).await;
        if !cur.supported {
            return Err(AppError::Platform(cur.hint));
        }
    }

    {
        let mut settings_guard = state.settings.lock().await;
        settings_guard.tun_enabled = Some(enabled);
        settings::save_settings(&state.paths, &settings_guard)?;
    }

    manager::reload_core_config(app, state).await?;

    let status = get_tun_status(state).await;
    let _ = app.emit("tun-status-changed", &status);
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(status)
}
