use std::path::Path;
use tauri::{AppHandle, Emitter};

use crate::core::manager::{emit_core_status, resolve_core_binary};
use crate::error::{AppError, AppResult};
use crate::settings;
use crate::state::{AppState, CoreRunState, TunStatus};

pub fn parse_getcap_has_net_admin(output: &str) -> bool {
    for token in output.split_whitespace() {
        let Some((caps_part, flags_part)) = token
            .split_once('=')
            .or_else(|| token.split_once('+'))
        else {
            continue;
        };

        let has_net_admin = caps_part
            .split(',')
            .any(|cap| cap.trim() == "cap_net_admin");
        if has_net_admin && flags_part.contains('e') && flags_part.contains('p') {
            return true;
        }
    }
    false
}

pub fn build_macos_osascript_command(bin: &Path) -> String {
    let raw = bin.to_string_lossy();
    let posix_quoted = format!("'{}'", raw.replace('\'', "'\\''"));
    let shell_cmd = format!(
        "chown root:wheel {} && chmod u+s {}",
        posix_quoted, posix_quoted
    );
    let escaped = shell_cmd.replace('\\', "\\\\").replace('"', "\\\"");
    format!(
        "do shell script \"{}\" with administrator privileges",
        escaped
    )
}

#[cfg(target_os = "linux")]
fn check_linux_tun_privilege(bin: &Path) -> (bool, String, Option<String>) {
    // Check effective uid == 0
    if let Ok(out) = std::process::Command::new("id").arg("-u").output() {
        if String::from_utf8_lossy(&out.stdout).trim() == "0" {
            return (
                true,
                "capabilities".to_string(),
                Some("Running as root".to_string()),
            );
        }
    }

    // Check file capabilities via getcap (try common sbin paths too)
    let canonical_bin = std::fs::canonicalize(bin).unwrap_or_else(|_| bin.to_path_buf());
    for getcap_cmd in ["getcap", "/usr/sbin/getcap", "/sbin/getcap"] {
        if let Ok(out) = std::process::Command::new(getcap_cmd)
            .arg(&canonical_bin)
            .output()
        {
            let text = String::from_utf8_lossy(&out.stdout);
            if parse_getcap_has_net_admin(&text) {
                return (
                    true,
                    "capabilities".to_string(),
                    Some("cap_net_admin granted on binary".to_string()),
                );
            }
        }
    }

    (
        false,
        "pkexec".to_string(),
        Some("Requires cap_net_admin (setcap via pkexec) for rootless TUN".to_string()),
    )
}

#[cfg(target_os = "windows")]
fn check_windows_tun_privilege(_bin: &Path) -> (bool, String, Option<String>) {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x08000000;

    let elevated = std::process::Command::new("net")
        .arg("session")
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false);
    let detail = if elevated {
        Some("Running with Administrator privileges".to_string())
    } else {
        Some("Administrator privileges (UAC) required for TUN".to_string())
    };
    (elevated, "uac".to_string(), detail)
}

#[cfg(target_os = "macos")]
fn check_macos_tun_privilege(bin: &Path) -> (bool, String, Option<String>) {
    use std::os::unix::fs::MetadataExt;

    let has_suid_root = std::fs::metadata(bin)
        .map(|m| m.uid() == 0 && (m.mode() & 0o4000) != 0)
        .unwrap_or(false);

    if has_suid_root {
        return (
            true,
            "osascript".to_string(),
            Some("Core binary has root setuid permission".to_string()),
        );
    }

    let is_root = std::process::Command::new("id")
        .arg("-u")
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).trim() == "0")
        .unwrap_or(false);
    let detail = if is_root {
        Some("Running as root".to_string())
    } else {
        Some("Administrator prompt (osascript) required for utun".to_string())
    };
    (is_root, "osascript".to_string(), detail)
}

pub async fn get_tun_status(state: &AppState) -> TunStatus {
    let settings = state.settings.lock().await.clone();
    let core_tun = state.core_status.lock().await.tun_enabled;
    let bin = resolve_core_binary(settings.core_binary_override.as_deref()).ok();

    let (elevated, method, detail) = match bin.clone() {
        Some(b) => {
            tokio::task::spawn_blocking(move || {
                #[cfg(target_os = "linux")]
                {
                    check_linux_tun_privilege(&b)
                }
                #[cfg(target_os = "windows")]
                {
                    check_windows_tun_privilege(&b)
                }
                #[cfg(target_os = "macos")]
                {
                    check_macos_tun_privilege(&b)
                }
                #[cfg(not(any(target_os = "linux", target_os = "windows", target_os = "macos")))]
                {
                    let _ = b;
                    (false, "none".to_string(), Some("Unsupported OS".to_string()))
                }
            })
            .await
            .unwrap_or_else(|e| {
                (
                    false,
                    "none".to_string(),
                    Some(format!("Privilege check failed: {}", e)),
                )
            })
        }
        None => (
            false,
            "none".to_string(),
            Some("Mihomo core binary not found".to_string()),
        ),
    };

    TunStatus {
        enabled: settings.tun_enabled.unwrap_or(core_tun),
        elevated,
        available: bin.is_some(),
        method,
        detail,
    }
}

pub async fn prepare_tun_privilege(app: &AppHandle, state: &AppState) -> AppResult<TunStatus> {
    let settings = state.settings.lock().await.clone();
    let bin = resolve_core_binary(settings.core_binary_override.as_deref())?;

    #[cfg(target_os = "linux")]
    {
        let canonical_bin = std::fs::canonicalize(&bin).unwrap_or_else(|_| bin.clone());
        let status = tokio::process::Command::new("pkexec")
            .arg("setcap")
            .arg("cap_net_admin,cap_net_bind_service=+eip")
            .arg(&canonical_bin)
            .status()
            .await?;
        if !status.success() {
            return Err(AppError::Tun(
                "pkexec setcap failed or was cancelled".to_string(),
            ));
        }
    }

    #[cfg(target_os = "macos")]
    {
        let cmd = build_macos_osascript_command(&bin);
        let status = tokio::process::Command::new("osascript")
            .arg("-e")
            .arg(cmd)
            .status()
            .await?;
        if !status.success() {
            return Err(AppError::Tun(
                "macOS administrator authorization failed or was cancelled".to_string(),
            ));
        }
    }

    #[cfg(target_os = "windows")]
    {
        let _ = (app, bin);
        Err(AppError::Tun(
            "Please restart Calibox as Administrator to enable TUN mode on Windows"
                .to_string(),
        ))
    }

    #[cfg(not(target_os = "windows"))]
    {
        let tun_status = get_tun_status(state).await;
        let _ = app.emit("tun-status-changed", tun_status.clone());
        Ok(tun_status)
    }
}

pub async fn set_tun_enabled(
    app: &AppHandle,
    state: &AppState,
    enabled: bool,
) -> AppResult<TunStatus> {
    {
        let mut guard = state.settings.lock().await;
        guard.tun_enabled = Some(enabled);
        settings::save_settings(&state.paths, &guard)?;
    }

    let is_running = matches!(state.core_status.lock().await.state, CoreRunState::Running);
    if is_running {
        crate::core::manager::reload_core_config(app, state).await?;
    } else {
        let mut core_status = state.core_status.lock().await;
        core_status.tun_enabled = enabled;
        emit_core_status(app, &core_status);
        crate::tray::sync_tray_state(app).await;
    }

    let tun_status = get_tun_status(state).await;
    let _ = app.emit("tun-status-changed", tun_status.clone());
    Ok(tun_status)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_getcap_net_admin_effective_variants() {
        assert!(parse_getcap_has_net_admin(
            "/usr/bin/mihomo cap_net_admin,cap_net_bind_service=eip"
        ));
        assert!(parse_getcap_has_net_admin("/usr/bin/mihomo cap_net_admin=ep"));
        assert!(parse_getcap_has_net_admin("/usr/bin/mihomo = cap_net_admin+ep"));
        assert!(parse_getcap_has_net_admin(
            "/usr/bin/mihomo cap_net_admin+eip"
        ));

        // Missing effective ('e') or permitted ('p')
        assert!(!parse_getcap_has_net_admin("/usr/bin/mihomo cap_net_admin=ip"));
        assert!(!parse_getcap_has_net_admin("/usr/bin/mihomo cap_net_admin=p"));
        assert!(!parse_getcap_has_net_admin("/usr/bin/mihomo cap_net_admin=ei"));
        assert!(!parse_getcap_has_net_admin(
            "/usr/bin/mihomo cap_net_bind_service=eip"
        ));
        assert!(!parse_getcap_has_net_admin(
            "/usr/bin/mihomo cap_net_admin=p cap_net_raw=ep"
        ));
        assert!(!parse_getcap_has_net_admin(""));
    }

    #[test]
    fn builds_macos_osascript_command_with_escaping() {
        let simple = Path::new("/Applications/Calibox.app/Contents/MacOS/mihomo");
        assert_eq!(
            build_macos_osascript_command(simple),
            "do shell script \"chown root:wheel '/Applications/Calibox.app/Contents/MacOS/mihomo' && chmod u+s '/Applications/Calibox.app/Contents/MacOS/mihomo'\" with administrator privileges"
        );

        let tricky = Path::new("/tmp/bob's \"dir\"\\bin/mihomo");
        let cmd = build_macos_osascript_command(tricky);
        assert_eq!(
            cmd,
            "do shell script \"chown root:wheel '/tmp/bob'\\\\''s \\\"dir\\\"\\\\bin/mihomo' && chmod u+s '/tmp/bob'\\\\''s \\\"dir\\\"\\\\bin/mihomo'\" with administrator privileges"
        );
    }
}
