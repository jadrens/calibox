use std::collections::BTreeSet;
use std::io::Write;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::Duration;
use tokio::process::Child;

use super::security::{
    evaluate_privileged_core_hash, matches_expected_core_process, parse_linux_proc_stat_starttime,
    strip_linux_deleted_exe_suffix, CorePidRecord, ElevationError, PrivilegedCoreState,
    ProcessIdentity,
};
use super::{is_valid_lan_ipv4, sha256_file_cached, PlatformCapabilities};

pub const PLATFORM_NAME: &str = "linux";
pub const CORE_BINARY_NAME: &str = "calibox-core";

pub const PRIVILEGED_CORE_DIR: &str = "/usr/local/lib/calibox";
pub const PRIVILEGED_CORE_PATH: &str = "/usr/local/lib/calibox/calibox-core";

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

/// Returns true when `binary_path` cannot or should not hold file capabilities in-place:
/// - AppImage FUSE mount (`/tmp/.mount_*` or `$APPIMAGE` set), where `setcap` fails on SquashFS
/// - Non-root-owned file or parent directory (granting `cap_net_admin` inside a user-writable
///   directory allows unprivileged rename/replace; copying to root-owned `/usr/local/lib/calibox`
///   with `0755` prevents tampering).
pub fn needs_privileged_copy(binary_path: &Path) -> bool {
    let path_str = binary_path.to_string_lossy();
    if path_str == PRIVILEGED_CORE_PATH {
        return false;
    }
    if path_str.starts_with("/tmp/.mount_") || std::env::var_os("APPIMAGE").is_some() {
        return true;
    }
    let file_root = std::fs::metadata(binary_path)
        .map(|m| m.uid() == 0 && (m.mode() & 0o022) == 0)
        .unwrap_or(false);
    let dir_root = binary_path
        .parent()
        .and_then(|p| std::fs::metadata(p).ok())
        .map(|m| m.uid() == 0 && (m.mode() & 0o022) == 0)
        .unwrap_or(false);
    !(file_root && dir_root)
}

/// If the resolved sidecar lives in an AppImage or user directory, prefer the root-owned
/// `/usr/local/lib/calibox/calibox-core` copy ONLY when its SHA-256 matches the bundled sidecar.
pub fn post_resolve_core_binary(found: PathBuf) -> PathBuf {
    post_resolve_with_privileged_path(found, Path::new(PRIVILEGED_CORE_PATH))
}

pub fn is_tun_supported() -> bool {
    Path::new("/dev/net/tun").exists()
}

fn is_root_owned_readonly_file(path: &Path) -> bool {
    std::fs::metadata(path)
        .map(|m| m.uid() == 0 && (m.mode() & 0o022) == 0)
        .unwrap_or(false)
}

pub fn post_resolve_with_privileged_path(found: PathBuf, priv_path: &Path) -> PathBuf {
    if found == priv_path || !priv_path.is_file() || !is_root_owned_readonly_file(priv_path) {
        return found;
    }
    if let (Ok(h1), Ok(h2)) = (sha256_file_cached(&found), sha256_file_cached(priv_path)) {
        if h1 == h2 {
            return priv_path.to_path_buf();
        }
    }
    found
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
            privilege_ready: tun_dev_exists,
            service_installed: false,
            capabilities_summary: vec!["root".to_string()],
            hint: if tun_dev_exists {
                "Running with root privileges.".to_string()
            } else {
                "/dev/net/tun is missing on this host.".to_string()
            },
        };
    }

    let priv_copy_path = Path::new(PRIVILEGED_CORE_PATH);
    let priv_copy_secure = priv_copy_path.is_file() && is_root_owned_readonly_file(priv_copy_path);
    let priv_copy_state = if priv_copy_secure && binary_path != priv_copy_path {
        match sha256_file_cached(binary_path) {
            Ok(cur) => evaluate_privileged_core_hash(
                &cur,
                sha256_file_cached(priv_copy_path).ok().as_deref(),
            ),
            Err(_) => PrivilegedCoreState::Missing,
        }
    } else {
        PrivilegedCoreState::Missing
    };

    let effective = if priv_copy_state == PrivilegedCoreState::UpToDate {
        priv_copy_path.to_path_buf()
    } else {
        binary_path.to_path_buf()
    };
    let caps = Command::new("getcap")
        .arg(&effective)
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
        if priv_copy_state == PrivilegedCoreState::Outdated && needs_privileged_copy(&effective) {
            "calibox-core was updated; re-authorize to update the root-protected copy under /usr/local/lib/calibox."
                .to_string()
        } else if needs_privileged_copy(&effective) {
            "Authorize to install a root-protected calibox-core copy under /usr/local/lib/calibox and grant Linux capabilities."
                .to_string()
        } else {
            "Authorize to grant Linux capabilities (CAP_NET_ADMIN, CAP_NET_BIND_SERVICE, CAP_NET_RAW, CAP_BPF, CAP_PERFMON)."
                .to_string()
        }
    } else if !has_bpf {
        "TUN is ready. Re-authorize to also grant CAP_BPF and CAP_PERFMON for eBPF acceleration."
            .to_string()
    } else {
        "Linux TUN and eBPF capabilities are active.".to_string()
    };

    PlatformCapabilities {
        platform: PLATFORM_NAME,
        tun_supported: tun_dev_exists,
        privilege_ready,
        service_installed: false,
        capabilities_summary: caps,
        hint,
    }
}

fn map_pkexec_failure(status: std::process::ExitStatus, stderr: &str) -> ElevationError {
    match status.code() {
        Some(126) => ElevationError::CancelledByUser,
        Some(127) => ElevationError::ElevationLaunchFailed,
        _ => {
            let trimmed = stderr.trim();
            if trimmed.contains("Request dismissed") || trimmed.contains("dismissed") {
                ElevationError::CancelledByUser
            } else {
                ElevationError::LinuxCapabilityFailed(trimmed.to_string())
            }
        }
    }
}

fn install_privileged_copy_and_setcap(binary_path: &Path) -> Result<PathBuf, ElevationError> {
    // Positional args avoid any shell interpolation issues with spaces or special characters.
    let script = r#"
install -d -o root -g root -m 0755 "$2"
tmp="$3.tmp.$$"
trap 'rm -f "$tmp"' EXIT
install -o root -g root -m 0755 "$1" "$tmp"
if ! setcap "$4" "$tmp" 2>/dev/null; then
  setcap "$5" "$tmp"
fi
mv -f "$tmp" "$3"
trap - EXIT
"#;

    let out = Command::new("pkexec")
        .args(["/bin/sh", "-ceu", script, "calibox-elevate"])
        .arg(binary_path)
        .args([
            PRIVILEGED_CORE_DIR,
            PRIVILEGED_CORE_PATH,
            FULL_CAPS,
            BASE_CAPS,
        ])
        .output()
        .map_err(|_| ElevationError::ElevationLaunchFailed)?;

    if !out.status.success() {
        let stderr = String::from_utf8_lossy(&out.stderr);
        return Err(map_pkexec_failure(out.status, &stderr));
    }
    Ok(PathBuf::from(PRIVILEGED_CORE_PATH))
}

pub fn elevate_core_privileges(
    binary_path: &Path,
    _listen_addr: &str,
    _api_secret: &str,
) -> Result<PlatformCapabilities, ElevationError> {
    if !binary_path.is_file() {
        return Err(ElevationError::CoreBinaryMissing);
    }

    if needs_privileged_copy(binary_path) {
        let target = install_privileged_copy_and_setcap(binary_path)?;
        return Ok(check_core_privileges(&target));
    }

    let full_out = Command::new("pkexec")
        .args(["setcap", FULL_CAPS])
        .arg(binary_path)
        .output()
        .map_err(|_| ElevationError::ElevationLaunchFailed)?;

    if !full_out.status.success() {
        let stderr = String::from_utf8_lossy(&full_out.stderr).trim().to_string();
        if full_out.status.code() == Some(126) || full_out.status.code() == Some(127) {
            return Err(map_pkexec_failure(full_out.status, &stderr));
        }
        // Read-only /usr on immutable Linux distros (e.g. Silverblue, SteamOS): fall back to /usr/local/lib/calibox
        if stderr.contains("Read-only file system") || stderr.contains("Operation not supported") {
            let target = install_privileged_copy_and_setcap(binary_path)?;
            return Ok(check_core_privileges(&target));
        }
        if stderr.contains("Invalid argument")
            || stderr.contains("unknown")
            || stderr.contains("cap_bpf")
            || stderr.contains("cap_perfmon")
        {
            let base_out = Command::new("pkexec")
                .args(["setcap", BASE_CAPS])
                .arg(binary_path)
                .output()
                .map_err(|_| ElevationError::ElevationLaunchFailed)?;
            if !base_out.status.success() {
                let err2 = String::from_utf8_lossy(&base_out.stderr);
                return Err(map_pkexec_failure(base_out.status, &err2));
            }
        } else {
            return Err(map_pkexec_failure(full_out.status, &stderr));
        }
    }

    Ok(check_core_privileges(binary_path))
}

/// Ensures `~/.config/autostart/*.desktop` uses `$APPIMAGE` rather than transient `/tmp/.mount_*`
/// when running inside an AppImage.
pub fn fix_appimage_autostart_entry() {
    let Ok(appimage) = std::env::var("APPIMAGE") else {
        return;
    };
    let appimage_trimmed = appimage.trim();
    if appimage_trimmed.is_empty() || !Path::new(appimage_trimmed).is_file() {
        return;
    }
    let Some(cfg_dir) = dirs::config_dir() else {
        return;
    };
    let autostart_dir = cfg_dir.join("autostart");
    for name in ["Calibox.desktop", "calibox-desktop.desktop"] {
        let entry = autostart_dir.join(name);
        let Ok(raw) = std::fs::read_to_string(&entry) else {
            continue;
        };
        if !raw.contains("/tmp/.mount_") {
            continue;
        }
        let quoted = format!("\"{}\"", appimage_trimmed.replace('"', "\\\""));
        let updated: String = raw
            .lines()
            .map(|line| {
                if line.starts_with("Exec=") {
                    format!("Exec={quoted}")
                } else {
                    line.to_string()
                }
            })
            .collect::<Vec<_>>()
            .join("\n")
            + "\n";
        let _ = std::fs::write(&entry, updated);
    }
}

pub fn remove_core_privileges(
    _binary_path: Option<&Path>,
) -> Result<PlatformCapabilities, ElevationError> {
    Err(ElevationError::UnsupportedOperation)
}

pub fn inspect_process_identity(pid: u32) -> Option<ProcessIdentity> {
    if pid == 0 {
        return None;
    }
    let exe_link = std::fs::read_link(format!("/proc/{pid}/exe")).ok()?;
    let raw_exe = exe_link.to_string_lossy();
    let exe_path = strip_linux_deleted_exe_suffix(&raw_exe).to_string();
    let stat_raw = std::fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    let start_ticks = parse_linux_proc_stat_starttime(&stat_raw)?;
    Some(ProcessIdentity {
        exe_path,
        start_ticks,
    })
}

pub async fn stop_process_gracefully(child: &mut Child, pid: u32) {
    let _ = Command::new("kill")
        .args(["-TERM", &pid.to_string()])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();

    if tokio::time::timeout(Duration::from_secs(4), child.wait())
        .await
        .is_err()
    {
        let _ = child.kill().await;
        let _ = child.wait().await;
    }
}

pub fn kill_verified_core_process(record: &CorePidRecord) {
    let Some(live) = inspect_process_identity(record.pid) else {
        return;
    };
    if !matches_expected_core_process(record, &live, false) {
        return;
    }
    let _ = Command::new("kill")
        .args(["-TERM", &record.pid.to_string()])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();

    for _ in 0..8 {
        std::thread::sleep(Duration::from_millis(100));
        match inspect_process_identity(record.pid) {
            None => return,
            Some(ref cur) if !matches_expected_core_process(record, cur, false) => return,
            Some(_) => {}
        }
    }

    if let Some(ref cur) = inspect_process_identity(record.pid) {
        if matches_expected_core_process(record, cur, false) {
            let _ = Command::new("kill")
                .args(["-KILL", &record.pid.to_string()])
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status();
        }
    }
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
            "/usr/local/lib/calibox/calibox-core cap_net_admin,cap_net_bind_service,cap_net_raw,cap_bpf,cap_perfmon=eip",
        );
        assert!(caps.contains(&"cap_net_admin".to_string()));
        assert!(caps.contains(&"cap_bpf".to_string()));
        assert!(caps.contains(&"cap_perfmon".to_string()));
    }

    #[test]
    fn detects_appimage_and_user_writable_paths_for_privileged_copy() {
        assert!(needs_privileged_copy(Path::new(
            "/tmp/.mount_Calibox12345/usr/bin/calibox-core"
        )));
        let tmp_bin = std::env::temp_dir().join("calibox-core-nonroot-test");
        std::fs::write(&tmp_bin, b"elf").unwrap();
        assert!(needs_privileged_copy(&tmp_bin));
        // A non-root-owned privileged candidate is never trusted by post_resolve_with_privileged_path
        let other = std::env::temp_dir().join("calibox-core-priv-nonroot");
        std::fs::write(&other, b"elf").unwrap();
        assert_eq!(
            post_resolve_with_privileged_path(tmp_bin.clone(), &other),
            tmp_bin
        );
        let _ = std::fs::remove_file(&tmp_bin);
        let _ = std::fs::remove_file(&other);
    }

    #[test]
    fn parses_linux_ip_addr_excluding_loopback_and_tun() {
        let sample = "\
1: lo    inet 127.0.0.1/8 scope host lo
2: eth0  inet 192.168.1.42/24 brd 192.168.1.255 scope global eth0
3: utun3 inet 172.17.20.101/24 scope global utun3
4: cb0   inet 172.19.0.1/30 scope global calibox0
5: tun0  inet 198.18.0.1/16 scope global tun0
6: wlan0 inet 10.0.0.9/24 scope global wlan0
";
        let mut set = BTreeSet::new();
        parse_ip_addr_linux(sample, &mut set);
        assert!(set.contains(&Ipv4Addr::new(192, 168, 1, 42)));
        assert!(set.contains(&Ipv4Addr::new(10, 0, 0, 9)));
        assert!(!set.contains(&Ipv4Addr::new(127, 0, 0, 1)));
        assert!(!set.contains(&Ipv4Addr::new(172, 19, 0, 1)));
        assert!(!set.contains(&Ipv4Addr::new(172, 17, 20, 101)));
        assert!(!set.contains(&Ipv4Addr::new(198, 18, 0, 1)));
    }
}
