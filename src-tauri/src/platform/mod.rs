use std::path::{Path, PathBuf};
use tokio::process::Child;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
use linux as os_impl;

#[cfg(target_os = "windows")]
mod windows;
#[cfg(target_os = "windows")]
use windows as os_impl;

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
mod fallback {
    use super::*;

    pub const PLATFORM_NAME: &str = "other";
    pub const CORE_BINARY_NAME: &str = "calibox-core";

    pub fn check_core_privileges(_binary_path: &Path) -> PlatformCapabilities {
        PlatformCapabilities {
            platform: PLATFORM_NAME,
            tun_supported: false,
            privilege_ready: false,
            capabilities_summary: Vec::new(),
            hint: "TUN privilege elevation is currently implemented for Linux (Windows hooks ready)."
                .to_string(),
        }
    }

    pub fn elevate_core_privileges(_binary_path: &Path) -> Result<PlatformCapabilities, String> {
        Err("Privilege elevation is not implemented on this platform yet".to_string())
    }

    pub async fn stop_process_gracefully(child: &mut Child, _pid: u32) {
        let _ = child.kill().await;
    }

    pub fn is_process_alive(_pid: u32) -> bool {
        false
    }

    pub fn kill_pid_gracefully(_pid: u32) {}

    pub fn collect_lan_ips() -> Vec<String> {
        Vec::new()
    }

    pub fn format_proxy_env_command(port: u16) -> String {
        format!(
            "export http_proxy=http://127.0.0.1:{port} https_proxy=http://127.0.0.1:{port} all_proxy=socks5://127.0.0.1:{port}"
        )
    }

    pub fn copy_text_to_clipboard(_text: &str) -> Result<(), String> {
        Err("Clipboard CLI helper not available on this platform".to_string())
    }
}
#[cfg(not(any(target_os = "linux", target_os = "windows")))]
use fallback as os_impl;

pub const PLATFORM_NAME: &str = os_impl::PLATFORM_NAME;
pub const CORE_BINARY_NAME: &str = os_impl::CORE_BINARY_NAME;

#[derive(Debug, Clone)]
pub struct PlatformCapabilities {
    #[allow(dead_code)]
    pub platform: &'static str,
    pub tun_supported: bool,
    pub privilege_ready: bool,
    pub capabilities_summary: Vec<String>,
    pub hint: String,
}

pub fn check_core_privileges(binary_path: &Path) -> PlatformCapabilities {
    os_impl::check_core_privileges(binary_path)
}

pub fn elevate_core_privileges(binary_path: &Path) -> Result<PlatformCapabilities, String> {
    os_impl::elevate_core_privileges(binary_path)
}

pub async fn stop_process_gracefully(child: &mut Child, pid: u32) {
    os_impl::stop_process_gracefully(child, pid).await;
}

pub fn is_process_alive(pid: u32) -> bool {
    os_impl::is_process_alive(pid)
}

pub fn kill_pid_gracefully(pid: u32) {
    os_impl::kill_pid_gracefully(pid);
}

pub fn collect_lan_ips() -> Vec<String> {
    os_impl::collect_lan_ips()
}

pub fn format_proxy_env_command(port: u16) -> String {
    os_impl::format_proxy_env_command(port)
}

pub fn copy_text_to_clipboard(text: &str) -> Result<(), String> {
    os_impl::copy_text_to_clipboard(text)
}

fn host_triple_candidates() -> Vec<String> {
    let arch = std::env::consts::ARCH;
    let os = std::env::consts::OS;
    let ext = if os == "windows" { ".exe" } else { "" };
    let mut names = vec![format!("calibox-core{ext}")];
    match (os, arch) {
        ("linux", "x86_64") => names.push("calibox-core-x86_64-unknown-linux-gnu".to_string()),
        ("linux", "aarch64") => names.push("calibox-core-aarch64-unknown-linux-gnu".to_string()),
        ("windows", "x86_64") => names.push("calibox-core-x86_64-pc-windows-msvc.exe".to_string()),
        ("windows", "aarch64") => names.push("calibox-core-aarch64-pc-windows-msvc.exe".to_string()),
        _ => {}
    }
    names
}

pub fn resolve_core_binary(
    app_exe_dir: Option<&Path>,
    custom_path: Option<&str>,
) -> Result<PathBuf, String> {
    // 1. User-configured explicit binary path
    if let Some(raw) = custom_path.map(str::trim).filter(|s| !s.is_empty()) {
        let p = PathBuf::from(raw);
        if p.is_file() {
            return Ok(p);
        }
        return Err(format!("Configured calibox-core binary not found: {}", raw));
    }

    // 2. Environment variable override
    if let Ok(env_path) = std::env::var("CALIBOX_CORE_PATH") {
        let trimmed = env_path.trim();
        if !trimmed.is_empty() {
            let p = PathBuf::from(trimmed);
            if p.is_file() {
                return Ok(p);
            }
        }
    }

    let names = host_triple_candidates();

    // 3. Sidecar next to executable or in binaries/
    if let Some(dir) = app_exe_dir {
        for name in &names {
            let direct = dir.join(name);
            if direct.is_file() {
                return Ok(direct);
            }
            let in_bin = dir.join("binaries").join(name);
            if in_bin.is_file() {
                return Ok(in_bin);
            }
        }
    }

    // 4. Local repo dev fallback (relative to calibox/desktop and cwd)
    let mut dev_roots = Vec::new();
    if let Ok(cwd) = std::env::current_dir() {
        dev_roots.push(cwd.clone());
        if let Some(p1) = cwd.parent() {
            dev_roots.push(p1.to_path_buf());
            if let Some(p2) = p1.parent() {
                dev_roots.push(p2.to_path_buf());
                if let Some(p3) = p2.parent() {
                    dev_roots.push(p3.to_path_buf());
                }
            }
        }
    }
    if let Ok(manifest_dir) = std::env::var("CARGO_MANIFEST_DIR") {
        let m = PathBuf::from(manifest_dir);
        if let Some(p1) = m.parent().and_then(|p| p.parent()).and_then(|p| p.parent()) {
            dev_roots.push(p1.to_path_buf());
        }
    }

    for root in dev_roots {
        for rel in [
            format!("calibox-core/target/release/{CORE_BINARY_NAME}"),
            format!("calibox-core/target/debug/{CORE_BINARY_NAME}"),
        ] {
            let candidate = root.join(rel);
            if candidate.is_file() {
                return Ok(candidate);
            }
        }
        for name in &names {
            let sidecar = root.join("src-tauri").join("binaries").join(name);
            if sidecar.is_file() {
                return Ok(sidecar);
            }
        }
    }

    // 5. System PATH
    if let Some(path_var) = std::env::var_os("PATH") {
        for entry in std::env::split_paths(&path_var) {
            let candidate = entry.join(CORE_BINARY_NAME);
            if candidate.is_file() {
                return Ok(candidate);
            }
        }
    }

    Err(format!(
        "Could not locate {CORE_BINARY_NAME}. Set core path in Settings, CALIBOX_CORE_PATH, or run scripts/build-sidecar.sh."
    ))
}

pub fn is_valid_lan_ipv4(ip: std::net::Ipv4Addr) -> bool {
    if ip.is_loopback()
        || ip.is_link_local()
        || ip.is_unspecified()
        || ip.is_multicast()
        || ip.is_broadcast()
    {
        return false;
    }
    let octets = ip.octets();
    // Exclude 127.*, 169.254.*, and typical TUN ranges (198.18.*, 172.17.20.*)
    if octets[0] == 127
        || (octets[0] == 169 && octets[1] == 254)
        || (octets[0] == 198 && octets[1] == 18)
        || (octets[0] == 172 && octets[1] == 17 && octets[2] == 20)
    {
        return false;
    }
    ip.is_private()
}
