use tauri::{AppHandle, State};

use crate::core::{manager, release};
use crate::error::AppResult;
use crate::platform;
use crate::state::{
    AppState, CoreRelease, CoreStatus, CoreUpdate, GeodataDownload, LogTailResult, PlatformInfo,
};

#[tauri::command]
pub async fn get_core_status(state: State<'_, AppState>) -> AppResult<CoreStatus> {
    let mut status = state.core_status.lock().await.clone();
    if let Some(started) = *state.core_started_at.lock().await {
        let elapsed = chrono::Utc::now()
            .signed_duration_since(started)
            .num_seconds();
        status.uptime_secs = elapsed.max(0) as u64;
    }
    Ok(status)
}

#[tauri::command]
pub async fn get_geodata_download(
    state: State<'_, AppState>,
) -> AppResult<Option<GeodataDownload>> {
    Ok(manager::current_geodata_download(&state))
}

#[tauri::command]
pub async fn start_core(app: AppHandle, state: State<'_, AppState>) -> AppResult<CoreStatus> {
    manager::start_core(&app, &state).await
}

#[tauri::command]
pub async fn stop_core(app: AppHandle, state: State<'_, AppState>) -> AppResult<CoreStatus> {
    manager::stop_core(&app, &state).await
}

#[tauri::command]
pub async fn restart_core(app: AppHandle, state: State<'_, AppState>) -> AppResult<CoreStatus> {
    manager::restart_core(&app, &state).await
}

#[tauri::command]
pub async fn get_core_update(state: State<'_, AppState>) -> AppResult<Option<CoreUpdate>> {
    Ok(manager::core_update(&state).await)
}

#[tauri::command]
pub async fn update_core(app: AppHandle, state: State<'_, AppState>) -> AppResult<CoreStatus> {
    manager::update_core(&app, &state).await
}

#[tauri::command]
pub async fn check_core_release(state: State<'_, AppState>) -> AppResult<Option<CoreRelease>> {
    release::check(&state).await
}

#[tauri::command]
pub async fn change_core(
    app: AppHandle,
    state: State<'_, AppState>,
    download: bool,
) -> AppResult<CoreStatus> {
    manager::change_core(&app, &state, download).await
}

/// The newest core on this computer and the one of the app.
#[tauri::command]
pub async fn core_versions() -> (String, String) {
    let edition = release::EDITION;
    (
        format!("{}{edition}", release::version()),
        format!("{}{edition}", release::BUNDLED),
    )
}

#[tauri::command]
pub async fn reload_core_config(app: AppHandle, state: State<'_, AppState>) -> AppResult<()> {
    manager::reload_core_config(&app, &state).await
}

#[tauri::command]
pub async fn validate_profile_yaml(
    app: AppHandle,
    state: State<'_, AppState>,
    yaml_content: String,
) -> AppResult<()> {
    manager::validate_profile_yaml(&app, &state, &yaml_content).await
}

#[tauri::command]
pub async fn read_core_log_tail(
    state: State<'_, AppState>,
    max_lines: Option<usize>,
) -> AppResult<LogTailResult> {
    manager::read_core_log_tail(&state, max_lines.unwrap_or(250)).await
}

#[tauri::command]
pub async fn detect_core_binary(state: State<'_, AppState>) -> AppResult<Option<String>> {
    let custom = state.settings.lock().await.core_binary_path.clone();
    let resolved =
        tokio::task::spawn_blocking(move || manager::resolve_binary_for_state(custom.as_deref()))
            .await
            .map_err(|e| crate::error::AppError::Core(format!("Binary lookup failed: {e}")))?;
    Ok(resolved.ok().map(|p| p.to_string_lossy().to_string()))
}

#[tauri::command]
pub async fn get_platform_info(state: State<'_, AppState>) -> AppResult<PlatformInfo> {
    let custom = state.settings.lock().await.core_binary_path.clone();
    let (binary, caps) = tokio::task::spawn_blocking(move || {
        let binary = manager::resolve_binary_for_state(custom.as_deref()).ok();
        let caps = match binary {
            Some(ref bin) => platform::check_core_privileges(bin),
            None => platform::PlatformCapabilities {
                platform: platform::PLATFORM_NAME,
                tun_supported: cfg!(any(target_os = "linux", target_os = "windows")),
                privilege_ready: false,
                service_installed: false,
                capabilities_summary: Vec::new(),
                hint: format!("{} binary not located yet.", platform::CORE_BINARY_NAME),
            },
        };
        (binary, caps)
    })
    .await
    .map_err(|e| crate::error::AppError::Platform(format!("Platform check failed: {e}")))?;
    Ok(PlatformInfo {
        platform: platform::PLATFORM_NAME.to_string(),
        arch: std::env::consts::ARCH.to_string(),
        core_binary_name: platform::CORE_BINARY_NAME.to_string(),
        core_binary_path: binary.map(|p| p.to_string_lossy().to_string()),
        tun_supported: caps.tun_supported,
        privilege_ready: caps.privilege_ready,
        service_installed: caps.service_installed,
        capabilities: caps.capabilities_summary,
        hint: caps.hint,
    })
}
