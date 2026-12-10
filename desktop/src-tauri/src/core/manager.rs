use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use chrono::Utc;
use tauri::{AppHandle, Emitter, Manager};
use tokio::fs::OpenOptions;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncSeekExt, AsyncWriteExt, BufReader};
use tokio::process::Command;
use tokio::sync::Mutex;
use uuid::Uuid;

use crate::core::compiler::{compile_profile, controller_base_url};
use crate::error::{AppError, AppResult};
use crate::profile::store as profile_store;
use crate::state::{
    AppState, ControllerSource, CoreLogLineEvent, CoreRunState, CoreStatus, CoreStatusEvent,
    LogTailResult,
};

fn configure_command(cmd: &mut Command) {
    cmd.kill_on_drop(true);
    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x08000000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
}

fn extract_yaml_mode(yaml: &str) -> Option<String> {
    let doc: serde_yaml_ng::Value = serde_yaml_ng::from_str(yaml).ok()?;
    doc.get("mode")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_ascii_lowercase())
        .filter(|s| !s.is_empty())
}

async fn cleanup_stale_pidfile(pid_path: &Path) {
    let Ok(raw) = tokio::fs::read_to_string(pid_path).await else {
        return;
    };
    if let Ok(pid) = raw.trim().parse::<u32>() {
        #[cfg(target_os = "linux")]
        {
            let comm_path = format!("/proc/{}/comm", pid);
            if let Ok(comm) = tokio::fs::read_to_string(&comm_path).await {
                if comm.to_ascii_lowercase().contains("mihomo") {
                    let pid_str = pid.to_string();
                    let _ = tokio::process::Command::new("kill")
                        .args(["-TERM", &pid_str])
                        .status()
                        .await;
                    for _ in 0..10 {
                        if !Path::new(&comm_path).exists() {
                            break;
                        }
                        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
                    }
                }
            }
        }
        #[cfg(not(target_os = "linux"))]
        {
            let _ = pid;
        }
    }
    let _ = tokio::fs::remove_file(pid_path).await;
}

pub fn resolve_core_binary(override_path: Option<&str>) -> AppResult<PathBuf> {
    if let Some(custom) = override_path.map(str::trim).filter(|s| !s.is_empty()) {
        let p = PathBuf::from(custom);
        if p.is_file() {
            return Ok(p);
        }
        return Err(AppError::Core(format!(
            "Configured core binary not found: {}",
            p.display()
        )));
    }

    let exe_name = if cfg!(windows) {
        "mihomo.exe"
    } else {
        "mihomo"
    };

    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            let direct = dir.join(exe_name);
            if direct.is_file() {
                return Ok(direct);
            }
            let in_bins = dir.join("binaries").join(exe_name);
            if in_bins.is_file() {
                return Ok(in_bins);
            }
        }
    }

    if let Some(path_var) = std::env::var_os("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let candidate = dir.join(exe_name);
            if candidate.is_file() {
                return Ok(candidate);
            }
        }
    }

    #[cfg(unix)]
    {
        let sys = PathBuf::from("/usr/bin/mihomo");
        if sys.is_file() {
            return Ok(sys);
        }
    }

    Err(AppError::Core(
        "Mihomo core binary not found in override, sidecar, PATH, or /usr/bin/mihomo".to_string(),
    ))
}

async fn probe_version(bin: &Path) -> Option<String> {
    let mut cmd = Command::new(bin);
    cmd.arg("-v");
    configure_command(&mut cmd);

    let out = tokio::time::timeout(std::time::Duration::from_secs(5), cmd.output())
        .await
        .ok()?
        .ok()?;
    let text = String::from_utf8_lossy(&out.stdout);
    text.lines()
        .next()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToOwned::to_owned)
}

pub async fn validate_profile_yaml(state: &AppState, yaml_content: &str) -> AppResult<()> {
    let settings = state.settings.lock().await.clone();
    let compiled = compile_profile(yaml_content, &settings)?;
    let bin = resolve_core_binary(settings.core_binary_override.as_deref())?;

    tokio::fs::create_dir_all(&state.paths.work_dir).await?;
    let tmp_path = state
        .paths
        .work_dir
        .join(format!(".validate-{}.yaml", Uuid::new_v4()));
    tokio::fs::write(&tmp_path, compiled.yaml.as_bytes()).await?;

    let mut cmd = Command::new(&bin);
    cmd.arg("-t")
        .arg("-d")
        .arg(&state.paths.work_dir)
        .arg("-f")
        .arg(&tmp_path);
    configure_command(&mut cmd);

    let output_res = tokio::time::timeout(std::time::Duration::from_secs(15), cmd.output()).await;
    let _ = tokio::fs::remove_file(&tmp_path).await;

    let output = match output_res {
        Ok(res) => res?,
        Err(_) => {
            return Err(AppError::Profile(
                "Core validation timed out after 15s".to_string(),
            ))
        }
    };
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        let stdout = String::from_utf8_lossy(&output.stdout);
        let detail = if !stderr.trim().is_empty() {
            stderr.trim().to_string()
        } else {
            stdout.trim().to_string()
        };
        return Err(AppError::Profile(format!(
            "Core validation failed: {}",
            detail
        )));
    }
    Ok(())
}

pub fn emit_core_status(app: &AppHandle, status: &CoreStatus) {
    let _ = app.emit(
        "core-status-changed",
        CoreStatusEvent {
            status: status.clone(),
        },
    );
}

fn spawn_log_reader<R>(
    reader: R,
    log_file: Arc<Mutex<tokio::fs::File>>,
    app: AppHandle,
) where
    R: tokio::io::AsyncRead + Unpin + Send + 'static,
{
    tokio::spawn(async move {
        let mut lines = BufReader::new(reader).lines();
        while let Ok(Some(line)) = lines.next_line().await {
            {
                let mut f = log_file.lock().await;
                let _ = f.write_all(line.as_bytes()).await;
                let _ = f.write_all(b"\n").await;
            }
            let _ = app.emit("core-log-line", CoreLogLineEvent { line });
        }
    });
}

pub async fn start_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.lifecycle_lock.lock().await;
    start_core_inner(app, state).await
}

async fn start_core_inner(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    {
        let mut status = state.core_status.lock().await;
        if matches!(status.state, CoreRunState::Running | CoreRunState::Starting) {
            return Ok(status.clone());
        }
        status.state = CoreRunState::Starting;
        status.error = None;
        emit_core_status(app, &status);
    }
    crate::tray::sync_tray_state(app).await;

    let gen_id = state.core_generation.fetch_add(1, Ordering::SeqCst) + 1;

    match start_core_prepare_and_spawn(app, state, gen_id).await {
        Ok(status) => Ok(status),
        Err(err) => {
            *state.current_outbound_mode.lock().await = None;
            let err_status = {
                let mut status = state.core_status.lock().await;
                status.state = CoreRunState::Error;
                status.pid = None;
                status.started_at = None;
                status.error = Some(err.to_string());
                status.clone()
            };
            emit_core_status(app, &err_status);
            crate::tray::sync_tray_state(app).await;
            Err(err)
        }
    }
}

async fn start_core_prepare_and_spawn(
    app: &AppHandle,
    state: &AppState,
    gen_id: u64,
) -> AppResult<CoreStatus> {
    let settings = state.settings.lock().await.clone();
    let bin = resolve_core_binary(settings.core_binary_override.as_deref())?;
    let version = probe_version(&bin).await;

    let raw_yaml = profile_store::read_active_profile_yaml(&state.paths).await?;
    let compiled = compile_profile(&raw_yaml, &settings)?;

    tokio::fs::create_dir_all(&state.paths.work_dir).await?;
    let runtime_cfg = state.paths.runtime_config_file();
    let tmp_cfg = runtime_cfg.with_extension("yaml.tmp");
    tokio::fs::write(&tmp_cfg, compiled.yaml.as_bytes()).await?;
    tokio::fs::rename(&tmp_cfg, &runtime_cfg).await?;

    *state.active_proxy_port.lock().await = compiled.proxy_port;
    *state.current_outbound_mode.lock().await = extract_yaml_mode(&compiled.yaml);

    let controller = match &settings.manual_controller {
        Some(manual) => {
            let mut c = manual.clone();
            c.source = ControllerSource::Manual;
            c
        }
        None => compiled.controller.clone(),
    };

    const MAX_LOG_SIZE_BYTES: u64 = 10 * 1024 * 1024;
    let log_path = state.paths.core_log_file();
    if let Ok(meta) = tokio::fs::metadata(&log_path).await {
        if meta.len() > MAX_LOG_SIZE_BYTES {
            let old_path = log_path.with_extension("log.old");
            let _ = tokio::fs::rename(&log_path, &old_path).await;
        }
    }

    let file = OpenOptions::new()
        .create(true)
        .append(true)
        .open(&log_path)
        .await?;
    let log_file = Arc::new(Mutex::new(file));

    let mut cmd = Command::new(&bin);
    cmd.arg("-d")
        .arg(&state.paths.work_dir)
        .arg("-f")
        .arg(&runtime_cfg)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    configure_command(&mut cmd);

    let pid_file = state.paths.core_pid_file();
    cleanup_stale_pidfile(&pid_file).await;

    let mut child = cmd.spawn()?;
    let pid = child.id();

    if let Some(stdout) = child.stdout.take() {
        spawn_log_reader(stdout, Arc::clone(&log_file), app.clone());
    }
    if let Some(stderr) = child.stderr.take() {
        spawn_log_reader(stderr, Arc::clone(&log_file), app.clone());
    }

    // Fast startup liveness check (~200ms)
    for _ in 0..4 {
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        match child.try_wait() {
            Ok(Some(es)) => {
                return Err(AppError::Core(format!(
                    "Mihomo exited immediately with status: {}",
                    es
                )));
            }
            Ok(None) => {}
            Err(e) => {
                return Err(AppError::Core(format!(
                    "Failed to check Mihomo process status: {}",
                    e
                )));
            }
        }
    }

    if let Some(p) = pid {
        let _ = tokio::fs::write(&pid_file, p.to_string().as_bytes()).await;
    }

    *state.child.lock().await = Some(child);

    let new_status = {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Running;
        status.pid = pid;
        status.version = version;
        status.binary_path = Some(bin.to_string_lossy().to_string());
        status.started_at = Some(Utc::now().to_rfc3339());
        status.controller = controller;
        status.tun_enabled = compiled.tun_enabled;
        status.error = None;
        status.clone()
    };
    emit_core_status(app, &new_status);
    if *state.system_proxy_managed.lock().await {
        crate::sysproxy::sync_system_proxy_port(app, state, compiled.proxy_port).await;
    }
    crate::tray::rebuild_or_sync_tray(app).await;

    let app_tray_refresh = app.clone();
    tokio::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_millis(600)).await;
        let st = app_tray_refresh.state::<AppState>();
        if st.core_generation.load(Ordering::SeqCst) == gen_id {
            crate::tray::sync_tray_proxy_selection(&app_tray_refresh).await;
        }
    });

    // Monitor child exit
    let app_monitor = app.clone();
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(std::time::Duration::from_millis(500)).await;
            let state = app_monitor.state::<AppState>();
            if state.core_generation.load(Ordering::SeqCst) != gen_id {
                break;
            }
            let exited = {
                let mut guard = state.child.lock().await;
                if state.core_generation.load(Ordering::SeqCst) != gen_id {
                    break;
                }
                match guard.as_mut() {
                    Some(c) => match c.try_wait() {
                        Ok(Some(exit_status)) => {
                            *guard = None;
                            Some(Ok(exit_status))
                        }
                        Ok(None) => None,
                        Err(e) => {
                            *guard = None;
                            Some(Err(e))
                        }
                    },
                    None => break,
                }
            };

            if let Some(res) = exited {
                if state.core_generation.load(Ordering::SeqCst) != gen_id {
                    break;
                }
                let _ = tokio::fs::remove_file(state.paths.core_pid_file()).await;
                let unexpected_exit = {
                    let mut status = state.core_status.lock().await;
                    if state.core_generation.load(Ordering::SeqCst) != gen_id {
                        break;
                    }
                    if matches!(status.state, CoreRunState::Stopping | CoreRunState::Stopped) {
                        status.state = CoreRunState::Stopped;
                        status.pid = None;
                        emit_core_status(&app_monitor, &status);
                        false
                    } else {
                        match res {
                            Ok(es) if es.success() => {
                                status.state = CoreRunState::Stopped;
                                status.error = None;
                            }
                            Ok(es) => {
                                status.state = CoreRunState::Error;
                                status.error = Some(format!("Mihomo exited with status: {}", es));
                            }
                            Err(e) => {
                                status.state = CoreRunState::Error;
                                status.error = Some(format!("Mihomo wait error: {}", e));
                            }
                        }
                        status.pid = None;
                        emit_core_status(&app_monitor, &status);
                        true
                    }
                };
                if unexpected_exit {
                    *state.current_outbound_mode.lock().await = None;
                    crate::sysproxy::cleanup_system_proxy(Some(&app_monitor), &state).await;
                }
                crate::tray::rebuild_or_sync_tray(&app_monitor).await;
                break;
            }
        }
    });

    Ok(new_status)
}

pub async fn stop_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.lifecycle_lock.lock().await;
    stop_core_inner(app, state).await
}

async fn stop_core_inner(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    state.core_generation.fetch_add(1, Ordering::SeqCst);

    let already_stopped = {
        let status = state.core_status.lock().await;
        matches!(status.state, CoreRunState::Stopped)
    };
    if already_stopped && state.child.lock().await.is_none() {
        return Ok(state.core_status.lock().await.clone());
    }

    {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Stopping;
        emit_core_status(app, &status);
    }

    crate::sysproxy::cleanup_system_proxy(Some(app), state).await;

    let child_opt = state.child.lock().await.take();
    if let Some(mut child) = child_opt {
        let _ = child.kill().await;
        let _ = child.wait().await;
    }
    let _ = tokio::fs::remove_file(state.paths.core_pid_file()).await;

    let tun_default = state.settings.lock().await.tun_enabled.unwrap_or(false);
    *state.current_outbound_mode.lock().await = None;

    let new_status = {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Stopped;
        status.pid = None;
        status.started_at = None;
        status.error = None;
        status.tun_enabled = tun_default;
        status.clone()
    };
    emit_core_status(app, &new_status);
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(new_status)
}

pub async fn restart_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _guard = state.lifecycle_lock.lock().await;
    stop_core_inner(app, state).await?;
    start_core_inner(app, state).await
}

pub async fn reload_core_config(app: &AppHandle, state: &AppState) -> AppResult<()> {
    let _guard = state.lifecycle_lock.lock().await;
    reload_core_config_inner(app, state).await
}

async fn reload_core_config_inner(app: &AppHandle, state: &AppState) -> AppResult<()> {
    let settings = state.settings.lock().await.clone();
    let raw_yaml = profile_store::read_active_profile_yaml(&state.paths).await?;
    let compiled = compile_profile(&raw_yaml, &settings)?;

    tokio::fs::create_dir_all(&state.paths.work_dir).await?;
    let runtime_cfg = state.paths.runtime_config_file();
    let tmp_cfg = runtime_cfg.with_extension("yaml.tmp");
    tokio::fs::write(&tmp_cfg, compiled.yaml.as_bytes()).await?;
    tokio::fs::rename(&tmp_cfg, &runtime_cfg).await?;

    let prev_port = {
        let mut port_guard = state.active_proxy_port.lock().await;
        let prev = *port_guard;
        *port_guard = compiled.proxy_port;
        prev
    };

    let next_controller = match &settings.manual_controller {
        Some(manual) => {
            let mut c = manual.clone();
            c.source = ControllerSource::Manual;
            c
        }
        None => compiled.controller.clone(),
    };

    let (is_running, controller) = {
        let status = state.core_status.lock().await;
        (
            matches!(status.state, CoreRunState::Running),
            status.controller.clone(),
        )
    };

    if !is_running {
        {
            let mut status = state.core_status.lock().await;
            status.controller = next_controller;
            status.tun_enabled = compiled.tun_enabled;
            emit_core_status(app, &status);
        }
        if prev_port != compiled.proxy_port && *state.system_proxy_managed.lock().await {
            crate::sysproxy::sync_system_proxy_port(app, state, compiled.proxy_port).await;
        }
        return Ok(());
    }

    let controller_changed = controller.host != next_controller.host
        || controller.port != next_controller.port
        || controller.secret != next_controller.secret;
    if controller_changed {
        stop_core_inner(app, state).await?;
        return start_core_inner(app, state).await.map(|_| ());
    }

    let url = format!("{}/configs?force=true", controller_base_url(&controller));
    let mut req = state.http_client.put(&url).json(&serde_json::json!({
        "path": runtime_cfg.to_string_lossy().to_string()
    }));
    if !controller.secret.trim().is_empty() {
        req = req.bearer_auth(controller.secret.trim());
    }

    match req.send().await {
        Ok(resp) if resp.status().is_success() => {
            *state.current_outbound_mode.lock().await = extract_yaml_mode(&compiled.yaml);
            {
                let mut status = state.core_status.lock().await;
                status.controller = next_controller;
                status.tun_enabled = compiled.tun_enabled;
                emit_core_status(app, &status);
            }
            if prev_port != compiled.proxy_port && *state.system_proxy_managed.lock().await {
                crate::sysproxy::sync_system_proxy_port(app, state, compiled.proxy_port).await;
            }
            crate::tray::rebuild_or_sync_tray(app).await;
            Ok(())
        }
        _ => {
            // Fallback to full restart if hot-reload fails
            stop_core_inner(app, state).await?;
            start_core_inner(app, state).await.map(|_| ())
        }
    }
}

pub async fn read_core_log_tail(state: &AppState, max_lines: usize) -> AppResult<LogTailResult> {
    const MAX_LOG_TAIL_BYTES: u64 = 256 * 1024;
    let path = state.paths.core_log_file();
    let path_str = path.to_string_lossy().to_string();
    if !path.is_file() {
        return Ok(LogTailResult {
            lines: Vec::new(),
            path: path_str,
        });
    }
    let mut file = tokio::fs::File::open(&path).await?;
    let file_len = file.metadata().await?.len();
    let seek_pos = file_len.saturating_sub(MAX_LOG_TAIL_BYTES);
    if seek_pos > 0 {
        file.seek(std::io::SeekFrom::Start(seek_pos)).await?;
    }
    let mut buf = Vec::new();
    file.read_to_end(&mut buf).await?;
    let content = String::from_utf8_lossy(&buf);
    let mut all_lines: Vec<&str> = content.lines().collect();
    if seek_pos > 0 && !all_lines.is_empty() {
        all_lines.remove(0);
    }
    let start = all_lines.len().saturating_sub(max_lines);
    let lines = all_lines[start..].iter().map(|s| (*s).to_string()).collect();
    Ok(LogTailResult {
        lines,
        path: path_str,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{AppPaths, AppSettings};

    fn temp_state() -> (PathBuf, AppState) {
        let base = std::env::temp_dir().join(format!("calibox-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: base.join("config"),
            profiles_dir: base.join("data/profiles"),
            work_dir: base.join("data/work-dir"),
            data_dir: base.join("data"),
        };
        let state = AppState::new(paths, AppSettings::default());
        (base, state)
    }

    #[test]
    fn extract_yaml_mode_parses_known_modes_and_handles_invalid() {
        assert_eq!(extract_yaml_mode("mode: global\n"), Some("global".to_string()));
        assert_eq!(extract_yaml_mode("mode: Rule\n"), Some("rule".to_string()));
        assert_eq!(extract_yaml_mode("mode: \" DIRECT \"\n"), Some("direct".to_string()));
        assert_eq!(extract_yaml_mode("mixed-port: 7890\n"), None);
        assert_eq!(extract_yaml_mode("mode: \"   \"\n"), None);
        assert_eq!(extract_yaml_mode(":::invalid yaml ["), None);
    }

    #[tokio::test]
    async fn read_core_log_tail_missing_file_returns_empty() {
        let (base, state) = temp_state();
        let res = read_core_log_tail(&state, 50).await.unwrap();
        assert!(res.lines.is_empty());
        assert_eq!(
            res.path,
            state.paths.core_log_file().to_string_lossy().to_string()
        );
        let _ = std::fs::remove_dir_all(&base);
    }

    #[tokio::test]
    async fn read_core_log_tail_truncates_to_exact_max_lines() {
        let (base, state) = temp_state();
        tokio::fs::create_dir_all(&state.paths.work_dir).await.unwrap();
        let content = (1..=10)
            .map(|i| format!("line-{i}"))
            .collect::<Vec<_>>()
            .join("\n")
            + "\n";
        tokio::fs::write(state.paths.core_log_file(), content.as_bytes())
            .await
            .unwrap();

        let res = read_core_log_tail(&state, 4).await.unwrap();
        assert_eq!(res.lines, vec!["line-7", "line-8", "line-9", "line-10"]);

        let zero = read_core_log_tail(&state, 0).await.unwrap();
        assert!(zero.lines.is_empty());

        let _ = std::fs::remove_dir_all(&base);
    }

    #[tokio::test]
    async fn read_core_log_tail_large_file_reads_only_trailing_window() {
        let (base, state) = temp_state();
        tokio::fs::create_dir_all(&state.paths.work_dir).await.unwrap();

        let mut content = String::new();
        // Write > 300 KiB of prefix lines
        for i in 0..4500 {
            content.push_str(&format!("PREFIX_MARKER_{i:04}_padding_data_to_exceed_256kb_window_limit\n"));
        }
        assert!(content.len() > 256 * 1024);
        content.push_str("TAIL_ALPHA\nTAIL_BETA\nTAIL_GAMMA\n");

        tokio::fs::write(state.paths.core_log_file(), content.as_bytes())
            .await
            .unwrap();

        // Requesting many lines still skips the prefix outside the 256 KiB tail window
        let many = read_core_log_tail(&state, 10_000).await.unwrap();
        assert!(!many.lines.iter().any(|l| l.starts_with("PREFIX_MARKER_0000")));
        assert_eq!(
            &many.lines[many.lines.len() - 3..],
            &["TAIL_ALPHA", "TAIL_BETA", "TAIL_GAMMA"]
        );

        let exact = read_core_log_tail(&state, 2).await.unwrap();
        assert_eq!(exact.lines, vec!["TAIL_BETA", "TAIL_GAMMA"]);

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn resolve_core_binary_uses_override_and_rejects_missing() {
        let base = std::env::temp_dir().join(format!("calibox-test-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&base).unwrap();

        let bin_path = base.join("mihomo-custom");
        std::fs::write(&bin_path, b"#!/bin/sh\necho mihomo\n").unwrap();
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mut perms = std::fs::metadata(&bin_path).unwrap().permissions();
            perms.set_mode(0o755);
            std::fs::set_permissions(&bin_path, perms).unwrap();
        }

        let resolved = resolve_core_binary(Some(bin_path.to_str().unwrap()))
            .expect("explicit existing override should succeed");
        assert_eq!(resolved, bin_path);

        let missing = base.join("does-not-exist");
        let err = resolve_core_binary(Some(missing.to_str().unwrap()))
            .expect_err("missing override path should fail");
        assert!(err.to_string().contains("Configured core binary not found"));

        let _ = std::fs::remove_dir_all(&base);
    }
}
