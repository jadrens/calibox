use std::fs::OpenOptions;
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::Duration;
use chrono::Utc;
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncBufReadExt, BufReader as AsyncBufReader};
use tokio::process::Command as AsyncCommand;
use uuid::Uuid;

use crate::core::compiler::{compile_profile, controller_base_url, is_clash_schema};
use crate::error::{AppError, AppResult};
use crate::platform;
use crate::profile::store as profile_store;
use crate::state::{
    AppState, ControllerConfig, ControllerSource, CoreLogLineEvent, CoreRunState, CoreStatus,
    CoreStatusEvent, LogTailResult,
};

const MAX_LOG_SIZE_BYTES: u64 = 10 * 1024 * 1024;

pub fn resolve_binary_for_state(custom_path: Option<&str>) -> Result<PathBuf, String> {
    let exe_dir = std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(Path::to_path_buf));
    platform::resolve_core_binary(exe_dir.as_deref(), custom_path)
}

fn emit_core_status(app: &AppHandle, status: &CoreStatus) {
    let _ = app.emit(
        "core-status-changed",
        CoreStatusEvent {
            status: status.clone(),
        },
    );
}

fn rotate_log_if_needed(path: &Path) {
    if let Ok(meta) = std::fs::metadata(path) {
        if meta.len() > MAX_LOG_SIZE_BYTES {
            let backup = path.with_extension("log.old");
            let _ = std::fs::rename(path, backup);
        }
    }
}

pub async fn probe_core_version(binary_path: &Path) -> Option<String> {
    let out = Command::new(binary_path).arg("-V").output().ok()?;
    if !out.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&out.stdout).trim().to_string();
    if text.is_empty() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        if err.is_empty() { None } else { Some(err) }
    } else {
        Some(text)
    }
}

pub async fn convert_profile_if_needed(state: &AppState, raw_yaml: &str) -> AppResult<String> {
    let auto_convert = state.settings.lock().await.auto_convert_clash_profiles;
    if !auto_convert || !is_clash_schema(raw_yaml) {
        return Ok(raw_yaml.to_string());
    }

    let custom_path = state.settings.lock().await.core_binary_path.clone();
    let binary = resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;

    let tmp_dir = state.paths.work_dir.join("tmp");
    tokio::fs::create_dir_all(&tmp_dir).await?;
    let id = Uuid::new_v4();
    let in_path = tmp_dir.join(format!("convert-in-{id}.yaml"));
    let out_path = tmp_dir.join(format!("convert-out-{id}.yaml"));
    tokio::fs::write(&in_path, raw_yaml.as_bytes()).await?;

    let output = AsyncCommand::new(&binary)
        .args(["convert", "--from", "clash", "-o"])
        .arg(&out_path)
        .arg("--work-dir")
        .arg(&state.paths.work_dir)
        .arg(&in_path)
        .output()
        .await;

    let result = match output {
        Ok(o) if o.status.success() => {
            let converted = tokio::fs::read_to_string(&out_path).await?;
            Ok(converted)
        }
        Ok(o) => {
            let stderr = String::from_utf8_lossy(&o.stderr).trim().to_string();
            Err(AppError::Core(format!(
                "calibox-core convert failed: {stderr}"
            )))
        }
        Err(e) => Err(AppError::Core(format!(
            "Failed to run calibox-core convert: {e}"
        ))),
    };

    let _ = tokio::fs::remove_file(&in_path).await;
    let _ = tokio::fs::remove_file(&out_path).await;
    result
}

pub async fn validate_profile_yaml(state: &AppState, raw_yaml: &str) -> AppResult<()> {
    let settings = state.settings.lock().await.clone();
    let compiled = compile_profile(raw_yaml, &settings, &state.paths.work_dir)?;

    let custom_path = settings.core_binary_path.clone();
    let binary = resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;

    let tmp_dir = state.paths.work_dir.join("tmp");
    tokio::fs::create_dir_all(&tmp_dir).await?;
    let tmp_yaml = tmp_dir.join(format!("check-{}.yaml", Uuid::new_v4()));
    tokio::fs::write(&tmp_yaml, compiled.yaml.as_bytes()).await?;

    let output = AsyncCommand::new(&binary)
        .arg("-d")
        .arg(&state.paths.work_dir)
        .arg("-c")
        .arg(&tmp_yaml)
        .arg("--check")
        .output()
        .await;

    let _ = tokio::fs::remove_file(&tmp_yaml).await;

    match output {
        Ok(o) if o.status.success() => Ok(()),
        Ok(o) => {
            let stderr = String::from_utf8_lossy(&o.stderr).trim().to_string();
            let stdout = String::from_utf8_lossy(&o.stdout).trim().to_string();
            let detail = if !stderr.is_empty() { stderr } else { stdout };
            Err(AppError::Core(format!(
                "Configuration check failed: {detail}"
            )))
        }
        Err(e) => Err(AppError::Core(format!(
            "Failed to execute calibox-core --check: {e}"
        ))),
    }
}

async fn wait_for_controller_ready(
    controller: &ControllerConfig,
    timeout: Duration,
) -> Option<String> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_millis(700))
        .no_proxy()
        .build()
        .ok()?;
    let url = format!("{}/version", controller_base_url(controller));
    let deadline = tokio::time::Instant::now() + timeout;
    while tokio::time::Instant::now() < deadline {
        let mut req = client.get(&url);
        if !controller.secret.is_empty() {
            req = req.bearer_auth(&controller.secret);
        }
        if let Ok(resp) = req.send().await {
            if resp.status().is_success() {
                if let Ok(val) = resp.json::<serde_json::Value>().await {
                    if let Some(v) = val.get("version").and_then(serde_json::Value::as_str) {
                        return Some(v.to_string());
                    }
                }
                return Some("unknown".to_string());
            }
        }
        tokio::time::sleep(Duration::from_millis(180)).await;
    }
    None
}

fn spawn_log_forwarder(
    app: AppHandle,
    log_path: PathBuf,
    reader: impl tokio::io::AsyncRead + Unpin + Send + 'static,
) {
    tokio::spawn(async move {
        let mut lines = AsyncBufReader::new(reader).lines();
        while let Ok(Some(line)) = lines.next_line().await {
            if let Ok(mut file) = OpenOptions::new().create(true).append(true).open(&log_path) {
                let _ = writeln!(file, "{line}");
            }
            let _ = app.emit(
                "core-log-line",
                CoreLogLineEvent {
                    line,
                    timestamp: Utc::now().to_rfc3339(),
                },
            );
        }
    });
}

fn cleanup_stale_pid(pid_file: &Path) {
    if let Ok(raw) = std::fs::read_to_string(pid_file) {
        if let Ok(pid) = raw.trim().parse::<u32>() {
            if platform::is_process_alive(pid) {
                platform::kill_pid_gracefully(pid);
            }
        }
        let _ = std::fs::remove_file(pid_file);
    }
}

pub async fn start_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.core_lock.lock().await;
    start_core_locked(app, state).await
}

async fn start_core_locked(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    if state.core_status.lock().await.state == CoreRunState::Running {
        return Ok(state.core_status.lock().await.clone());
    }

    let settings = state.settings.lock().await.clone();
    let binary = resolve_binary_for_state(settings.core_binary_path.as_deref())
        .map_err(AppError::Core)?;

    let (active_meta, raw_yaml) = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let active = profiles
            .into_iter()
            .find(|p| p.active)
            .ok_or_else(|| AppError::Profile("No active profile selected. Import or activate a profile first.".to_string()))?;
        let yaml = profile_store::read_profile_yaml(&state.paths, &active.id).await?;
        (active, yaml)
    };

    let compiled = compile_profile(&raw_yaml, &settings, &state.paths.work_dir)?;
    let effective_controller = match &settings.manual_controller {
        Some(manual) => {
            let mut c = manual.clone();
            c.source = ControllerSource::Manual;
            c
        }
        None => compiled.controller.clone(),
    };

    let runtime_path = state.paths.runtime_config_file();
    tokio::fs::create_dir_all(&state.paths.work_dir).await?;
    tokio::fs::write(&runtime_path, compiled.yaml.as_bytes()).await?;

    // Validate compiled runtime.yaml before starting
    let check_out = AsyncCommand::new(&binary)
        .arg("-d")
        .arg(&state.paths.work_dir)
        .arg("-c")
        .arg(&runtime_path)
        .arg("--check")
        .output()
        .await
        .map_err(|e| AppError::Core(format!("Failed to execute calibox-core --check: {e}")))?;
    if !check_out.status.success() {
        let detail = String::from_utf8_lossy(&check_out.stderr).trim().to_string();
        let err_msg = format!("Config check failed: {detail}");
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Error;
        status.error = Some(err_msg.clone());
        emit_core_status(app, &status);
        return Err(AppError::Core(err_msg));
    }

    cleanup_stale_pid(&state.paths.core_pid_file());
    let log_path = state.paths.core_log_file();
    rotate_log_if_needed(&log_path);

    {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Starting;
        status.binary_path = Some(binary.to_string_lossy().to_string());
        status.active_profile_id = Some(active_meta.id.clone());
        status.active_profile_name = Some(active_meta.name.clone());
        status.controller = effective_controller.clone();
        status.proxy_port = compiled.proxy_port;
        status.tun_enabled = compiled.tun_enabled;
        status.error = None;
        emit_core_status(app, &status);
    }

    let mut child = AsyncCommand::new(&binary)
        .arg("-d")
        .arg(&state.paths.work_dir)
        .arg("-c")
        .arg(&runtime_path)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| AppError::Core(format!("Failed to spawn calibox-core: {e}")))?;

    let pid = child.id();
    if let Some(p) = pid {
        let _ = std::fs::write(state.paths.core_pid_file(), p.to_string());
    }
    if let Some(stdout) = child.stdout.take() {
        spawn_log_forwarder(app.clone(), log_path.clone(), stdout);
    }
    if let Some(stderr) = child.stderr.take() {
        spawn_log_forwarder(app.clone(), log_path.clone(), stderr);
    }

    *state.core_child.lock().await = Some(child);
    *state.active_proxy_port.lock().await = compiled.proxy_port;

    let api_version = wait_for_controller_ready(&effective_controller, Duration::from_secs(6)).await;
    let bin_version = probe_core_version(&binary).await;
    let started_at = Utc::now();

    // Verify child didn't exit immediately
    let exited = {
        let mut guard = state.core_child.lock().await;
        if let Some(ref mut c) = *guard {
            match c.try_wait() {
                Ok(Some(st)) => Some(format!("calibox-core exited early with status {st}")),
                _ => None,
            }
        } else {
            Some("calibox-core handle missing".to_string())
        }
    };

    if let Some(err_msg) = exited {
        let _ = std::fs::remove_file(state.paths.core_pid_file());
        *state.core_child.lock().await = None;
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Error;
        status.pid = None;
        status.error = Some(err_msg.clone());
        emit_core_status(app, &status);
        return Err(AppError::Core(err_msg));
    }

    *state.core_started_at.lock().await = Some(started_at);
    let final_status = {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Running;
        status.pid = pid;
        status.version = bin_version.or(api_version);
        status.started_at = Some(started_at.to_rfc3339());
        status.uptime_secs = 0;
        status.error = None;
        let snap = status.clone();
        emit_core_status(app, &snap);
        snap
    };

    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(final_status)
}

pub async fn stop_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.core_lock.lock().await;
    stop_core_locked(app, state).await
}

async fn stop_core_locked(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    {
        let mut status = state.core_status.lock().await;
        if status.state == CoreRunState::Stopped {
            return Ok(status.clone());
        }
        status.state = CoreRunState::Stopping;
        emit_core_status(app, &status);
    }

    let child_opt = state.core_child.lock().await.take();
    if let Some(mut child) = child_opt {
        let pid = child.id().unwrap_or(0);
        if pid > 0 {
            platform::stop_process_gracefully(&mut child, pid).await;
        } else {
            let _ = child.kill().await;
            let _ = child.wait().await;
        }
    }
    cleanup_stale_pid(&state.paths.core_pid_file());
    *state.core_started_at.lock().await = None;

    let final_status = {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Stopped;
        status.pid = None;
        status.started_at = None;
        status.uptime_secs = 0;
        status.error = None;
        let snap = status.clone();
        emit_core_status(app, &snap);
        snap
    };

    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(final_status)
}

pub async fn restart_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.core_lock.lock().await;
    let _ = stop_core_locked(app, state).await;
    start_core_locked(app, state).await
}

pub async fn reload_core_config(app: &AppHandle, state: &AppState) -> AppResult<()> {
    let is_running = state.core_status.lock().await.state == CoreRunState::Running;
    if !is_running {
        return Ok(());
    }

    let settings = state.settings.lock().await.clone();
    let (active_meta, raw_yaml) = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let Some(active) = profiles.into_iter().find(|p| p.active) else {
            return Ok(());
        };
        let yaml = profile_store::read_profile_yaml(&state.paths, &active.id).await?;
        (active, yaml)
    };

    validate_profile_yaml(state, &raw_yaml).await?;
    let compiled = compile_profile(&raw_yaml, &settings, &state.paths.work_dir)?;
    let runtime_path = state.paths.runtime_config_file();
    tokio::fs::write(&runtime_path, compiled.yaml.as_bytes()).await?;

    let controller = state.core_status.lock().await.controller.clone();
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(6))
        .no_proxy()
        .build()?;
    let url = format!("{}/configs?force=true", controller_base_url(&controller));
    let mut req = client.put(&url).json(&serde_json::json!({
        "path": runtime_path.to_string_lossy().to_string(),
        "payload": ""
    }));
    if !controller.secret.is_empty() {
        req = req.bearer_auth(&controller.secret);
    }

    let reload_ok = match req.send().await {
        Ok(resp) => resp.status().is_success(),
        Err(_) => false,
    };

    if reload_ok {
        *state.active_proxy_port.lock().await = compiled.proxy_port;
        let mut status = state.core_status.lock().await;
        status.active_profile_id = Some(active_meta.id);
        status.active_profile_name = Some(active_meta.name);
        status.proxy_port = compiled.proxy_port;
        status.tun_enabled = compiled.tun_enabled;
        emit_core_status(app, &status);
        Ok(())
    } else {
        // Fallback to clean restart if hot reload fails
        restart_core(app, state).await?;
        Ok(())
    }
}

pub async fn read_core_log_tail(state: &AppState, max_lines: usize) -> AppResult<LogTailResult> {
    let log_path = state.paths.core_log_file();
    let path_str = log_path.to_string_lossy().to_string();
    if !log_path.is_file() {
        return Ok(LogTailResult {
            path: path_str,
            lines: Vec::new(),
        });
    }
    let lines = tokio::task::spawn_blocking(move || -> Vec<String> {
        let Ok(file) = std::fs::File::open(&log_path) else {
            return Vec::new();
        };
        let reader = BufReader::new(file);
        let all: Vec<String> = reader.lines().map_while(Result::ok).collect();
        let cap = max_lines.max(1).min(5000);
        let start = all.len().saturating_sub(cap);
        all[start..].to_vec()
    })
    .await
    .map_err(|e| AppError::Core(format!("Failed to read core log: {e}")))?;

    Ok(LogTailResult {
        path: path_str,
        lines,
    })
}
