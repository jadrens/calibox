use tauri::{AppHandle, State};

use crate::core::manager;
use crate::error::AppResult;
use crate::state::{AppState, CoreStatus, LogTailResult};

#[tauri::command]
pub async fn get_core_status(state: State<'_, AppState>) -> AppResult<CoreStatus> {
    Ok(state.core_status.lock().await.clone())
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
pub async fn reload_core_config(app: AppHandle, state: State<'_, AppState>) -> AppResult<()> {
    manager::reload_core_config(&app, &state).await
}

#[tauri::command]
pub async fn validate_profile_yaml(
    state: State<'_, AppState>,
    yaml_content: String,
) -> AppResult<()> {
    manager::validate_profile_yaml(&state, &yaml_content).await
}

#[tauri::command]
pub async fn read_core_log_tail(
    state: State<'_, AppState>,
    max_lines: Option<usize>,
) -> AppResult<LogTailResult> {
    manager::read_core_log_tail(&state, max_lines.unwrap_or(200)).await
}
