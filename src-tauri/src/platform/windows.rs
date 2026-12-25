use std::collections::BTreeSet;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::os::windows::process::CommandExt;
use std::path::Path;
use std::process::Command;
use tokio::process::Child;

use super::{is_valid_lan_ipv4, PlatformCapabilities};

pub const PLATFORM_NAME: &str = "windows";
pub const CORE_BINARY_NAME: &str = "calibox-core.exe";

const CREATE_NO_WINDOW: u32 = 0x08000000;

/// Windows platform adapter — structured hook point for when calibox-core
/// ships native Windows/Wintun support.
pub fn check_core_privileges(binary_path: &Path) -> PlatformCapabilities {
    let wintun_present = binary_path
        .parent()
        .map(|d| d.join("wintun.dll").is_file())
        .unwrap_or(false);

    PlatformCapabilities {
        platform: PLATFORM_NAME,
        tun_supported: wintun_present,
        privilege_ready: false,
        capabilities_summary: if wintun_present {
            vec!["wintun.dll".to_string()]
        } else {
            Vec::new()
        },
        hint: if wintun_present {
            "Run Calibox as Administrator (or install the Windows helper service) to enable TUN."
                .to_string()
        } else {
            "Windows TUN support will be enabled once calibox-core Windows adapter (wintun.dll) is bundled."
                .to_string()
        },
    }
}

pub fn elevate_core_privileges(_binary_path: &Path) -> Result<PlatformCapabilities, String> {
    // Future hook: install/start Windows elevation service or trigger UAC relaunch.
    Err(
        "Windows privilege elevation is not wired up yet. Run as Administrator once calibox-core Windows TUN support is ready."
            .to_string(),
    )
}

pub async fn stop_process_gracefully(child: &mut Child, _pid: u32) {
    // Future hook: send CTRL_BREAK_EVENT before terminating.
    let _ = child.kill().await;
    let _ = child.wait().await;
}

pub fn is_process_alive(pid: u32) -> bool {
    Command::new("tasklist")
        .args(["/FI", &format!("PID eq {pid}"), "/NH"])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).contains(&pid.to_string()))
        .unwrap_or(false)
}

pub fn kill_pid_gracefully(pid: u32) {
    let _ = Command::new("taskkill")
        .args(["/PID", &pid.to_string(), "/F"])
        .creation_flags(CREATE_NO_WINDOW)
        .status();
}

pub fn parse_ipconfig_windows(output: &str, set: &mut BTreeSet<Ipv4Addr>) {
    for line in output.lines() {
        if !line.contains("IPv4") && !line.contains("IP Address") {
            continue;
        }
        if let Some((_, rhs)) = line.split_once(':') {
            let candidate = rhs.trim().trim_end_matches("(Preferred)").trim();
            if let Ok(ip) = candidate.parse::<Ipv4Addr>() {
                if is_valid_lan_ipv4(ip) {
                    set.insert(ip);
                }
            }
        }
    }
}

pub fn collect_lan_ips() -> Vec<String> {
    let mut set = BTreeSet::new();

    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
        if sock.connect("8.8.8.8:80").is_ok() {
            if let Ok(SocketAddr::V4(addr)) = sock.local_addr() {
                if is_valid_lan_ipv4(*addr.ip()) {
                    set.insert(*addr.ip());
                }
            }
        }
    }

    if let Ok(out) = Command::new("ipconfig")
        .creation_flags(CREATE_NO_WINDOW)
        .output()
    {
        if out.status.success() {
            parse_ipconfig_windows(&String::from_utf8_lossy(&out.stdout), &mut set);
        }
    }

    set.into_iter().map(|ip| ip.to_string()).collect()
}

pub fn format_proxy_env_command(port: u16) -> String {
    format!(
        "$env:HTTP_PROXY=\"http://127.0.0.1:{port}\"; $env:HTTPS_PROXY=\"http://127.0.0.1:{port}\"; $env:ALL_PROXY=\"socks5://127.0.0.1:{port}\""
    )
}

pub fn copy_text_to_clipboard(_text: &str) -> Result<(), String> {
    Err("Use frontend clipboard API on Windows".to_string())
}
