use chrono::Utc;
use serde_yaml_ng::Value;
use std::fs::OpenOptions;
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::{AsyncBufReadExt, BufReader as AsyncBufReader};
use tokio::process::Command as AsyncCommand;
use uuid::Uuid;

use crate::core::compiler::{
    compile_profile, compile_profile_for_os, controller_base_url, needs_profile_conversion,
};
use crate::core::geodata;
use crate::error::{AppError, AppResult};
use crate::platform;
use crate::profile::store as profile_store;
use crate::settings::write_private_file_sync;
use crate::state::{
    AppState, ControllerConfig, ControllerSource, CoreLogLineEvent, CoreRunState, CoreStatus,
    CoreStatusEvent, LogTailResult, TunPrivilegeRequest,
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
    let bin = binary_path.to_path_buf();
    tokio::task::spawn_blocking(move || {
        let mut cmd = Command::new(&bin);
        cmd.arg("-V");
        platform::configure_std_command(&mut cmd);
        let out = cmd.output().ok()?;
        if !out.status.success() {
            return None;
        }
        let text = String::from_utf8_lossy(&out.stdout).trim().to_string();
        if text.is_empty() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            if err.is_empty() {
                None
            } else {
                Some(err)
            }
        } else {
            Some(text)
        }
    })
    .await
    .ok()
    .flatten()
}

pub async fn convert_profile_if_needed(state: &AppState, raw_content: &str) -> AppResult<String> {
    let auto_convert = state.settings.lock().await.auto_convert_clash_profiles;
    if !auto_convert || !needs_profile_conversion(raw_content) {
        return Ok(raw_content.to_string());
    }

    let custom_path = state.settings.lock().await.core_binary_path.clone();
    let binary = resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;

    let tmp_dir = state.paths.work_dir.join("tmp");
    tokio::fs::create_dir_all(&tmp_dir).await?;
    let id = Uuid::new_v4();
    let in_path = tmp_dir.join(format!("convert-in-{id}.tmp"));
    let out_path = tmp_dir.join(format!("convert-out-{id}.yaml"));
    write_private_file_sync(&in_path, raw_content.as_bytes())?;

    let mut cmd = AsyncCommand::new(&binary);
    cmd.args(["convert", "--from", "auto", "-o"])
        .arg(&out_path)
        .arg("--work-dir")
        .arg(&state.paths.work_dir)
        .arg(&in_path);
    platform::configure_tokio_command(&mut cmd);
    let output = cmd.output().await;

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

/// Keeps the error of `calibox-core --check` and drops the log lines and warnings printed before it.
fn check_error_detail(stderr: &str, stdout: &str) -> String {
    let text = if stderr.trim().is_empty() {
        stdout
    } else {
        stderr
    };
    let lines: Vec<&str> = text.lines().map(str::trim).collect();
    let Some(start) = lines.iter().rposition(|line| line.starts_with("Error: ")) else {
        return lines
            .into_iter()
            .filter(|line| {
                !line.is_empty() && !line.contains("WARN") && !line.starts_with("Warnings (")
            })
            .collect::<Vec<_>>()
            .join("\n");
    };
    lines[start..]
        .iter()
        .filter(|line| !line.is_empty() && **line != "Caused by:")
        .map(|line| {
            let line = line.trim_start_matches("Error: ");
            match line.split_once(": ") {
                Some((index, rest)) if index.parse::<u32>().is_ok() => rest,
                _ => line,
            }
        })
        .collect::<Vec<_>>()
        .join(": ")
}

/// Runs `calibox-core --check` and downloads the GeoIP, GeoSite or ASN file that the rules need.
async fn check_config(
    app: &AppHandle,
    state: &AppState,
    binary: &Path,
    config_path: &Path,
    config: &str,
) -> AppResult<()> {
    let is_zh = state.settings.lock().await.language.starts_with("zh");
    let work_dir = &state.paths.work_dir;
    let mut downloaded: Option<&'static str> = None;
    loop {
        let mut cmd = AsyncCommand::new(binary);
        cmd.arg("-d")
            .arg(work_dir)
            .arg("-c")
            .arg(config_path)
            .arg("--check")
            .env("NO_COLOR", "1");
        platform::configure_tokio_command(&mut cmd);
        let out = cmd
            .output()
            .await
            .map_err(|e| AppError::Core(format!("Failed to execute calibox-core --check: {e}")))?;
        if out.status.success() {
            return Ok(());
        }
        let detail = check_error_detail(
            &String::from_utf8_lossy(&out.stderr),
            &String::from_utf8_lossy(&out.stdout),
        );
        if let Some(file) = geodata::missing_file(&detail, work_dir) {
            geodata::download(app, work_dir, config, file, is_zh).await?;
            downloaded = Some(file.name);
            continue;
        }
        if let Some(name) = downloaded.filter(|name| detail.contains(name)) {
            let _ = tokio::fs::remove_file(work_dir.join(name)).await;
        }
        return Err(AppError::Core(if is_zh {
            format!("配置检查未通过：{detail}")
        } else {
            format!("Configuration check failed: {detail}")
        }));
    }
}

/// Missing privileges are not a mistake in the profile. The app asks for them when the core starts.
fn without_privilege_errors(config: &str) -> AppResult<String> {
    let mut root: Value = serde_yaml_ng::from_str(config)?;
    root["config"]["on-unprivileged"] = Value::from("degrade");
    Ok(serde_yaml_ng::to_string(&root)?)
}

pub async fn validate_profile_yaml(
    app: &AppHandle,
    state: &AppState,
    raw_yaml: &str,
) -> AppResult<()> {
    let settings = state.settings.lock().await.clone();
    let compiled = compile_profile(raw_yaml, &settings, &state.paths.work_dir)?;
    let binary =
        resolve_binary_for_state(settings.core_binary_path.as_deref()).map_err(AppError::Core)?;

    let tmp_dir = state.paths.work_dir.join("tmp");
    tokio::fs::create_dir_all(&tmp_dir).await?;
    let tmp_yaml = tmp_dir.join(format!("check-{}.yaml", Uuid::new_v4()));
    let config = without_privilege_errors(&compiled.yaml)?;
    write_private_file_sync(&tmp_yaml, config.as_bytes())?;
    let result = check_config(app, state, &binary, &tmp_yaml, &config).await;
    let _ = tokio::fs::remove_file(&tmp_yaml).await;
    result
}

/// Asks for authorization in the window when TUN is wanted but the core has no privileges for it.
async fn tun_needs_privilege(app: &AppHandle, state: &AppState) -> AppResult<bool> {
    let settings = state.settings.lock().await.clone();
    let raw_yaml = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let Some(active) = profiles.into_iter().find(|p| p.active) else {
            return Ok(false);
        };
        profile_store::read_profile_yaml(&state.paths, &active.id).await?
    };
    if !compile_profile(&raw_yaml, &settings, &state.paths.work_dir)?.tun_enabled {
        return Ok(false);
    }
    let tun = crate::tun::get_tun_status(state).await;
    if !tun.supported || tun.privilege_ready {
        return Ok(false);
    }
    crate::tun::request_privilege(app, state, TunPrivilegeRequest::Start).await;
    Ok(true)
}

fn listen_addresses(config: &str) -> Vec<String> {
    let root: Value = serde_yaml_ng::from_str(config).unwrap_or_default();
    let listen = |node: Option<&Value>| {
        node.and_then(|n| n.get("listen"))
            .and_then(Value::as_str)
            .map(str::to_string)
    };
    let mut addresses: Vec<String> = listen(root.get("api")).into_iter().collect();
    if let Some(inbounds) = root.get("inbounds").and_then(Value::as_sequence) {
        addresses.extend(inbounds.iter().filter_map(|inbound| listen(Some(inbound))));
    }
    addresses.push(listen(root.get("dns")).unwrap_or_else(|| "127.0.0.1:1053".to_string()));
    addresses
}

/// Explains why the core stopped, from what it wrote to the log after `log_start`.
fn exit_reason(log_path: &Path, log_start: u64, config: &str, is_zh: bool) -> Option<String> {
    let log = std::fs::read(log_path).ok()?;
    let log = String::from_utf8_lossy(log.get(log_start as usize..).unwrap_or(&log)).into_owned();
    if !log.lines().any(|line| line.starts_with("Error: ")) {
        return None;
    }
    let detail = check_error_detail(&log, "");
    if !detail.contains("os error 98") && !detail.contains("os error 10048") {
        return Some(if is_zh {
            format!("内核启动失败：{detail}")
        } else {
            format!("The core failed to start: {detail}")
        });
    }
    let busy: Vec<String> = listen_addresses(config)
        .into_iter()
        .filter(|address| {
            std::net::TcpListener::bind(address.as_str())
                .is_err_and(|e| e.kind() == std::io::ErrorKind::AddrInUse)
        })
        .collect();
    let busy = if busy.is_empty() {
        detail
    } else {
        busy.join(if is_zh { "、" } else { ", " })
    };
    Some(if is_zh {
        format!("端口被其他程序占用：{busy}。请先退出占用它的程序（可能是另一个 calibox），或在配置中更换端口")
    } else {
        format!("Another program is using: {busy}. Quit it first (it may be another calibox), or change the port in the profile")
    })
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

fn redact_line(line: &str, secret: &str) -> String {
    let trimmed = secret.trim();
    if trimmed.is_empty() || !line.contains(trimmed) {
        return line.to_string();
    }
    line.replace(trimmed, "<redacted>")
}

fn spawn_log_forwarder(
    app: AppHandle,
    log_path: PathBuf,
    secret_to_redact: String,
    reader: impl tokio::io::AsyncRead + Unpin + Send + 'static,
) {
    tokio::spawn(async move {
        let mut lines = AsyncBufReader::new(reader).lines();
        while let Ok(Some(raw_line)) = lines.next_line().await {
            let line = redact_line(&raw_line, &secret_to_redact);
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

fn spawn_unexpected_exit_watcher(app: AppHandle, watched_pid: u32) {
    tokio::spawn(async move {
        let mut ticker = tokio::time::interval(Duration::from_secs(2));
        ticker.tick().await;
        loop {
            ticker.tick().await;
            let Some(state) = app.try_state::<AppState>() else {
                break;
            };
            let exited_status = {
                let mut child_guard = state.core_child.lock().await;
                let Some(ref mut child) = *child_guard else {
                    break;
                };
                if child.id() != Some(watched_pid) {
                    break;
                }
                match child.try_wait() {
                    Ok(Some(exit_st)) => {
                        *child_guard = None;
                        Some(exit_st)
                    }
                    Ok(None) => None,
                    Err(_) => break,
                }
            };

            if let Some(exit_st) = exited_status {
                let _ = std::fs::remove_file(state.paths.core_pid_file());
                *state.core_started_at.lock().await = None;
                crate::sysproxy::sync_system_proxy_with_core(&app, &state, false).await;
                {
                    let mut status = state.core_status.lock().await;
                    if status.state == CoreRunState::Running {
                        status.state = CoreRunState::Error;
                        status.pid = None;
                        status.started_at = None;
                        status.uptime_secs = 0;
                        status.error = Some(format!(
                            "calibox-core exited unexpectedly with status {exit_st}"
                        ));
                        emit_core_status(&app, &status);
                    }
                }
                crate::tray::rebuild_or_sync_tray(&app).await;
                break;
            }
        }
    });
}
fn cleanup_stale_pid(pid_file: &Path) {
    platform::cleanup_verified_pid_file(pid_file);
}

async fn push_payload_reload(controller: &ControllerConfig, yaml_payload: &str) -> bool {
    let Ok(client) = reqwest::Client::builder()
        .timeout(Duration::from_secs(6))
        .no_proxy()
        .build()
    else {
        return false;
    };
    let url = format!("{}/configs", controller_base_url(controller));
    let mut req = client.put(&url).json(&serde_json::json!({
        "payload": yaml_payload
    }));
    if !controller.secret.is_empty() {
        req = req.bearer_auth(&controller.secret);
    }
    matches!(req.send().await, Ok(resp) if resp.status().is_success())
}

pub async fn start_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.core_lock.lock().await;
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running && tun_needs_privilege(app, state).await? {
        return Ok(status);
    }
    start_core_locked(app, state).await
}

async fn start_core_locked(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    if state.core_status.lock().await.state == CoreRunState::Running {
        return Ok(state.core_status.lock().await.clone());
    }

    let settings = state.settings.lock().await.clone();
    let binary =
        resolve_binary_for_state(settings.core_binary_path.as_deref()).map_err(AppError::Core)?;

    let (active_meta, raw_yaml) = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let active = profiles.into_iter().find(|p| p.active).ok_or_else(|| {
            AppError::Profile(
                "No active profile selected. Import or activate a profile first.".to_string(),
            )
        })?;
        let yaml = profile_store::read_profile_yaml(&state.paths, &active.id).await?;
        (active, yaml)
    };

    #[cfg(target_os = "windows")]
    let service_data_dir = crate::platform::windows::resolve_service_launch_data_dir(
        &binary,
        compile_profile(&raw_yaml, &settings, &state.paths.work_dir)?.tun_enabled,
    );
    #[cfg(not(target_os = "windows"))]
    let service_data_dir: Option<PathBuf> = None;

    let use_windows_service = service_data_dir.is_some();
    let target_work_dir = service_data_dir.unwrap_or_else(|| state.paths.work_dir.clone());

    let compiled = compile_profile_for_os(
        &raw_yaml,
        &settings,
        &target_work_dir,
        cfg!(target_os = "windows"),
        use_windows_service,
    )?;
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
    write_private_file_sync(&runtime_path, compiled.yaml.as_bytes())?;

    // Validate compiled runtime.yaml before starting (on Windows unprivileged mode, skip check failure if service will run elevated)
    if !use_windows_service {
        if let Err(err) = check_config(app, state, &binary, &runtime_path, &compiled.yaml).await {
            crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;
            let mut status = state.core_status.lock().await;
            status.state = CoreRunState::Error;
            status.error = Some(err.to_string());
            emit_core_status(app, &status);
            return Err(err);
        }
    }

    cleanup_stale_pid(&state.paths.core_pid_file());
    let log_path = state.paths.core_log_file();
    rotate_log_if_needed(&log_path);
    let log_start = std::fs::metadata(&log_path).map_or(0, |meta| meta.len());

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

    let pid: Option<u32>;
    if use_windows_service {
        #[cfg(target_os = "windows")]
        {
            tokio::task::spawn_blocking(crate::platform::windows::start_core_service)
                .await
                .map_err(|e| AppError::Core(format!("Service start join error: {e}")))?
                .map_err(AppError::Core)?;
            let _ = wait_for_controller_ready(&effective_controller, Duration::from_secs(6)).await;
            if !push_payload_reload(&effective_controller, &compiled.yaml).await {
                let err_msg = "Windows service started, but applying profile configuration failed."
                    .to_string();
                crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;
                let mut status = state.core_status.lock().await;
                status.state = CoreRunState::Error;
                status.error = Some(err_msg.clone());
                emit_core_status(app, &status);
                return Err(AppError::Core(err_msg));
            }
            *state.windows_service_managed.lock().await = true;
            pid = None;
        }
        #[cfg(not(target_os = "windows"))]
        {
            pid = None;
        }
    } else {
        let mut spawn_cmd = AsyncCommand::new(&binary);
        spawn_cmd
            .arg("-d")
            .arg(&state.paths.work_dir)
            .arg("-c")
            .arg(&runtime_path)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        platform::configure_tokio_command(&mut spawn_cmd);
        let mut child = spawn_cmd
            .spawn()
            .map_err(|e| AppError::Core(format!("Failed to spawn calibox-core: {e}")))?;

        pid = child.id();
        if let Some(p) = pid {
            platform::write_verified_pid_file(&state.paths.core_pid_file(), p);
        }
        if let Some(stdout) = child.stdout.take() {
            spawn_log_forwarder(
                app.clone(),
                log_path.clone(),
                effective_controller.secret.clone(),
                stdout,
            );
        }
        if let Some(stderr) = child.stderr.take() {
            spawn_log_forwarder(
                app.clone(),
                log_path.clone(),
                effective_controller.secret.clone(),
                stderr,
            );
        }

        *state.core_child.lock().await = Some(child);
        *state.windows_service_managed.lock().await = false;
    }

    *state.active_proxy_port.lock().await = compiled.proxy_port;

    let api_version =
        wait_for_controller_ready(&effective_controller, Duration::from_secs(6)).await;
    let bin_version = probe_core_version(&binary).await;
    let started_at = Utc::now();

    if !use_windows_service {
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

        if let Some(fallback) = exited {
            let err_msg = exit_reason(
                &log_path,
                log_start,
                &compiled.yaml,
                settings.language.starts_with("zh"),
            )
            .unwrap_or(fallback);
            let _ = std::fs::remove_file(state.paths.core_pid_file());
            *state.core_child.lock().await = None;
            crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;
            let mut status = state.core_status.lock().await;
            status.state = CoreRunState::Error;
            status.pid = None;
            status.error = Some(err_msg.clone());
            emit_core_status(app, &status);
            return Err(AppError::Core(err_msg));
        }
    }

    if let Some(watched_pid) = pid {
        spawn_unexpected_exit_watcher(app.clone(), watched_pid);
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

    crate::sysproxy::sync_system_proxy_with_core(app, state, true).await;
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(final_status)
}

pub async fn stop_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.core_lock.lock().await;
    stop_core_locked(app, state).await
}

async fn stop_core_locked(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    // Withdraw OS system proxy BEFORE stopping calibox-core so applications never hit a closed proxy port
    crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;

    {
        let mut status = state.core_status.lock().await;
        if status.state == CoreRunState::Stopped {
            return Ok(status.clone());
        }
        status.state = CoreRunState::Stopping;
        emit_core_status(app, &status);
    }

    #[cfg(target_os = "windows")]
    if *state.windows_service_managed.lock().await {
        let _ = tokio::task::spawn_blocking(crate::platform::windows::stop_core_service).await;
        *state.windows_service_managed.lock().await = false;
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
    if tun_needs_privilege(app, state).await? {
        return Ok(state.core_status.lock().await.clone());
    }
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

    let svc_managed = *state.windows_service_managed.lock().await;
    if !svc_managed {
        validate_profile_yaml(app, state, &raw_yaml).await?;
    }
    #[cfg(target_os = "windows")]
    let target_work_dir = if svc_managed {
        crate::platform::windows::active_windows_service_data_dir().ok_or_else(|| {
            AppError::Core(
                "Protected Windows service data directory is not configured.".to_string(),
            )
        })?
    } else {
        state.paths.work_dir.clone()
    };
    #[cfg(not(target_os = "windows"))]
    let target_work_dir = state.paths.work_dir.clone();

    let compiled = compile_profile_for_os(
        &raw_yaml,
        &settings,
        &target_work_dir,
        cfg!(target_os = "windows"),
        svc_managed,
    )?;
    let runtime_path = state.paths.runtime_config_file();
    write_private_file_sync(&runtime_path, compiled.yaml.as_bytes())?;

    let controller = state.core_status.lock().await.controller.clone();
    let reload_ok = if svc_managed {
        push_payload_reload(&controller, &compiled.yaml).await
    } else {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(6))
            .no_proxy()
            .build()?;
        let url = format!("{}/configs", controller_base_url(&controller));
        let mut req = client.put(&url).json(&serde_json::json!({
            "path": runtime_path.to_string_lossy().to_string()
        }));
        if !controller.secret.is_empty() {
            req = req.bearer_auth(&controller.secret);
        }
        matches!(req.send().await, Ok(resp) if resp.status().is_success())
    };

    if reload_ok {
        *state.active_proxy_port.lock().await = compiled.proxy_port;
        {
            let mut status = state.core_status.lock().await;
            status.active_profile_id = Some(active_meta.id);
            status.active_profile_name = Some(active_meta.name);
            status.proxy_port = compiled.proxy_port;
            status.tun_enabled = compiled.tun_enabled;
            emit_core_status(app, &status);
        }
        crate::sysproxy::sync_system_proxy_with_core(app, state, true).await;
        Ok(())
    } else {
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
        let cap = max_lines.clamp(1, 5000);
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

#[cfg(test)]
mod check_tests {
    use super::{check_error_detail, exit_reason, without_privilege_errors};

    #[test]
    fn import_check_ignores_missing_privileges() {
        let config = without_privilege_errors("config:\n  mode: rule\n").unwrap();
        assert_eq!(
            config,
            "config:\n  mode: rule\n  on-unprivileged: degrade\n"
        );
    }

    #[test]
    fn names_the_port_that_is_in_use() {
        let taken = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let address = taken.local_addr().unwrap().to_string();
        let log = std::env::temp_dir().join(format!("calibox-log-{}", uuid::Uuid::new_v4()));
        std::fs::write(&log, "Error: old\nError: Address in use (os error 98)\n").unwrap();
        let config = format!("api:\n  listen: {address}\n");
        let reason = exit_reason(&log, 11, &config, false).unwrap();
        std::fs::remove_file(&log).unwrap();
        assert!(reason.contains(&address), "{reason}");
    }

    #[test]
    fn check_error_leaves_out_warnings() {
        let stderr = "2026-12-26T03:56:20Z  WARN calibox: proxy.tun disabled\nWarnings (1 privilege degradation(s)):\n  [WARN priv.tun.disable] proxy.tun: proxy.tun disabled\nError: rule 277\n\nCaused by:\n    missing geosite.dat in /work\n";
        assert_eq!(
            check_error_detail(stderr, ""),
            "rule 277: missing geosite.dat in /work"
        );
        assert_eq!(
            check_error_detail(
                "Error: dns\n\nCaused by:\n    0: ns\n    1: bad address\n",
                ""
            ),
            "dns: ns: bad address"
        );
    }
}
