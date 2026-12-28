#[cfg(target_os = "linux")]
mod linux;
pub mod pac;

use serde::{Deserialize, Serialize};
use std::io::{Read, Write};
use std::path::Path;
use std::process::{Command, Stdio};
use tauri::{AppHandle, Emitter};

use crate::error::{AppError, AppResult};
use crate::platform;
use crate::settings::{self, write_private_file_sync};
#[cfg(target_os = "linux")]
use linux::{read_gsettings, set_auto_proxy as set_os_auto_proxy, Sysproxy};
#[cfg(not(target_os = "linux"))]
use sysproxy::Sysproxy;

use crate::state::{AppPaths, AppState, CoreRunState, SystemProxyStatus};

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct SavedProxyState {
    pub manual_enable: bool,
    pub manual_host: String,
    pub manual_port: u16,
    pub manual_bypass: String,
    #[cfg(target_os = "linux")]
    pub gnome_mode: Option<String>,
    #[cfg(target_os = "linux")]
    pub gnome_autoconfig_url: Option<String>,
    #[cfg(target_os = "windows")]
    pub wininet: Option<crate::platform::windows::WinInetSnapshot>,
}

async fn stop_pac_server(state: &AppState) {
    if let Some(tx) = state.pac_shutdown_tx.lock().await.take() {
        let _ = tx.send(());
    }
    *state.pac_server_url.lock().await = None;
}

#[cfg(target_os = "windows")]
fn set_os_auto_proxy(pac_url: Option<&str>) {
    let _ = crate::platform::windows::set_wininet_auto_proxy(pac_url);
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn set_os_auto_proxy(_pac_url: Option<&str>) {}

fn capture_current_proxy_snapshot(default_bypass: &str) -> SavedProxyState {
    #[cfg(target_os = "linux")]
    let gnome_mode = read_gsettings("mode");
    #[cfg(target_os = "linux")]
    let gnome_autoconfig_url = if gnome_mode.as_deref() == Some("auto") {
        read_gsettings("autoconfig-url")
    } else {
        None
    };

    let cur = Sysproxy::get_system_proxy().ok();
    SavedProxyState {
        manual_enable: cur.as_ref().map(|s| s.enable).unwrap_or(false),
        manual_host: cur
            .as_ref()
            .map(|s| s.host.clone())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "127.0.0.1".to_string()),
        manual_port: cur
            .as_ref()
            .map(|s| s.port)
            .filter(|&p| p > 0)
            .unwrap_or(7890),
        manual_bypass: cur
            .as_ref()
            .map(|s| s.bypass.clone())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| default_bypass.to_string()),
        #[cfg(target_os = "linux")]
        gnome_mode,
        #[cfg(target_os = "linux")]
        gnome_autoconfig_url,
        #[cfg(target_os = "windows")]
        wininet: Some(crate::platform::windows::snapshot_wininet()),
    }
}

pub fn restore_saved_proxy_snapshot(snap: &SavedProxyState) {
    #[cfg(target_os = "windows")]
    if let Some(ref w) = snap.wininet {
        crate::platform::windows::restore_wininet(w);
        return;
    }

    let sp = Sysproxy {
        enable: snap.manual_enable,
        host: if snap.manual_host.is_empty() {
            "127.0.0.1".to_string()
        } else {
            snap.manual_host.clone()
        },
        port: if snap.manual_port == 0 {
            7890
        } else {
            snap.manual_port
        },
        bypass: snap.manual_bypass.clone(),
    };
    let _ = sp.set_system_proxy();

    #[cfg(target_os = "linux")]
    {
        if !snap.manual_enable {
            match snap.gnome_mode.as_deref() {
                Some("auto") => {
                    if let Some(ref u) = snap.gnome_autoconfig_url {
                        set_os_auto_proxy(Some(u));
                    }
                }
                _ => set_os_auto_proxy(None),
            }
        }
    }
}

pub fn recover_stale_system_proxy_from_file(backup_file: &Path) {
    if !backup_file.is_file() {
        return;
    }
    if let Ok(raw) = std::fs::read_to_string(backup_file) {
        if let Ok(snap) = serde_json::from_str::<SavedProxyState>(&raw) {
            restore_saved_proxy_snapshot(&snap);
        } else {
            set_os_auto_proxy(None);
            let sp = Sysproxy {
                enable: false,
                host: "127.0.0.1".to_string(),
                port: 7890,
                bypass: "localhost,127.0.0.1".to_string(),
            };
            let _ = sp.set_system_proxy();
        }
    }
    let _ = std::fs::remove_file(backup_file);
}

pub fn recover_stale_system_proxy(paths: &AppPaths) {
    recover_stale_system_proxy_from_file(&paths.sysproxy_backup_file());
}

fn should_guard_cleanup(input: &mut impl Read) -> bool {
    let mut sink = [0u8; 64];
    !matches!(input.read(&mut sink), Ok(n) if n > 0)
}

fn disarm_guard_writer(writer: &mut impl Write) {
    if let Err(err) = writer.write_all(b"k").and_then(|()| writer.flush()) {
        tracing::warn!("Failed to disarm sysproxy guard pipe: {err}");
    }
}

/// Runs inside `calibox-desktop --sysproxy-guard <backup_file> <core_pid_file>`.
/// Blocks until stdin closes (meaning the parent GUI exited or crashed), then restores system proxy
/// and stops any orphaned core process if cleanup did not already complete.
pub fn run_sysproxy_guard_process(backup_file: &Path, core_pid_file: &Path) {
    if !should_guard_cleanup(&mut std::io::stdin()) {
        return;
    }
    if backup_file.is_file() {
        recover_stale_system_proxy_from_file(backup_file);
    }
    platform::cleanup_verified_pid_file(core_pid_file);
}

fn spawn_crash_guard(paths: &AppPaths) -> Option<std::process::ChildStdin> {
    let self_exe = std::env::current_exe().ok()?;
    let mut cmd = Command::new(self_exe);
    cmd.arg("--sysproxy-guard")
        .arg(paths.sysproxy_backup_file())
        .arg(paths.core_pid_file())
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    platform::configure_std_command(&mut cmd);
    let mut child = cmd.spawn().ok()?;
    let stdin = child.stdin.take();
    // Detach wait in background thread so no zombie accumulates on Unix
    std::thread::spawn(move || {
        let _ = child.wait();
    });
    stdin
}

async fn has_active_child_core(state: &AppState) -> bool {
    if state.core_child.lock().await.is_some() {
        return true;
    }
    let pid_file = state.paths.core_pid_file();
    tokio::task::spawn_blocking(move || platform::verified_core_pid(&pid_file).is_some())
        .await
        .unwrap_or(false)
}

pub async fn ensure_crash_guard(state: &AppState) {
    if state.sysproxy_guard_stdin.lock().await.is_some() {
        return;
    }
    let paths = state.paths.clone();
    let spawned = tokio::task::spawn_blocking(move || spawn_crash_guard(&paths))
        .await
        .ok()
        .flatten();
    let mut guard_stdin = state.sysproxy_guard_stdin.lock().await;
    if guard_stdin.is_none() {
        *guard_stdin = spawned;
    } else if let Some(mut extra) = spawned {
        let _ = tokio::task::spawn_blocking(move || disarm_guard_writer(&mut extra)).await;
    }
}

async fn disarm_crash_guard(state: &AppState) {
    if let Some(mut stdin) = state.sysproxy_guard_stdin.lock().await.take() {
        let _ = tokio::task::spawn_blocking(move || {
            disarm_guard_writer(&mut stdin);
        })
        .await;
    }
}

pub async fn disarm_crash_guard_if_idle(state: &AppState) {
    let proxy_managed =
        *state.system_proxy_managed.lock().await || state.paths.sysproxy_backup_file().is_file();
    if !proxy_managed && !has_active_child_core(state).await {
        disarm_crash_guard(state).await;
    }
}

pub fn should_apply_os_system_proxy(user_enabled: bool, core_state: &CoreRunState) -> bool {
    user_enabled && *core_state == CoreRunState::Running
}

pub async fn leave_system_proxy_on(state: &AppState) {
    let _sp_guard = state.sysproxy_lock.lock().await;
    if state.pac_server_url.lock().await.is_some() {
        let bypass = state.settings.lock().await.system_proxy_bypass.clone();
        let port = *state.active_proxy_port.lock().await;
        stop_pac_server(state).await;
        let _ = tokio::task::spawn_blocking(move || apply_manual_proxy(port, bypass)).await;
    }
    disarm_crash_guard(state).await;
}

fn apply_manual_proxy(port: u16, bypass: String) -> AppResult<()> {
    set_os_auto_proxy(None);
    Sysproxy {
        enable: true,
        host: "127.0.0.1".to_string(),
        port,
        bypass,
    }
    .set_system_proxy()
    .map_err(|e| AppError::SysProxy(format!("Failed to enable system proxy: {e}")))
}

async fn withdraw_os_system_proxy(state: &AppState) {
    let bypass = state.settings.lock().await.system_proxy_bypass.clone();
    let port = *state.active_proxy_port.lock().await;
    let backup_file = state.paths.sysproxy_backup_file();
    let was_managed = *state.system_proxy_managed.lock().await;

    stop_pac_server(state).await;

    let _ = tokio::task::spawn_blocking(move || {
        if backup_file.is_file() {
            recover_stale_system_proxy_from_file(&backup_file);
        } else if was_managed {
            let sp = Sysproxy {
                enable: false,
                host: "127.0.0.1".to_string(),
                port,
                bypass,
            };
            let _ = sp.set_system_proxy();
            set_os_auto_proxy(None);
        }
    })
    .await;

    *state.system_proxy_managed.lock().await = false;
    disarm_crash_guard_if_idle(state).await;
}

async fn apply_os_system_proxy(state: &AppState) -> AppResult<()> {
    let settings = state.settings.lock().await.clone();
    let port = *state.active_proxy_port.lock().await;
    let backup_file = state.paths.sysproxy_backup_file();
    let was_managed = *state.system_proxy_managed.lock().await;

    stop_pac_server(state).await;

    if !backup_file.is_file() && !was_managed {
        let bypass_for_snap = settings.system_proxy_bypass.clone();
        let backup_for_snap = backup_file.clone();
        let _ = tokio::task::spawn_blocking(move || {
            let snap = capture_current_proxy_snapshot(&bypass_for_snap);
            if let Ok(json) = serde_json::to_vec_pretty(&snap) {
                let _ = write_private_file_sync(&backup_for_snap, &json);
            }
        })
        .await;
    }
    ensure_crash_guard(state).await;

    if settings.system_proxy_mode == "pac" {
        let script = settings
            .pac_script
            .clone()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| pac::default_pac_script(port));
        let (pac_url, tx) = pac::start_pac_server(script).await?;
        let pac_for_os = pac_url.clone();
        let _ = tokio::task::spawn_blocking(move || set_os_auto_proxy(Some(&pac_for_os))).await;
        *state.pac_server_url.lock().await = Some(pac_url);
        *state.pac_shutdown_tx.lock().await = Some(tx);
        *state.system_proxy_managed.lock().await = true;
    } else {
        let bypass = settings.system_proxy_bypass;
        tokio::task::spawn_blocking(move || apply_manual_proxy(port, bypass))
            .await
            .map_err(|e| AppError::SysProxy(format!("System proxy task failed: {e}")))??;
        *state.system_proxy_managed.lock().await = true;
    }
    Ok(())
}

fn is_local_proxy_endpoint(host: &str, port: u16, local_port: u16) -> bool {
    let trimmed = host.trim();
    port == local_port
        && (trimmed == "127.0.0.1"
            || trimmed.eq_ignore_ascii_case("localhost")
            || trimmed == "::1"
            || trimmed == "[::1]")
}

fn resolve_manual_system_proxy_status(
    user_pref_enabled: bool,
    core_running: bool,
    managed: bool,
    local_port: u16,
    bypass: String,
    os_proxy: Option<&Sysproxy>,
) -> SystemProxyStatus {
    let valid_os_pair = os_proxy.and_then(|s| {
        let trimmed = s.host.trim();
        if !trimmed.is_empty() && s.port > 0 {
            Some((s.enable, trimmed, s.port))
        } else {
            None
        }
    });

    let os_points_to_calibox = valid_os_pair
        .is_some_and(|(en, h, p)| en && (managed || is_local_proxy_endpoint(h, p, local_port)));
    let active = core_running && os_points_to_calibox;

    let (host, port) = if active {
        match valid_os_pair {
            Some((_, h, p)) => (h.to_string(), p),
            None => ("127.0.0.1".to_string(), local_port),
        }
    } else {
        ("127.0.0.1".to_string(), local_port)
    };

    SystemProxyStatus {
        enabled: user_pref_enabled || active,
        active,
        host,
        port,
        mode: "manual".to_string(),
        pac_url: None,
        bypass,
        managed,
    }
}

pub async fn get_system_proxy_status(state: &AppState) -> AppResult<SystemProxyStatus> {
    let settings = state.settings.lock().await.clone();
    let core_running = state.core_status.lock().await.state == CoreRunState::Running;
    let managed = *state.system_proxy_managed.lock().await;
    let pac_url = state.pac_server_url.lock().await.clone();
    let port = *state.active_proxy_port.lock().await;

    if settings.system_proxy_mode == "pac" {
        let os_active = managed && pac_url.is_some();
        let active = core_running && os_active;
        return Ok(SystemProxyStatus {
            enabled: settings.system_proxy_enabled || active,
            active,
            host: "127.0.0.1".to_string(),
            port,
            mode: "pac".to_string(),
            pac_url,
            bypass: settings.system_proxy_bypass,
            managed,
        });
    }

    let cur = tokio::task::spawn_blocking(Sysproxy::get_system_proxy)
        .await
        .ok()
        .and_then(Result::ok);
    Ok(resolve_manual_system_proxy_status(
        settings.system_proxy_enabled,
        core_running,
        managed,
        port,
        settings.system_proxy_bypass,
        cur.as_ref(),
    ))
}

pub async fn sync_system_proxy_with_core(app: &AppHandle, state: &AppState, core_running: bool) {
    let status = {
        let _sp_guard = state.sysproxy_lock.lock().await;
        let user_enabled = state.settings.lock().await.system_proxy_enabled;
        if core_running && user_enabled {
            let _ = apply_os_system_proxy(state).await;
        } else if !core_running
            && (*state.system_proxy_managed.lock().await
                || state.paths.sysproxy_backup_file().is_file()
                || state.sysproxy_guard_stdin.lock().await.is_some())
        {
            withdraw_os_system_proxy(state).await;
        }
        get_system_proxy_status(state).await
    };
    if let Ok(status) = status {
        let _ = app.emit("system-proxy-changed", &status);
    }
}

pub async fn set_system_proxy(
    app: &AppHandle,
    state: &AppState,
    enabled: bool,
) -> AppResult<SystemProxyStatus> {
    settings::update_and_save_settings(state, |s| {
        s.system_proxy_enabled = enabled;
    })
    .await?;

    let status = {
        let _sp_guard = state.sysproxy_lock.lock().await;
        let latest_enabled = state.settings.lock().await.system_proxy_enabled;
        let core_state = state.core_status.lock().await.state.clone();
        if should_apply_os_system_proxy(latest_enabled, &core_state) {
            apply_os_system_proxy(state).await?;
        } else {
            withdraw_os_system_proxy(state).await;
        }
        get_system_proxy_status(state).await?
    };

    let _ = app.emit("system-proxy-changed", &status);
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(status)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn system_proxy_only_applies_to_os_when_core_is_running() {
        assert!(should_apply_os_system_proxy(true, &CoreRunState::Running));
        assert!(!should_apply_os_system_proxy(false, &CoreRunState::Running));
        assert!(!should_apply_os_system_proxy(true, &CoreRunState::Stopped));
        assert!(!should_apply_os_system_proxy(true, &CoreRunState::Error));
        assert!(!should_apply_os_system_proxy(true, &CoreRunState::Starting));
        assert!(!should_apply_os_system_proxy(true, &CoreRunState::Stopping));
    }

    #[test]
    fn inactive_or_foreign_os_proxy_never_mixes_third_party_host_with_calibox_port() {
        let inactive_foreign = Sysproxy {
            enable: false,
            host: "10.9.9.9".to_string(),
            port: 3128,
            bypass: "localhost".to_string(),
        };

        // Core stopped + inactive OS proxy 10.9.9.9:3128 -> consistent 127.0.0.1:7890
        let st_stopped = resolve_manual_system_proxy_status(
            false,
            false,
            false,
            7890,
            "localhost,127.0.0.1".to_string(),
            Some(&inactive_foreign),
        );
        assert!(!st_stopped.active);
        assert!(!st_stopped.enabled);
        assert_eq!(st_stopped.host, "127.0.0.1");
        assert_eq!(st_stopped.port, 7890);

        // User pref enabled while core stopped -> pending state still shows consistent 127.0.0.1:7890
        let st_pending = resolve_manual_system_proxy_status(
            true,
            false,
            false,
            7890,
            "localhost,127.0.0.1".to_string(),
            Some(&inactive_foreign),
        );
        assert!(!st_pending.active);
        assert!(st_pending.enabled);
        assert_eq!(st_pending.host, "127.0.0.1");
        assert_eq!(st_pending.port, 7890);

        // Active unmanaged third-party OS proxy while core is running -> not treated as Calibox active
        let active_foreign = Sysproxy {
            enable: true,
            host: "10.9.9.9".to_string(),
            port: 3128,
            bypass: "localhost".to_string(),
        };
        let st_foreign_active = resolve_manual_system_proxy_status(
            false,
            true,
            false,
            7890,
            "localhost,127.0.0.1".to_string(),
            Some(&active_foreign),
        );
        assert!(!st_foreign_active.active);
        assert!(!st_foreign_active.enabled);
        assert_eq!(st_foreign_active.host, "127.0.0.1");
        assert_eq!(st_foreign_active.port, 7890);

        // Active Calibox-managed proxy -> active with consistent pair
        let active_calibox = Sysproxy {
            enable: true,
            host: "127.0.0.1".to_string(),
            port: 7890,
            bypass: "localhost".to_string(),
        };
        let st_calibox = resolve_manual_system_proxy_status(
            true,
            true,
            true,
            7890,
            "localhost,127.0.0.1".to_string(),
            Some(&active_calibox),
        );
        assert!(st_calibox.active);
        assert!(st_calibox.enabled);
        assert_eq!(st_calibox.host, "127.0.0.1");
        assert_eq!(st_calibox.port, 7890);

        // Malformed OS proxy with port == 0 never mixes foreign host with fallback port
        let malformed = Sysproxy {
            enable: true,
            host: "10.9.9.9".to_string(),
            port: 0,
            bypass: String::new(),
        };
        let st_malformed = resolve_manual_system_proxy_status(
            true,
            true,
            true,
            7890,
            "localhost".to_string(),
            Some(&malformed),
        );
        assert!(!st_malformed.active);
        assert_eq!(st_malformed.host, "127.0.0.1");
        assert_eq!(st_malformed.port, 7890);
    }

    #[test]
    fn disarmed_guard_pipe_skips_crash_cleanup_while_eof_triggers_recovery() {
        let mut disarmed_pipe = Vec::new();
        disarm_guard_writer(&mut disarmed_pipe);
        let mut cursor = std::io::Cursor::new(disarmed_pipe);
        assert!(
            !should_guard_cleanup(&mut cursor),
            "intentional proxy withdrawal must disarm guard instead of killing calibox-core"
        );

        let mut crashed_eof = std::io::Cursor::new(Vec::<u8>::new());
        assert!(
            should_guard_cleanup(&mut crashed_eof),
            "unexpected parent EOF must trigger crash recovery"
        );
    }

    #[tokio::test]
    async fn disarm_crash_guard_if_idle_keeps_guard_while_child_core_runs() {
        let root =
            std::env::temp_dir().join(format!("calibox-guard-idle-test-{}", uuid::Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();
        let state = AppState::new(paths.clone(), crate::state::AppSettings::default());

        // Write a verified PID record for the current test process to simulate an active child core
        platform::write_verified_pid_file(&paths.core_pid_file(), std::process::id());

        #[cfg(unix)]
        let mut sink_cmd = Command::new("sh");
        #[cfg(unix)]
        sink_cmd.args(["-c", "cat >/dev/null"]);
        #[cfg(windows)]
        let mut sink_cmd = Command::new("cmd");
        #[cfg(windows)]
        sink_cmd.args(["/C", "more >NUL"]);

        sink_cmd
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        platform::configure_std_command(&mut sink_cmd);
        let mut sink_child = sink_cmd.spawn().unwrap();
        *state.sysproxy_guard_stdin.lock().await = sink_child.stdin.take();

        // System proxy is OFF, but child core is still active -> guard MUST remain armed
        disarm_crash_guard_if_idle(&state).await;
        assert!(
            state.sysproxy_guard_stdin.lock().await.is_some(),
            "crash guard must stay armed while child calibox-core is running even with sysproxy off"
        );

        // Once child core stops (PID file removed) and sysproxy is off -> guard disarms cleanly
        std::fs::remove_file(paths.core_pid_file()).unwrap();
        disarm_crash_guard_if_idle(&state).await;
        assert!(state.sysproxy_guard_stdin.lock().await.is_none());

        let _ = sink_child.kill();
        let _ = sink_child.wait();
        let _ = std::fs::remove_dir_all(&root);
    }
}
