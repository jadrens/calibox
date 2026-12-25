pub mod pac;

use sysproxy::Sysproxy;
use tauri::{AppHandle, Emitter};

use crate::error::{AppError, AppResult};
use crate::state::{AppState, SystemProxyStatus};

async fn stop_pac_server(state: &AppState) {
    if let Some(tx) = state.pac_shutdown_tx.lock().await.take() {
        let _ = tx.send(());
    }
    *state.pac_server_url.lock().await = None;
}

#[cfg(target_os = "linux")]
fn set_os_auto_proxy(pac_url: Option<&str>) {
    use std::process::Command;

    match pac_url {
        Some(url) => {
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "mode", "auto"])
                .status();
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "autoconfig-url", url])
                .status();
            for bin in ["kwriteconfig6", "kwriteconfig5"] {
                let _ = Command::new(bin)
                    .args([
                        "--file",
                        "kioslaverc",
                        "--group",
                        "Proxy Settings",
                        "--key",
                        "ProxyType",
                        "2",
                    ])
                    .status();
                let _ = Command::new(bin)
                    .args([
                        "--file",
                        "kioslaverc",
                        "--group",
                        "Proxy Settings",
                        "--key",
                        "Proxy Config Script",
                        url,
                    ])
                    .status();
            }
        }
        None => {
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "autoconfig-url", ""])
                .status();
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "mode", "none"])
                .status();
            for bin in ["kwriteconfig6", "kwriteconfig5"] {
                let _ = Command::new(bin)
                    .args([
                        "--file",
                        "kioslaverc",
                        "--group",
                        "Proxy Settings",
                        "--key",
                        "ProxyType",
                        "0",
                    ])
                    .status();
            }
        }
    }
}

#[cfg(not(target_os = "linux"))]
fn set_os_auto_proxy(_pac_url: Option<&str>) {
    // Future hook: Windows WinINet AutoConfigURL registry update
}

pub async fn get_system_proxy_status(state: &AppState) -> AppResult<SystemProxyStatus> {
    let settings = state.settings.lock().await.clone();
    let managed = *state.system_proxy_managed.lock().await;
    let pac_url = state.pac_server_url.lock().await.clone();
    let port = *state.active_proxy_port.lock().await;

    if settings.system_proxy_mode == "pac" {
        return Ok(SystemProxyStatus {
            enabled: managed && pac_url.is_some(),
            host: "127.0.0.1".to_string(),
            port,
            mode: "pac".to_string(),
            pac_url,
            bypass: settings.system_proxy_bypass,
            managed,
        });
    }

    let cur = Sysproxy::get_system_proxy().ok();
    Ok(SystemProxyStatus {
        enabled: cur.as_ref().map(|s| s.enable).unwrap_or(false),
        host: cur
            .as_ref()
            .map(|s| s.host.clone())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "127.0.0.1".to_string()),
        port: cur.as_ref().map(|s| s.port).filter(|&p| p > 0).unwrap_or(port),
        mode: "manual".to_string(),
        pac_url: None,
        bypass: settings.system_proxy_bypass,
        managed,
    })
}

pub async fn set_system_proxy(
    app: &AppHandle,
    state: &AppState,
    enabled: bool,
) -> AppResult<SystemProxyStatus> {
    let settings = state.settings.lock().await.clone();
    let port = *state.active_proxy_port.lock().await;

    stop_pac_server(state).await;

    if !enabled {
        let sp = Sysproxy {
            enable: false,
            host: "127.0.0.1".to_string(),
            port,
            bypass: settings.system_proxy_bypass.clone(),
        };
        let _ = sp.set_system_proxy();
        set_os_auto_proxy(None);
        *state.system_proxy_managed.lock().await = false;
    } else if settings.system_proxy_mode == "pac" {
        let script = settings
            .pac_script
            .clone()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| pac::default_pac_script(port));
        let (pac_url, tx) = pac::start_pac_server(script).await?;
        set_os_auto_proxy(Some(&pac_url));
        *state.pac_server_url.lock().await = Some(pac_url);
        *state.pac_shutdown_tx.lock().await = Some(tx);
        *state.system_proxy_managed.lock().await = true;
    } else {
        let sp = Sysproxy {
            enable: true,
            host: "127.0.0.1".to_string(),
            port,
            bypass: settings.system_proxy_bypass.clone(),
        };
        sp.set_system_proxy()
            .map_err(|e| AppError::SysProxy(format!("Failed to enable system proxy: {e}")))?;
        *state.system_proxy_managed.lock().await = true;
    }

    let status = get_system_proxy_status(state).await?;
    let _ = app.emit("system-proxy-changed", &status);
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(status)
}
