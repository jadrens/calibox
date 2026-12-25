use tauri::{AppHandle, Emitter};

use crate::core::compiler::default_tun_stack_for_os;
use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::platform;
use crate::settings;
use crate::state::{AppState, TunStatus};

pub async fn get_tun_status(state: &AppState) -> TunStatus {
    let settings_snap = state.settings.lock().await.clone();
    let core_tun_enabled = state.core_status.lock().await.tun_enabled;
    let enabled = settings_snap.tun_enabled.unwrap_or(core_tun_enabled);
    let default_stack = default_tun_stack_for_os(cfg!(target_os = "windows"));
    let stack = if cfg!(target_os = "windows") {
        "smoltcp".to_string()
    } else {
        settings_snap
            .config_overrides
            .tun_stack
            .unwrap_or_else(|| default_stack.to_string())
    };
    let device = settings_snap
        .config_overrides
        .tun_device
        .unwrap_or_else(|| "calibox0".to_string());

    let caps = match manager::resolve_binary_for_state(settings_snap.core_binary_path.as_deref()) {
        Ok(bin) => platform::check_core_privileges(&bin),
        Err(err) => platform::PlatformCapabilities {
            platform: platform::PLATFORM_NAME,
            tun_supported: cfg!(any(target_os = "linux", target_os = "windows")),
            privilege_ready: false,
            service_installed: false,
            capabilities_summary: Vec::new(),
            hint: err,
        },
    };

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

pub async fn prepare_tun_privilege(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    let (custom_path, listen_addr, api_secret) = {
        let s = state.settings.lock().await;
        (
            s.core_binary_path.clone(),
            format!("{}:{}", s.controller_host.trim(), s.controller_port),
            s.controller_secret.clone(),
        )
    };
    let binary =
        manager::resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;

    let _ = tokio::task::spawn_blocking(move || {
        platform::elevate_core_privileges(&binary, &listen_addr, &api_secret)
    })
    .await
    .map_err(|e| AppError::Platform(format!("Privilege task failed: {e}")))?
    .map_err(AppError::Platform)?;

    let status = get_tun_status(state).await;
    let _ = app.emit("tun-status-changed", &status);
    Ok(status)
}

pub async fn remove_tun_service(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    if *state.windows_service_managed.lock().await {
        let _ = manager::stop_core(app, state).await;
    }

    let custom_path = state.settings.lock().await.core_binary_path.clone();
    let binary = manager::resolve_binary_for_state(custom_path.as_deref()).ok();

    let _ =
        tokio::task::spawn_blocking(move || platform::remove_core_privileges(binary.as_deref()))
            .await
            .map_err(|e| AppError::Platform(format!("Service removal task failed: {e}")))?
            .map_err(AppError::Platform)?;

    let status = get_tun_status(state).await;
    let _ = app.emit("tun-status-changed", &status);
    crate::tray::rebuild_or_sync_tray(app).await;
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
