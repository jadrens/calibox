pub mod security;

use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::SystemTime;
use tokio::process::Child;

use crate::settings::write_private_file_sync;
use security::{
    matches_expected_core_process, parse_core_pid_record, CorePidRecord, ElevationError,
    ProcessIdentity,
};

#[cfg(target_os = "linux")]
pub mod linux;
#[cfg(target_os = "linux")]
use linux as os_impl;

#[cfg(target_os = "windows")]
pub mod windows;
#[cfg(target_os = "windows")]
use windows as os_impl;

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
mod fallback {
    use super::*;

    pub const PLATFORM_NAME: &str = "other";
    pub const CORE_BINARY_NAME: &str = "calibox-core";

    pub fn post_resolve_core_binary(found: PathBuf) -> PathBuf {
        found
    }

    pub fn is_tun_supported() -> bool {
        false
    }

    pub fn check_core_privileges(_binary_path: &Path) -> PlatformCapabilities {
        PlatformCapabilities {
            platform: PLATFORM_NAME,
            tun_supported: false,
            privilege_ready: false,
            service_installed: false,
            capabilities_summary: Vec::new(),
            hint: "TUN privilege elevation is supported on Linux and Windows.".to_string(),
        }
    }

    pub fn elevate_core_privileges(
        _binary_path: &Path,
        _listen_addr: &str,
        _api_secret: &str,
        _work_dir: &Path,
    ) -> Result<PlatformCapabilities, ElevationError> {
        Err(ElevationError::UnsupportedOperation)
    }

    pub fn remove_core_privileges(
        _binary_path: Option<&Path>,
    ) -> Result<PlatformCapabilities, ElevationError> {
        Err(ElevationError::UnsupportedOperation)
    }

    pub fn inspect_process_identity(_pid: u32) -> Option<ProcessIdentity> {
        None
    }

    pub async fn stop_process_gracefully(child: &mut Child, _pid: u32) {
        let _ = child.kill().await;
    }

    pub fn kill_verified_core_process(_record: &CorePidRecord) {}

    pub fn collect_lan_ips() -> Vec<String> {
        Vec::new()
    }

    pub fn format_proxy_env_command(port: u16) -> String {
        format!(
            "export http_proxy=http://127.0.0.1:{port} https_proxy=http://127.0.0.1:{port} all_proxy=socks5://127.0.0.1:{port}"
        )
    }

    pub fn copy_text_to_clipboard(_text: &str) -> Result<(), String> {
        Err("Clipboard helper not available on this platform".to_string())
    }
}
#[cfg(not(any(target_os = "linux", target_os = "windows")))]
use fallback as os_impl;

pub const PLATFORM_NAME: &str = os_impl::PLATFORM_NAME;
pub const CORE_BINARY_NAME: &str = os_impl::CORE_BINARY_NAME;

#[cfg(target_os = "windows")]
pub const CREATE_NO_WINDOW_FLAG: u32 = 0x0800_0000;

pub fn tar_program() -> Result<PathBuf, String> {
    #[cfg(target_os = "windows")]
    return windows::system32_tool("tar.exe");
    #[cfg(not(target_os = "windows"))]
    Ok(PathBuf::from("tar"))
}

pub fn configure_std_command(cmd: &mut std::process::Command) {
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW_FLAG);
    }
    #[cfg(not(target_os = "windows"))]
    let _ = cmd;
}

pub fn configure_tokio_command(cmd: &mut tokio::process::Command) {
    #[cfg(target_os = "windows")]
    {
        cmd.creation_flags(CREATE_NO_WINDOW_FLAG);
    }
    #[cfg(not(target_os = "windows"))]
    let _ = cmd;
}

pub fn sha256_bytes(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut out = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

pub fn sha256_file(path: &Path) -> Result<String, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("Failed to read file for SHA-256: {e}"))?;
    Ok(sha256_bytes(&bytes))
}

static SHA256_STATUS_CACHE: LazyLock<Mutex<HashMap<PathBuf, (u64, SystemTime, String)>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

pub fn sha256_file_cached(path: &Path) -> Result<String, String> {
    let meta =
        std::fs::metadata(path).map_err(|e| format!("Failed to stat file for SHA-256: {e}"))?;
    let size = meta.len();
    let mtime = meta.modified().ok();

    if let Some(mt) = mtime {
        if let Ok(cache) = SHA256_STATUS_CACHE.lock() {
            if let Some((cached_size, cached_mt, digest)) = cache.get(path) {
                if *cached_size == size && *cached_mt == mt {
                    return Ok(digest.clone());
                }
            }
        }
    }

    let digest = sha256_file(path)?;

    if let Some(mt) = mtime {
        if let Ok(meta_after) = std::fs::metadata(path) {
            if meta_after.len() == size && meta_after.modified().ok() == Some(mt) {
                if let Ok(mut cache) = SHA256_STATUS_CACHE.lock() {
                    if cache.len() >= 64 {
                        cache.clear();
                    }
                    cache.insert(path.to_path_buf(), (size, mt, digest.clone()));
                }
            }
        }
    }

    Ok(digest)
}

pub fn is_tun_supported() -> bool {
    os_impl::is_tun_supported()
}

#[derive(Debug, Clone)]
pub struct PlatformCapabilities {
    #[allow(dead_code)]
    pub platform: &'static str,
    pub tun_supported: bool,
    pub privilege_ready: bool,
    pub service_installed: bool,
    pub capabilities_summary: Vec<String>,
    pub hint: String,
}

pub const RULE_DATABASES: [&str; 4] =
    ["geoip.dat", "geosite.dat", "geoapp.dat", "ASN.mmdb"];

pub fn check_core_privileges(binary_path: &Path) -> PlatformCapabilities {
    os_impl::check_core_privileges(binary_path)
}

pub fn elevate_core_privileges(
    binary_path: &Path,
    listen_addr: &str,
    api_secret: &str,
    work_dir: &Path,
) -> Result<PlatformCapabilities, ElevationError> {
    os_impl::elevate_core_privileges(binary_path, listen_addr, api_secret, work_dir)
}

pub fn remove_core_privileges(
    binary_path: Option<&Path>,
) -> Result<PlatformCapabilities, ElevationError> {
    os_impl::remove_core_privileges(binary_path)
}

pub fn inspect_process_identity(pid: u32) -> Option<ProcessIdentity> {
    os_impl::inspect_process_identity(pid)
}

pub fn write_verified_pid_file(pid_file: &Path, pid: u32) {
    let Some(identity) = inspect_process_identity(pid) else {
        return;
    };
    let record = CorePidRecord {
        pid,
        exe_path: identity.exe_path,
        start_ticks: identity.start_ticks,
    };
    if let Ok(json) = serde_json::to_vec(&record) {
        let _ = write_private_file_sync(pid_file, &json);
    }
}

/// Verifies `pid_file` against the live OS process's executable path and kernel start time
/// before sending any termination signal. If anything does not match, only deletes `pid_file`.
pub fn cleanup_verified_pid_file(pid_file: &Path) {
    if !pid_file.is_file() {
        return;
    }
    if let Ok(raw) = std::fs::read_to_string(pid_file) {
        if let Some(record) = parse_core_pid_record(&raw) {
            os_impl::kill_verified_core_process(&record);
        }
    }
    let _ = std::fs::remove_file(pid_file);
}

pub fn verified_core_pid(pid_file: &Path) -> Option<u32> {
    let record = parse_core_pid_record(&std::fs::read_to_string(pid_file).ok()?)?;
    let live = inspect_process_identity(record.pid)?;
    matches_expected_core_process(&record, &live, cfg!(target_os = "windows")).then_some(record.pid)
}

pub fn is_core_service_running() -> bool {
    #[cfg(target_os = "windows")]
    return windows::is_core_service_running();
    #[cfg(not(target_os = "windows"))]
    false
}

pub fn detached_core_binary(binary: &Path) -> std::io::Result<PathBuf> {
    if !binary.starts_with("/tmp/.mount_")
        && !std::env::var_os("APPDIR").is_some_and(|dir| binary.starts_with(dir))
    {
        return Ok(binary.to_path_buf());
    }
    let copy = crate::state::AppPaths::resolve()
        .data_dir
        .join("run")
        .join(CORE_BINARY_NAME);
    let same = copy.is_file() && sha256_file_cached(&copy).ok() == sha256_file_cached(binary).ok();
    if !same {
        let fresh = copy.with_extension("new");
        std::fs::create_dir_all(copy.parent().unwrap_or(&copy))?;
        std::fs::copy(binary, &fresh)?;
        std::fs::rename(&fresh, &copy)?;
    }
    Ok(copy)
}

#[cfg(target_os = "linux")]
pub fn drop_inherited_files(cmd: &mut tokio::process::Command) {
    unsafe {
        cmd.pre_exec(|| {
            libc::syscall(
                libc::SYS_close_range,
                3u32,
                u32::MAX,
                libc::CLOSE_RANGE_CLOEXEC,
            );
            Ok(())
        });
    }
}

pub async fn stop_process_gracefully(child: &mut Child, pid: u32) {
    os_impl::stop_process_gracefully(child, pid).await;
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
        ("linux", "x86_64") => {
            names.push("calibox-core-x86_64-unknown-linux-gnu".to_string());
            names.push("calibox-core-x86_64-unknown-linux-musl".to_string());
        }
        ("linux", "aarch64") => {
            names.push("calibox-core-aarch64-unknown-linux-gnu".to_string());
            names.push("calibox-core-aarch64-unknown-linux-musl".to_string());
        }
        ("windows", "x86_64") => {
            names.push("calibox-core-x86_64-pc-windows-msvc.exe".to_string());
            names.push("calibox-core-x86_64-pc-windows-gnu.exe".to_string());
        }
        ("windows", "aarch64") => {
            names.push("calibox-core-aarch64-pc-windows-msvc.exe".to_string());
        }
        _ => {}
    }
    names
}

/// The core to run. An authorized copy from an earlier version of the app stays in use until the
/// user accepts the update, because a new copy needs the password again.
pub fn resolve_core_binary(
    app_exe_dir: Option<&Path>,
    custom_path: Option<&str>,
) -> Result<PathBuf, String> {
    let found = find_core_binary(app_exe_dir, custom_path)?;
    #[cfg(target_os = "linux")]
    if custom_path.is_none_or(|p| p.trim().is_empty())
        && std::env::var_os("CALIBOX_CORE_PATH").is_none()
    {
        if let Some(installed) = linux::installed_core(&found) {
            return Ok(installed);
        }
    }
    Ok(os_impl::post_resolve_core_binary(found))
}

pub fn find_core_binary(
    app_exe_dir: Option<&Path>,
    custom_path: Option<&str>,
) -> Result<PathBuf, String> {
    // 1. User-configured explicit binary path
    if let Some(raw) = custom_path.map(str::trim).filter(|s| !s.is_empty()) {
        let p = PathBuf::from(raw);
        if p.is_file() {
            return Ok(p);
        }
        return Err("Configured calibox-core binary path was not found.".to_string());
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

    if let Some(downloaded) = crate::core::release::downloaded_core() {
        return Ok(downloaded);
    }

    let names = host_triple_candidates();

    // 3. Sidecar next to executable or in binaries/
    if let Some(dir) = app_exe_dir {
        #[cfg(target_os = "linux")]
        if let Some(prefix) = dir.parent() {
            let packaged = prefix.join("lib/calibox").join(CORE_BINARY_NAME);
            if packaged.is_file() {
                return Ok(packaged);
            }
        }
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

    // 4. Local workspace dev fallback (relative to cwd)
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

    for root in dev_roots {
        for name in &names {
            let sidecar = root.join("src-tauri").join("binaries").join(name);
            if sidecar.is_file() {
                return Ok(sidecar);
            }
        }
        for rel in [
            format!("calibox-core/target/release/{CORE_BINARY_NAME}"),
            format!("calibox-core/target/debug/{CORE_BINARY_NAME}"),
        ] {
            let candidate = root.join(rel);
            if candidate.is_file() {
                return Ok(candidate);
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

    // 6. On Linux, check if a privileged copy already exists in the data directory
    #[cfg(target_os = "linux")]
    {
        let priv_copy = linux::privileged_core_path();
        if priv_copy.is_file() {
            return Ok(priv_copy);
        }
    }

    Err(format!(
        "Could not locate {CORE_BINARY_NAME}. Configure core binary path in Settings or place {CORE_BINARY_NAME} beside the application."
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
    // Exclude 127.*, 169.254.*, Fake-IP 198.18.0.0/15, and TUN 172.19.0.* / 172.17.20.*
    if octets[0] == 127
        || (octets[0] == 169 && octets[1] == 254)
        || (octets[0] == 198 && (octets[1] == 18 || octets[1] == 19))
        || (octets[0] == 172 && octets[1] == 19 && octets[2] == 0)
        || (octets[0] == 172 && octets[1] == 17 && octets[2] == 20)
    {
        return false;
    }
    ip.is_private()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleanup_verified_pid_file_deletes_mismatched_pid_without_signaling() {
        let self_pid = std::process::id();
        let id = inspect_process_identity(self_pid).expect("current process identity");
        assert!(!id.exe_path.is_empty());
        assert!(id.start_ticks > 0);

        let dir =
            std::env::temp_dir().join(format!("calibox-pid-verify-test-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let pid_file = dir.join("calibox-core.pid");

        // 1. Bare numeric PID file: must NOT signal current process, must delete pid_file
        std::fs::write(&pid_file, format!("{self_pid}\n")).unwrap();
        cleanup_verified_pid_file(&pid_file);
        assert!(!pid_file.exists());

        // 2. Reused PID where live process is NOT calibox-core: must NOT signal, must delete pid_file
        let fake_rec = CorePidRecord {
            pid: self_pid,
            exe_path: "/usr/bin/calibox-core".to_string(),
            start_ticks: id.start_ticks,
        };
        std::fs::write(&pid_file, serde_json::to_vec(&fake_rec).unwrap()).unwrap();
        cleanup_verified_pid_file(&pid_file);
        assert!(!pid_file.exists());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sha256_file_cached_hits_cache_and_invalidates_on_change() {
        let dir =
            std::env::temp_dir().join(format!("calibox-sha-cache-test-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("sample.bin");

        std::fs::write(&file, b"version-one").unwrap();
        let h1_uncached = sha256_file(&file).unwrap();
        let h1_cached_a = sha256_file_cached(&file).unwrap();
        let h1_cached_b = sha256_file_cached(&file).unwrap();
        assert_eq!(h1_cached_a, h1_uncached);
        assert_eq!(h1_cached_b, h1_uncached);

        std::fs::write(&file, b"version-two-different-size").unwrap();
        let h2_uncached = sha256_file(&file).unwrap();
        let h2_cached = sha256_file_cached(&file).unwrap();
        assert_ne!(h1_uncached, h2_uncached);
        assert_eq!(h2_cached, h2_uncached);

        let _ = std::fs::remove_dir_all(&dir);
    }
}
