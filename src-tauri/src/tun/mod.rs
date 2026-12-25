use tauri::{AppHandle, Emitter};

use crate::core::compiler::default_tun_stack_for_os;
use crate::core::manager;
use crate::error::{AppError, AppResult};
use crate::platform;
use crate::settings;
use crate::state::{AppState, TunStatus};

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
    build_tun_status(state, &settings_snap, caps).await
}

pub async fn prepare_tun_privilege(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    let settings_snap = state.settings.lock().await.clone();
    let is_zh = settings_snap.language.starts_with("zh");
    let listen_addr = format!(
        "{}:{}",
        settings_snap.controller_host.trim(),
        settings_snap.controller_port
    );
    let api_secret = settings_snap.controller_secret.clone();
    let binary = manager::resolve_binary_for_state(settings_snap.core_binary_path.as_deref())
        .map_err(AppError::Core)?;

    let caps = tokio::task::spawn_blocking(move || {
        platform::elevate_core_privileges(&binary, &listen_addr, &api_secret)
    })
    .await
    .map_err(|e| AppError::Platform(format!("Privilege task failed: {e}")))?
    .map_err(|e| AppError::Platform(e.localized_message(is_zh)))?;

    let status = build_tun_status(state, &settings_snap, caps).await;
    let _ = app.emit("tun-status-changed", &status);
    Ok(status)
}

pub async fn remove_tun_service(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    if *state.windows_service_managed.lock().await {
        let _ = manager::stop_core(app, state).await;
    }

    let settings_snap = state.settings.lock().await.clone();
    let is_zh = settings_snap.language.starts_with("zh");
    let binary = manager::resolve_binary_for_state(settings_snap.core_binary_path.as_deref()).ok();

    let caps =
        tokio::task::spawn_blocking(move || platform::remove_core_privileges(binary.as_deref()))
            .await
            .map_err(|e| AppError::Platform(format!("Service removal task failed: {e}")))?
            .map_err(|e| AppError::Platform(e.localized_message(is_zh)))?;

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
