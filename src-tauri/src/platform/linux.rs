use std::collections::BTreeSet;
use std::io::Write;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::path::Path;
use std::process::{Command, Stdio};
use std::time::Duration;
use tokio::process::Child;

use super::{is_valid_lan_ipv4, PlatformCapabilities};

pub const PLATFORM_NAME: &str = "linux";
pub const CORE_BINARY_NAME: &str = "calibox-core";

const FULL_CAPS: &str = "cap_net_admin,cap_net_bind_service,cap_net_raw,cap_bpf,cap_perfmon=+eip";
const BASE_CAPS: &str = "cap_net_admin,cap_net_bind_service,cap_net_raw=+eip";

const KNOWN_CAPS: &[&str] = &[
    "cap_net_admin",
    "cap_net_bind_service",
    "cap_net_raw",
    "cap_bpf",
    "cap_perfmon",
];

fn is_running_as_root() -> bool {
    std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|content| {
            content.lines().find_map(|line| {
                let rest = line.strip_prefix("Uid:")?;
                rest.split_whitespace().nth(1).map(|euid| euid == "0")
            })
        })
        .unwrap_or(false)
}

pub fn parse_getcap_output(output: &str) -> Vec<String> {
    let lower = output.to_ascii_lowercase();
    KNOWN_CAPS
        .iter()
        .filter(|cap| lower.contains(*cap))
        .map(|cap| (*cap).to_string())
        .collect()
}

pub fn check_core_privileges(binary_path: &Path) -> PlatformCapabilities {
    let tun_dev_exists = Path::new("/dev/net/tun").exists();
    if is_running_as_root() {
        return PlatformCapabilities {
            platform: PLATFORM_NAME,
            tun_supported: tun_dev_exists,
            privilege_ready: true,
            capabilities_summary: vec!["root".to_string()],
            hint: if tun_dev_exists {
                "Running with root privileges.".to_string()
            } else {
                "/dev/net/tun is missing on this host.".to_string()
            },
        };
    }

    let caps = Command::new("getcap")
        .arg(binary_path)
        .output()
        .ok()
        .filter(|o| o.status.success())
        .map(|o| parse_getcap_output(&String::from_utf8_lossy(&o.stdout)))
        .unwrap_or_default();

    let has_net_admin = caps.iter().any(|c| c == "cap_net_admin");
    let has_bpf = caps.iter().any(|c| c == "cap_bpf");
    let privilege_ready = has_net_admin && tun_dev_exists;

    let hint = if !tun_dev_exists {
        "/dev/net/tun is missing; load the tun kernel module before enabling TUN.".to_string()
    } else if !has_net_admin {
        "Click Authorize to grant Linux capabilities (NET_ADMIN, NET_BIND_SERVICE, NET_RAW, BPF, PERFMON) via pkexec."
            .to_string()
    } else if !has_bpf {
        "TUN is ready. Re-authorize to also grant cap_bpf/cap_perfmon for eBPF TCP congestion control."
            .to_string()
    } else {
        "Full TUN and eBPF capabilities are granted.".to_string()
    };

    PlatformCapabilities {
        platform: PLATFORM_NAME,
        tun_supported: tun_dev_exists,
        privilege_ready,
        capabilities_summary: caps,
        hint,
    }
}

pub fn elevate_core_privileges(binary_path: &Path) -> Result<PlatformCapabilities, String> {
    if !binary_path.is_file() {
        return Err(format!(
            "calibox-core binary not found: {}",
            binary_path.display()
        ));
    }

    let full_out = Command::new("pkexec")
        .args(["setcap", FULL_CAPS])
        .arg(binary_path)
        .output()
        .map_err(|e| format!("Failed to invoke pkexec setcap: {e}"))?;

    if !full_out.status.success() {
        let stderr = String::from_utf8_lossy(&full_out.stderr).trim().to_string();
        // Fallback when kernel/libcap does not recognize cap_bpf / cap_perfmon
        if stderr.contains("Invalid argument")
            || stderr.contains("unknown")
            || stderr.contains("cap_bpf")
            || stderr.contains("cap_perfmon")
        {
            let base_out = Command::new("pkexec")
                .args(["setcap", BASE_CAPS])
                .arg(binary_path)
                .output()
                .map_err(|e| format!("Failed to invoke fallback pkexec setcap: {e}"))?;
            if !base_out.status.success() {
                let err2 = String::from_utf8_lossy(&base_out.stderr).trim().to_string();
                return Err(if err2.is_empty() {
                    "Authorization cancelled or failed.".to_string()
                } else {
                    err2
                });
            }
        } else {
            return Err(if stderr.is_empty() {
                "Authorization cancelled or failed.".to_string()
            } else {
                stderr
            });
        }
    }

    Ok(check_core_privileges(binary_path))
}

pub async fn stop_process_gracefully(child: &mut Child, pid: u32) {
    let _ = Command::new("kill")
        .args(["-TERM", &pid.to_string()])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();

    match tokio::time::timeout(Duration::from_secs(4), child.wait()).await {
        Ok(_) => {}
        Err(_) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
        }
    }
}

pub fn is_process_alive(pid: u32) -> bool {
    Path::new(&format!("/proc/{pid}")).exists()
}

pub fn kill_pid_gracefully(pid: u32) {
    let _ = Command::new("kill")
        .args(["-TERM", &pid.to_string()])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
}

pub fn parse_ip_addr_linux(output: &str, set: &mut BTreeSet<Ipv4Addr>) {
    for line in output.lines() {
        let mut tokens = line.split_whitespace();
        while let Some(tok) = tokens.next() {
            if tok == "inet" {
                if let Some(cidr) = tokens.next() {
                    let ip_part = cidr.split('/').next().unwrap_or("");
                    if let Ok(ip) = ip_part.parse::<Ipv4Addr>() {
                        if is_valid_lan_ipv4(ip) {
                            set.insert(ip);
                        }
                    }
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

    if let Ok(out) = Command::new("ip").args(["-4", "-o", "addr"]).output() {
        if out.status.success() {
            parse_ip_addr_linux(&String::from_utf8_lossy(&out.stdout), &mut set);
        }
    }

    set.into_iter().map(|ip| ip.to_string()).collect()
}

pub fn format_proxy_env_command(port: u16) -> String {
    format!(
        "export http_proxy=http://127.0.0.1:{port} https_proxy=http://127.0.0.1:{port} all_proxy=socks5://127.0.0.1:{port}"
    )
}

pub fn copy_text_to_clipboard(text: &str) -> Result<(), String> {
    for (cmd, args) in [
        ("wl-copy", &[][..]),
        ("xclip", &["-selection", "clipboard"][..]),
        ("xsel", &["--clipboard", "--input"][..]),
    ] {
        if let Ok(mut child) = Command::new(cmd)
            .args(args)
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        {
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(text.as_bytes());
            }
            if let Ok(status) = child.wait() {
                if status.success() {
                    return Ok(());
                }
            }
        }
    }
    Err("No clipboard helper found (install wl-copy, xclip, or xsel)".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_getcap_output() {
        let caps = parse_getcap_output(
            "/usr/local/bin/calibox-core cap_net_admin,cap_net_bind_service,cap_net_raw,cap_bpf,cap_perfmon=eip",
        );
        assert!(caps.contains(&"cap_net_admin".to_string()));
        assert!(caps.contains(&"cap_bpf".to_string()));
        assert!(caps.contains(&"cap_perfmon".to_string()));
    }

    #[test]
    fn parses_linux_ip_addr_excluding_loopback_and_tun() {
        let sample = "\
1: lo    inet 127.0.0.1/8 scope host lo
2: eth0  inet 192.168.1.42/24 brd 192.168.1.255 scope global eth0
3: utun3 inet 172.17.20.101/24 scope global utun3
4: tun0  inet 198.18.0.1/16 scope global tun0
5: wlan0 inet 10.0.0.9/24 scope global wlan0
";
        let mut set = BTreeSet::new();
        parse_ip_addr_linux(sample, &mut set);
        assert!(set.contains(&Ipv4Addr::new(192, 168, 1, 42)));
        assert!(set.contains(&Ipv4Addr::new(10, 0, 0, 9)));
        assert!(!set.contains(&Ipv4Addr::new(127, 0, 0, 1)));
        assert!(!set.contains(&Ipv4Addr::new(172, 17, 20, 101)));
        assert!(!set.contains(&Ipv4Addr::new(198, 18, 0, 1)));
    }
}
