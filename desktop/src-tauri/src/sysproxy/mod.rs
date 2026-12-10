pub mod pac;

use sysproxy::Sysproxy;
use tauri::{AppHandle, Emitter};

use crate::core::manager::emit_core_status;
use crate::error::{AppError, AppResult};
use crate::state::{AppState, SystemProxyStatus};

fn normalize_bypass_for_os(raw: &str, is_windows: bool) -> String {
    let mut items: Vec<String> = raw
        .split([',', ';'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToOwned::to_owned)
        .collect();

    if is_windows {
        let has_local = items.iter().any(|item| item.eq_ignore_ascii_case("<local>"));
        if !has_local {
            items.push("<local>".to_string());
        }
        items.join(";")
    } else {
        items.retain(|item| !item.eq_ignore_ascii_case("<local>"));
        items.join(",")
    }
}

fn normalize_bypass(raw: &str) -> String {
    normalize_bypass_for_os(raw, cfg!(target_os = "windows"))
}

fn normalize_proxy_mode(raw: &str) -> String {
    if raw.trim().eq_ignore_ascii_case("pac") {
        "pac".to_string()
    } else {
        "manual".to_string()
    }
}

#[cfg(target_os = "linux")]
fn set_os_auto_proxy_blocking(pac_url: Option<&str>) -> AppResult<()> {
    use std::process::Command;

    // GNOME gsettings (best-effort; ignore if not installed)
    match pac_url {
        Some(url) => {
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "mode", "auto"])
                .status();
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "autoconfig-url", url])
                .status();
        }
        None => {
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "autoconfig-url", ""])
                .status();
            let _ = Command::new("gsettings")
                .args(["set", "org.gnome.system.proxy", "mode", "none"])
                .status();
        }
    }

    // KDE kwriteconfig6 / kwriteconfig5 (best-effort)
    for bin in ["kwriteconfig6", "kwriteconfig5"] {
        let probe = match pac_url {
            Some(url) => {
                let s1 = Command::new(bin)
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
                if s1.is_ok() {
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
                    true
                } else {
                    false
                }
            }
            None => {
                let s1 = Command::new(bin)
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
                if s1.is_ok() {
                    let _ = Command::new(bin)
                        .args([
                            "--file",
                            "kioslaverc",
                            "--group",
                            "Proxy Settings",
                            "--key",
                            "Proxy Config Script",
                            "",
                        ])
                        .status();
                    true
                } else {
                    false
                }
            }
        };
        if probe {
            break;
        }
    }

    Ok(())
}

#[cfg(target_os = "macos")]
fn set_os_auto_proxy_blocking(pac_url: Option<&str>) -> AppResult<()> {
    use std::process::Command;

    let out = Command::new("/usr/sbin/networksetup")
        .arg("-listallnetworkservices")
        .output()
        .map_err(|e| AppError::Sysproxy(format!("networksetup failed: {}", e)))?;
    if !out.status.success() {
        return Err(AppError::Sysproxy(
            "networksetup -listallnetworkservices failed".to_string(),
        ));
    }

    let text = String::from_utf8_lossy(&out.stdout);
    for line in text.lines() {
        let service = line.trim();
        if service.is_empty()
            || service.starts_with("An asterisk")
            || service.starts_with('*')
        {
            continue;
        }
        match pac_url {
            Some(url) => {
                let s1 = Command::new("/usr/sbin/networksetup")
                    .args(["-setautoproxyurl", service, url])
                    .status();
                if let Err(e) = s1 {
                    tracing::warn!("Failed to set PAC URL on '{}': {}", service, e);
                }
                let s2 = Command::new("/usr/sbin/networksetup")
                    .args(["-setautoproxystate", service, "on"])
                    .status();
                if let Err(e) = s2 {
                    tracing::warn!("Failed to enable PAC on '{}': {}", service, e);
                }
            }
            None => {
                let _ = Command::new("/usr/sbin/networksetup")
                    .args(["-setautoproxystate", service, "off"])
                    .status();
            }
        }
    }

    Ok(())
}

#[cfg(target_os = "windows")]
fn set_os_auto_proxy_blocking(pac_url: Option<&str>) -> AppResult<()> {
    use std::os::windows::process::CommandExt;
    use std::process::Command;
    const CREATE_NO_WINDOW: u32 = 0x08000000;
    const REG_PATH: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings";

    match pac_url {
        Some(url) => {
            let status = Command::new("reg")
                .args([
                    "add",
                    REG_PATH,
                    "/v",
                    "AutoConfigURL",
                    "/t",
                    "REG_SZ",
                    "/d",
                    url,
                    "/f",
                ])
                .creation_flags(CREATE_NO_WINDOW)
                .status()
                .map_err(|e| AppError::Sysproxy(format!("Failed to run reg add: {}", e)))?;
            if !status.success() {
                return Err(AppError::Sysproxy(
                    "Failed to set AutoConfigURL in registry".to_string(),
                ));
            }
        }
        None => {
            let _ = Command::new("reg")
                .args(["delete", REG_PATH, "/v", "AutoConfigURL", "/f"])
                .creation_flags(CREATE_NO_WINDOW)
                .status();
        }
    }

    Ok(())
}

#[cfg(not(any(target_os = "linux", target_os = "macos", target_os = "windows")))]
fn set_os_auto_proxy_blocking(_pac_url: Option<&str>) -> AppResult<()> {
    Ok(())
}

async fn apply_os_auto_proxy(pac_url: Option<String>) -> AppResult<()> {
    tokio::task::spawn_blocking(move || set_os_auto_proxy_blocking(pac_url.as_deref()))
        .await
        .map_err(|e| AppError::Sysproxy(format!("System auto-proxy task failed: {}", e)))?
}

async fn apply_manual_sysproxy(
    enabled: bool,
    host: String,
    port: u16,
    bypass: String,
) -> AppResult<()> {
    let proxy = Sysproxy {
        enable: enabled,
        host,
        port,
        bypass,
    };
    tokio::task::spawn_blocking(move || proxy.set_system_proxy())
        .await
        .map_err(|e| AppError::Sysproxy(format!("System proxy task failed: {}", e)))?
        .map_err(|e| AppError::Sysproxy(e.to_string()))
}

pub async fn get_system_proxy_status(state: &AppState) -> AppResult<SystemProxyStatus> {
    let (mode, raw_bypass) = {
        let s = state.settings.lock().await;
        (
            normalize_proxy_mode(&s.system_proxy_mode),
            s.system_proxy_bypass.clone(),
        )
    };
    let pac_url = state.system_proxy_pac_url.lock().await.clone();
    let managed = *state.system_proxy_managed.lock().await;

    if mode == "pac" && pac_url.is_some() && managed {
        let port = *state.active_proxy_port.lock().await;
        return Ok(SystemProxyStatus {
            enabled: true,
            host: "127.0.0.1".to_string(),
            port,
            bypass: normalize_bypass(&raw_bypass),
            mode,
            pac_url,
        });
    }

    let p = tokio::task::spawn_blocking(Sysproxy::get_system_proxy)
        .await
        .map_err(|e| AppError::Sysproxy(format!("System proxy task failed: {}", e)))?
        .map_err(|e| AppError::Sysproxy(e.to_string()))?;

    Ok(SystemProxyStatus {
        enabled: p.enable,
        host: p.host,
        port: p.port,
        bypass: p.bypass,
        mode,
        pac_url,
    })
}

async fn apply_enabled_proxy(
    state: &AppState,
    port: u16,
) -> AppResult<SystemProxyStatus> {
    let (mode, raw_bypass, pac_script) = {
        let s = state.settings.lock().await;
        (
            normalize_proxy_mode(&s.system_proxy_mode),
            s.system_proxy_bypass.clone(),
            s.pac_script.clone(),
        )
    };
    let bypass = normalize_bypass(&raw_bypass);
    let host = "127.0.0.1".to_string();

    if mode == "pac" {
        let _ = apply_manual_sysproxy(false, host.clone(), port, bypass.clone()).await;
        let url = pac::serve(pac_script.as_deref(), port).ok_or_else(|| {
            AppError::Sysproxy("Failed to start local PAC HTTP server".to_string())
        })?;
        apply_os_auto_proxy(Some(url.clone())).await?;

        *state.system_proxy_pac_url.lock().await = Some(url.clone());
        *state.system_proxy_managed.lock().await = true;

        Ok(SystemProxyStatus {
            enabled: true,
            host,
            port,
            bypass,
            mode: "pac".to_string(),
            pac_url: Some(url),
        })
    } else {
        if state.system_proxy_pac_url.lock().await.is_some() {
            let _ = apply_os_auto_proxy(None).await;
            *state.system_proxy_pac_url.lock().await = None;
        }
        apply_manual_sysproxy(true, host.clone(), port, bypass.clone()).await?;
        *state.system_proxy_managed.lock().await = true;

        Ok(SystemProxyStatus {
            enabled: true,
            host,
            port,
            bypass,
            mode: "manual".to_string(),
            pac_url: None,
        })
    }
}

pub async fn set_system_proxy(
    app: &AppHandle,
    state: &AppState,
    enabled: bool,
) -> AppResult<SystemProxyStatus> {
    let port = *state.active_proxy_port.lock().await;
    let status = if enabled {
        apply_enabled_proxy(state, port).await?
    } else {
        let (mode, raw_bypass) = {
            let s = state.settings.lock().await;
            (
                normalize_proxy_mode(&s.system_proxy_mode),
                s.system_proxy_bypass.clone(),
            )
        };
        let bypass = normalize_bypass(&raw_bypass);
        let host = "127.0.0.1".to_string();

        let manual_res = apply_manual_sysproxy(false, host.clone(), port, bypass.clone()).await;
        let had_pac = state.system_proxy_pac_url.lock().await.is_some();
        if had_pac || mode == "pac" {
            let _ = apply_os_auto_proxy(None).await;
        }
        manual_res?;

        *state.system_proxy_pac_url.lock().await = None;
        *state.system_proxy_managed.lock().await = false;

        SystemProxyStatus {
            enabled: false,
            host,
            port,
            bypass,
            mode,
            pac_url: None,
        }
    };

    let core_status = {
        let mut core_status = state.core_status.lock().await;
        core_status.system_proxy_enabled = status.enabled;
        core_status.clone()
    };

    let _ = app.emit("system-proxy-changed", status.clone());
    emit_core_status(app, &core_status);
    crate::tray::sync_tray_state(app).await;
    Ok(status)
}

pub async fn sync_system_proxy_port(app: &AppHandle, state: &AppState, new_port: u16) {
    let managed = *state.system_proxy_managed.lock().await;
    if !managed {
        return;
    }

    if let Ok(status) = apply_enabled_proxy(state, new_port).await {
        let _ = app.emit("system-proxy-changed", status);
    }
}

pub async fn cleanup_system_proxy(app: Option<&AppHandle>, state: &AppState) {
    let managed = *state.system_proxy_managed.lock().await;
    let had_pac = state.system_proxy_pac_url.lock().await.is_some();
    if managed || had_pac {
        let port = *state.active_proxy_port.lock().await;
        let (mode, raw_bypass) = {
            let s = state.settings.lock().await;
            (
                normalize_proxy_mode(&s.system_proxy_mode),
                s.system_proxy_bypass.clone(),
            )
        };
        let bypass = normalize_bypass(&raw_bypass);
        let host = "127.0.0.1".to_string();

        let _ = apply_manual_sysproxy(false, host.clone(), port, bypass.clone()).await;
        if had_pac {
            let _ = apply_os_auto_proxy(None).await;
        }

        *state.system_proxy_pac_url.lock().await = None;
        *state.system_proxy_managed.lock().await = false;

        let core_status = {
            let mut core_status = state.core_status.lock().await;
            core_status.system_proxy_enabled = false;
            core_status.clone()
        };

        if let Some(app) = app {
            let _ = app.emit(
                "system-proxy-changed",
                SystemProxyStatus {
                    enabled: false,
                    host,
                    port,
                    bypass,
                    mode,
                    pac_url: None,
                },
            );
            emit_core_status(app, &core_status);
            crate::tray::sync_tray_state(app).await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_bypass_list_per_os() {
        let input = "localhost, 127.0.0.1 ; 10.0.0.0/8, <local>";
        assert_eq!(
            normalize_bypass_for_os(input, false),
            "localhost,127.0.0.1,10.0.0.0/8"
        );
        assert_eq!(
            normalize_bypass_for_os(input, true),
            "localhost;127.0.0.1;10.0.0.0/8;<local>"
        );

        let without_local = "localhost,127.0.0.1";
        assert_eq!(
            normalize_bypass_for_os(without_local, true),
            "localhost;127.0.0.1;<local>"
        );
    }
}
