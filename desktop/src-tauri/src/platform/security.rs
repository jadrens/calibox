#![cfg_attr(not(target_os = "windows"), allow(dead_code))]

use serde::{Deserialize, Serialize};
use std::net::SocketAddr;

pub const WINDOWS_DEDICATED_SERVICE_DIR_NAME: &str = "Calibox Service";
pub const WINDOWS_SERVICE_DATA_SUBDIR_NAME: &str = "service-data";

pub const WINTUN_ZIP_SHA256: &str =
    "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51";
#[cfg(not(target_arch = "aarch64"))]
pub const WINTUN_ARCH: &str = "amd64";
#[cfg(not(target_arch = "aarch64"))]
pub const WINTUN_DLL_SHA256: &str =
    "e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce";
#[cfg(target_arch = "aarch64")]
pub const WINTUN_ARCH: &str = "arm64";
#[cfg(target_arch = "aarch64")]
pub const WINTUN_DLL_SHA256: &str =
    "f7ba89005544be9d85231a9e0d5f23b2d15b3311667e2dad0debd344918a3f80";
pub const WINDIVERT_DLL_AMD64_SHA256: &str =
    "c1e060ee19444a259b2162f8af0f3fe8c4428a1c6f694dce20de194ac8d7d9a2";
pub const WINDIVERT64_SYS_AMD64_SHA256: &str =
    "8da085332782708d8767bcace5327a6ec7283c17cfb85e40b03cd2323a90ddc2";

const TRUSTED_INSTALLER_SID: &str =
    "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464";

// File/directory write, append, EA-write, delete-child, attr-write, DELETE, WRITE_DAC, WRITE_OWNER, GENERIC_ALL, GENERIC_WRITE
const FILE_FORBIDDEN_WRITE_MASK: u32 = 0x0000_0002
    | 0x0000_0004
    | 0x0000_0010
    | 0x0000_0040
    | 0x0000_0100
    | 0x0001_0000
    | 0x0004_0000
    | 0x0008_0000
    | 0x1000_0000
    | 0x4000_0000;

// Service CHANGE_CONFIG (0x2), DELETE (0x10000), WRITE_DAC (0x40000), WRITE_OWNER (0x80000), GENERIC_ALL, GENERIC_WRITE
const SERVICE_FORBIDDEN_ADMIN_MASK: u32 =
    0x0000_0002 | 0x0001_0000 | 0x0004_0000 | 0x0008_0000 | 0x1000_0000 | 0x4000_0000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum ElevationExitCode {
    InvalidArguments = 10,
    ReparsePointRejected = 11,
    SystemPathUnavailable = 12,
    DirectoryPermissionFailed = 13,
    FileCopyFailed = 14,
    HashMismatch = 15,
    ConfigWriteFailed = 16,
    ServiceControlFailed = 17,
    ServiceDaclFailed = 18,
    DirectoryCleanupFailed = 19,
}

impl ElevationExitCode {
    pub const fn as_exit_code(self) -> i32 {
        self as i32
    }

    pub const fn from_exit_code(code: u32) -> Option<Self> {
        match code {
            10 => Some(Self::InvalidArguments),
            11 => Some(Self::ReparsePointRejected),
            12 => Some(Self::SystemPathUnavailable),
            13 => Some(Self::DirectoryPermissionFailed),
            14 => Some(Self::FileCopyFailed),
            15 => Some(Self::HashMismatch),
            16 => Some(Self::ConfigWriteFailed),
            17 => Some(Self::ServiceControlFailed),
            18 => Some(Self::ServiceDaclFailed),
            19 => Some(Self::DirectoryCleanupFailed),
            _ => None,
        }
    }

    pub const fn localized_message(self, is_zh: bool) -> &'static str {
        match (self, is_zh) {
            (Self::InvalidArguments, true) => {
                "提权参数校验未通过（控制监听地址必须为本地回环地址且密钥字符必须合法）。"
            }
            (Self::InvalidArguments, false) => {
                "Elevation parameter validation failed (controller address must be loopback and secret must be valid)."
            }
            (Self::ReparsePointRejected, true) => {
                "检测到符号链接或目录联接点（Junction），为防止路径劫持已中止操作。"
            }
            (Self::ReparsePointRejected, false) => {
                "A symbolic link or directory junction was detected; operation aborted for security."
            }
            (Self::SystemPathUnavailable, true) => {
                "无法定位系统 Program Files 或 System32 目录。"
            }
            (Self::SystemPathUnavailable, false) => {
                "Could not resolve the system Program Files or System32 directory."
            }
            (Self::DirectoryPermissionFailed, true) => {
                "设置或核验受保护服务目录的管理员专属权限失败，已中止安装并回滚。"
            }
            (Self::DirectoryPermissionFailed, false) => {
                "Failed to apply or verify Administrator-only permissions on the protected service directory; setup was rolled back."
            }
            (Self::FileCopyFailed, true) => {
                "复制内核或驱动文件到受保护目录失败，请确认相关文件未被占用。"
            }
            (Self::FileCopyFailed, false) => {
                "Failed to copy core or driver files into the protected service directory (check if files are in use)."
            }
            (Self::HashMismatch, true) => {
                "受保护目录中的内核或驱动文件 SHA-256 哈希核验未通过，已拒绝注册服务并清理。"
            }
            (Self::HashMismatch, false) => {
                "SHA-256 integrity verification failed for core or driver files in the protected directory; setup aborted."
            }
            (Self::ConfigWriteFailed, true) => "写入后台服务初始配置文件失败。",
            (Self::ConfigWriteFailed, false) => {
                "Failed to write the background service bootstrap configuration."
            }
            (Self::ServiceControlFailed, true) => {
                "Windows 服务控制管理器操作失败，无法注册、更新或移除后台服务。"
            }
            (Self::ServiceControlFailed, false) => {
                "Windows Service Control Manager operation failed while registering, updating, or removing the service."
            }
            (Self::ServiceDaclFailed, true) => {
                "配置或核验后台服务访问控制权限失败，已回滚服务注册。"
            }
            (Self::ServiceDaclFailed, false) => {
                "Failed to configure or verify Windows service access permissions (DACL); registration rolled back."
            }
            (Self::DirectoryCleanupFailed, true) => {
                "后台服务已注销，但清理受保护服务目录失败（可能有文件仍被占用，重启后可重试）。"
            }
            (Self::DirectoryCleanupFailed, false) => {
                "Background service was unregistered, but removing the protected service directory failed (a file may still be in use)."
            }
        }
    }
}

#[allow(dead_code)]
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ElevationError {
    CancelledByUser,
    ElevationLaunchFailed,
    CoreBinaryMissing,
    WintunPrepareFailed,
    BootstrapPrepareFailed,
    UnsupportedOperation,
    LinuxCapabilityFailed(String),
    ExitCode(ElevationExitCode),
    UnexpectedExitCode(u32),
}

impl ElevationError {
    pub fn localized_message(&self, is_zh: bool) -> String {
        match self {
            Self::CancelledByUser => {
                if is_zh {
                    "您取消了管理员授权，未对系统权限或后台服务做任何更改。".to_string()
                } else {
                    "Administrator authorization was declined; no changes were made.".to_string()
                }
            }
            Self::ElevationLaunchFailed => {
                if is_zh {
                    "无法启动管理员授权弹窗，请检查系统提权组件（Windows UAC 或 Linux Polkit / pkexec）是否可用。"
                        .to_string()
                } else {
                    "Failed to launch the administrator authorization prompt (check Windows UAC or Linux Polkit / pkexec)."
                        .to_string()
                }
            }
            Self::CoreBinaryMissing => {
                if is_zh {
                    "未找到内核可执行文件，请检查安装包是否完整。".to_string()
                } else {
                    "Core executable file was not found; check that the installation is intact."
                        .to_string()
                }
            }
            Self::WintunPrepareFailed => {
                if is_zh {
                    "准备或校验官方 Wintun 0.14.1 驱动失败，请检查网络连接或安装包驱动文件。"
                        .to_string()
                } else {
                    "Failed to download or verify the official Wintun 0.14.1 driver; check network connectivity or bundled driver files."
                        .to_string()
                }
            }
            Self::BootstrapPrepareFailed => {
                if is_zh {
                    "准备提权引导参数失败（无法读取当前用户 SID 或创建临时引导文件）。".to_string()
                } else {
                    "Failed to prepare elevation bootstrap parameters (could not query user SID or create temporary bootstrap file)."
                        .to_string()
                }
            }
            Self::UnsupportedOperation => {
                if is_zh {
                    "当前系统平台不支持此项提权或后台服务操作。".to_string()
                } else {
                    "This privilege or background service operation is not supported on the current platform."
                        .to_string()
                }
            }
            Self::LinuxCapabilityFailed(detail) => {
                if is_zh {
                    if detail.is_empty() {
                        "授予 Linux 网络能力失败。".to_string()
                    } else {
                        format!("授予 Linux 网络能力失败：{detail}")
                    }
                } else if detail.is_empty() {
                    "Failed to grant Linux network capabilities.".to_string()
                } else {
                    format!("Failed to grant Linux network capabilities: {detail}")
                }
            }
            Self::ExitCode(code) => code.localized_message(is_zh).to_string(),
            Self::UnexpectedExitCode(raw) => {
                if is_zh {
                    format!("提权子进程异常退出（退出码 {raw}）。")
                } else {
                    format!("Elevated helper process exited unexpectedly (exit code {raw}).")
                }
            }
        }
    }
}

pub fn classify_reparse_or(err_detail: &str, fallback: ElevationExitCode) -> ElevationExitCode {
    if err_detail.to_ascii_lowercase().contains("reparse point") {
        ElevationExitCode::ReparsePointRejected
    } else {
        fallback
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PrivilegedCoreState {
    Missing,
    UpToDate,
    Outdated,
}

pub fn evaluate_privileged_core_hash(
    current_core_sha256: &str,
    privileged_core_sha256: Option<&str>,
) -> PrivilegedCoreState {
    match privileged_core_sha256 {
        None => PrivilegedCoreState::Missing,
        Some(priv_hash) if priv_hash.eq_ignore_ascii_case(current_core_sha256) => {
            PrivilegedCoreState::UpToDate
        }
        Some(_) => PrivilegedCoreState::Outdated,
    }
}

pub fn validate_loopback_listen_addr(addr: &str) -> Result<SocketAddr, String> {
    if addr.is_empty() || addr.trim() != addr {
        return Err(
            "Controller listen_addr must not be empty or padded with whitespace".to_string(),
        );
    }
    let parsed: SocketAddr = addr.parse().map_err(|_| {
        "Controller listen_addr must be an explicit IP:port socket address".to_string()
    })?;
    if !parsed.ip().is_loopback() {
        return Err(
            "Controller listen_addr IP must be a loopback address (127.0.0.0/8 or ::1)".to_string(),
        );
    }
    if parsed.port() == 0 {
        return Err("Controller listen_addr port must be non-zero".to_string());
    }
    Ok(parsed)
}

pub fn validate_api_secret_token(secret: &str) -> Result<&str, String> {
    if secret.is_empty() {
        return Err("Controller API secret must not be empty".to_string());
    }
    if secret.len() > 256 {
        return Err("Controller API secret exceeds maximum length (256)".to_string());
    }
    if !secret
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
    {
        return Err(
            "Controller API secret contains invalid characters; only hexadecimal or base64url characters are permitted"
                .to_string(),
        );
    }
    Ok(secret)
}

pub fn validate_windows_sid(sid: &str) -> Result<&str, String> {
    if sid.len() > 128 || !sid.starts_with("S-1-5-") {
        return Err("Invalid Windows user SID prefix".to_string());
    }
    let parts: Vec<&str> = sid.split('-').collect();
    if parts.len() < 4 || parts[0] != "S" {
        return Err("Malformed Windows user SID structure".to_string());
    }
    for part in &parts[1..] {
        if part.is_empty() || !part.chars().all(|c| c.is_ascii_digit()) {
            return Err("Invalid non-numeric subauthority in Windows SID".to_string());
        }
    }
    Ok(sid)
}

pub fn validate_sha256_hex(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.len() != 64 || !trimmed.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err("Expected a 64-character hexadecimal SHA-256 digest".to_string());
    }
    Ok(trimmed.to_ascii_lowercase())
}

pub fn normalize_windows_path_str(raw: &str) -> Option<String> {
    if raw.is_empty() || raw.chars().any(|c| c.is_control()) {
        return None;
    }
    let mut s = raw.trim().replace('/', "\\");
    if let Some(stripped) = s.strip_prefix(r"\\?\") {
        s = stripped.to_string();
    }
    let bytes = s.as_bytes();
    if bytes.len() < 3 || !bytes[0].is_ascii_alphabetic() || bytes[1] != b':' || bytes[2] != b'\\' {
        return None;
    }
    let drive = (bytes[0] as char).to_ascii_lowercase();
    let rest = &s[3..];
    let mut segments = Vec::new();
    for seg in rest.split('\\') {
        if seg.is_empty() {
            continue;
        }
        if seg == "." || seg == ".." {
            return None;
        }
        segments.push(seg.to_ascii_lowercase());
    }
    if segments.is_empty() {
        Some(format!("{drive}:\\"))
    } else {
        Some(format!("{drive}:\\{}", segments.join("\\")))
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WindowsServiceDirPlan {
    pub use_existing_install_dir: bool,
    pub is_dedicated_service_dir: bool,
}

/// Determines whether `source_core_dir` is already an installed subfolder directly inside
/// `Program Files` (e.g. `C:\Program Files\Calibox`), or whether elevated setup must copy
/// files into `<ProgramFiles>\Calibox Service` without touching `source_core_dir`.
pub fn plan_windows_service_dir_str(
    program_files: &str,
    source_core_dir: &str,
) -> Result<WindowsServiceDirPlan, String> {
    let pf = normalize_windows_path_str(program_files)
        .ok_or_else(|| "Invalid Program Files path".to_string())?;
    if pf.len() <= 3 {
        return Err("Program Files path must not be a bare drive root".to_string());
    }
    let Some(src) = normalize_windows_path_str(source_core_dir) else {
        return Ok(WindowsServiceDirPlan {
            use_existing_install_dir: false,
            is_dedicated_service_dir: true,
        });
    };

    let prefix = format!("{pf}\\");
    if let Some(child_rel) = src.strip_prefix(&prefix) {
        if !child_rel.is_empty() && !child_rel.contains('\\') {
            let is_dedicated = child_rel.eq_ignore_ascii_case(WINDOWS_DEDICATED_SERVICE_DIR_NAME);
            return Ok(WindowsServiceDirPlan {
                use_existing_install_dir: true,
                is_dedicated_service_dir: is_dedicated,
            });
        }
    }

    Ok(WindowsServiceDirPlan {
        use_existing_install_dir: false,
        is_dedicated_service_dir: true,
    })
}

pub fn is_allowed_dedicated_service_removal_path_str(program_files: &str, candidate: &str) -> bool {
    let Some(pf) = normalize_windows_path_str(program_files) else {
        return false;
    };
    if pf.len() <= 3 {
        return false;
    }
    let Some(cand) = normalize_windows_path_str(candidate) else {
        return false;
    };
    let expected = format!(
        "{pf}\\{}",
        WINDOWS_DEDICATED_SERVICE_DIR_NAME.to_ascii_lowercase()
    );
    cand == expected
}

pub fn is_allowed_install_service_data_removal_path_str(
    program_files: &str,
    candidate: &str,
) -> bool {
    let Some(pf) = normalize_windows_path_str(program_files) else {
        return false;
    };
    if pf.len() <= 3 {
        return false;
    }
    let Some(cand) = normalize_windows_path_str(candidate) else {
        return false;
    };
    let prefix = format!("{pf}\\");
    let Some(rel) = cand.strip_prefix(&prefix) else {
        return false;
    };
    let parts: Vec<&str> = rel.split('\\').collect();
    parts.len() == 2
        && !parts[0].is_empty()
        && parts[1] == WINDOWS_SERVICE_DATA_SUBDIR_NAME.to_ascii_lowercase()
}

pub fn extract_exe_from_windows_service_command(cmd_line: &str) -> Option<String> {
    let trimmed = cmd_line.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Some(rest) = trimmed.strip_prefix('"') {
        let end = rest.find('"')?;
        let exe = rest[..end].trim();
        return (!exe.is_empty()).then(|| exe.to_string());
    }
    let token = trimmed.split_whitespace().next()?;
    (!token.is_empty()).then(|| token.to_string())
}

fn split_sddl_sections(sddl: &str) -> Option<(String, String, Vec<String>)> {
    let trimmed = sddl.trim();
    if trimmed.is_empty() {
        return None;
    }

    // Locate O: and D: top-level markers outside parentheses
    let mut owner_pos = None;
    let mut group_pos = None;
    let mut dacl_pos = None;
    let mut sacl_pos = None;
    let bytes = trimmed.as_bytes();
    let mut depth = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        match bytes[i] {
            b'(' => depth += 1,
            b')' => depth = depth.saturating_sub(1),
            b':' if depth == 0 && i > 0 => match bytes[i - 1] {
                b'O' if owner_pos.is_none() => owner_pos = Some(i - 1),
                b'G' if group_pos.is_none() => group_pos = Some(i - 1),
                b'D' if dacl_pos.is_none() => dacl_pos = Some(i - 1),
                b'S' if sacl_pos.is_none() => sacl_pos = Some(i - 1),
                _ => return None,
            },
            _ => {}
        }
        i += 1;
    }
    if depth != 0 {
        return None;
    }

    let section_end = |start: usize| -> usize {
        [owner_pos, group_pos, dacl_pos, sacl_pos]
            .into_iter()
            .flatten()
            .filter(|&p| p > start)
            .min()
            .unwrap_or(trimmed.len())
    };

    let owner = if let Some(op) = owner_pos {
        trimmed[op + 2..section_end(op)].trim().to_string()
    } else {
        String::new()
    };

    let dp = dacl_pos?;
    let dacl_section = trimmed[dp + 2..section_end(dp)].trim();
    let first_paren = dacl_section.find('(')?;
    let dacl_flags = dacl_section[..first_paren].trim().to_string();
    let aces_str = &dacl_section[first_paren..];

    let mut aces = Vec::new();
    let mut cur_start = None;
    for (idx, ch) in aces_str.char_indices() {
        match ch {
            '(' => {
                if cur_start.is_some() {
                    return None;
                }
                cur_start = Some(idx + 1);
            }
            ')' => {
                let s = cur_start.take()?;
                aces.push(aces_str[s..idx].to_string());
            }
            _ => {
                if cur_start.is_none() && !ch.is_whitespace() {
                    return None;
                }
            }
        }
    }
    if cur_start.is_some() || aces.is_empty() {
        return None;
    }

    Some((owner, dacl_flags, aces))
}

fn is_admin_or_system_sid(sid: &str, allow_trusted_installer: bool) -> bool {
    if matches!(
        sid.to_ascii_uppercase().as_str(),
        "BA" | "SY" | "S-1-5-32-544" | "S-1-5-18"
    ) {
        return true;
    }
    allow_trusted_installer && sid.eq_ignore_ascii_case(TRUSTED_INSTALLER_SID)
}

fn is_allowed_readonly_group_sid(sid: &str) -> bool {
    matches!(
        sid.to_ascii_uppercase().as_str(),
        "BU" | "S-1-5-32-545"
            | "IU"
            | "S-1-5-4"
            | "AU"
            | "S-1-5-11"
            | "AC"
            | "S-1-15-2-1"
            | "S-1-15-2-2"
    )
}

fn file_ace_rights_has_any_write(rights: &str) -> bool {
    let trimmed = rights.trim();
    if trimmed.is_empty() {
        return true;
    }
    if let Some(hex) = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
    {
        let Ok(mask) = u32::from_str_radix(hex, 16) else {
            return true;
        };
        return (mask & FILE_FORBIDDEN_WRITE_MASK) != 0;
    }
    if trimmed.len() % 2 != 0 {
        return true;
    }
    for chunk in trimmed.as_bytes().chunks(2) {
        let tok = std::str::from_utf8(chunk)
            .unwrap_or("")
            .to_ascii_uppercase();
        let is_read_exec_only = matches!(
            tok.as_str(),
            "GR" | "GX"
                | "FR"
                | "FX"
                | "KR"
                | "KX"
                | "NR"
                | "NX"
                | "RC"
                | "CC"
                | "LC"
                | "SW"
                | "RP"
                | "LO"
                | "CR"
        );
        if !is_read_exec_only {
            return true;
        }
    }
    false
}

/// Verifies a Windows directory security descriptor (in SDDL form read back from OS) ensures
/// standard/unprivileged users have zero write, modify, delete, or take-ownership permissions.
pub fn verify_protected_dir_sddl(
    sddl: &str,
    require_protected_and_ba_owner: bool,
    allow_users_read_exec: bool,
) -> Result<(), String> {
    let (owner, dacl_flags, aces) = split_sddl_sections(sddl)
        .ok_or_else(|| "Failed to parse directory security descriptor SDDL".to_string())?;

    if require_protected_and_ba_owner {
        if !matches!(owner.to_ascii_uppercase().as_str(), "BA" | "S-1-5-32-544") {
            return Err(format!(
                "Protected directory owner must be Administrators (BA), got '{owner}'"
            ));
        }
        if !dacl_flags.to_ascii_uppercase().contains('P') {
            return Err("Protected directory DACL must block inheritance (flag P)".to_string());
        }
    } else if !is_admin_or_system_sid(&owner, true) {
        return Err(format!(
            "Install directory under Program Files is owned by untrusted SID '{owner}'"
        ));
    }

    let mut has_admin_allow = false;
    for ace in &aces {
        let fields: Vec<&str> = ace.split(';').collect();
        if fields.len() != 6 {
            return Err("Malformed ACE in directory DACL".to_string());
        }
        let ace_type = fields[0].trim().to_ascii_uppercase();
        let ace_flags = fields[1].trim().to_ascii_uppercase();
        let rights = fields[2].trim();
        let trustee = fields[5].trim();

        if ace_type != "A" && ace_type != "XA" {
            continue;
        }
        if is_admin_or_system_sid(trustee, !require_protected_and_ba_owner) {
            has_admin_allow = true;
            continue;
        }
        // Inherit-only CREATOR OWNER on an existing Program Files install dir is safe only when no non-admin can create children
        if !require_protected_and_ba_owner
            && matches!(trustee.to_ascii_uppercase().as_str(), "CO" | "S-1-3-0")
            && ace_flags.contains("IO")
        {
            continue;
        }
        if !allow_users_read_exec {
            return Err(format!(
                "Service data directory must not grant any access to non-admin trustee '{trustee}'"
            ));
        }
        if !is_allowed_readonly_group_sid(trustee) {
            return Err(format!(
                "Directory DACL contains unexpected non-admin trustee '{trustee}'"
            ));
        }
        if file_ace_rights_has_any_write(rights) {
            return Err(format!(
                "Directory DACL grants write/modify rights ('{rights}') to '{trustee}'"
            ));
        }
    }

    if !has_admin_allow {
        return Err("Directory DACL is missing Administrator/SYSTEM allow entry".to_string());
    }
    Ok(())
}

fn service_ace_has_config_or_dac_write(rights: &str) -> bool {
    let trimmed = rights.trim();
    if trimmed.is_empty() {
        return true;
    }
    if let Some(hex) = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
    {
        let Ok(mask) = u32::from_str_radix(hex, 16) else {
            return true;
        };
        return (mask & SERVICE_FORBIDDEN_ADMIN_MASK) != 0;
    }
    if trimmed.len() % 2 != 0 {
        return true;
    }
    for chunk in trimmed.as_bytes().chunks(2) {
        let tok = std::str::from_utf8(chunk)
            .unwrap_or("")
            .to_ascii_uppercase();
        let allowed_non_admin = matches!(
            tok.as_str(),
            "CC" | "LC" | "SW" | "LO" | "CR" | "RC" | "RP" | "WP"
        );
        if !allowed_non_admin {
            return true;
        }
    }
    false
}

pub fn verify_service_dacl_sddl(sddl: &str, expected_user_sid: &str) -> Result<(), String> {
    let (_owner, _dacl_flags, aces) = split_sddl_sections(sddl)
        .ok_or_else(|| "Failed to parse service security descriptor SDDL".to_string())?;
    let mut found_user_control = false;
    for ace in &aces {
        let fields: Vec<&str> = ace.split(';').collect();
        if fields.len() != 6 {
            return Err("Malformed ACE in service DACL".to_string());
        }
        let ace_type = fields[0].trim().to_ascii_uppercase();
        let rights = fields[2].trim();
        let trustee = fields[5].trim();
        if ace_type != "A" {
            continue;
        }
        if is_admin_or_system_sid(trustee, false) {
            continue;
        }
        if service_ace_has_config_or_dac_write(rights) {
            return Err(format!(
                "Service DACL grants forbidden config/write rights ('{rights}') to '{trustee}'"
            ));
        }
        if trustee.eq_ignore_ascii_case(expected_user_sid) {
            found_user_control = true;
        }
    }
    if !found_user_control {
        return Err("Service DACL is missing start/stop entry for current user SID".to_string());
    }
    Ok(())
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CorePidRecord {
    pub pid: u32,
    pub exe_path: String,
    pub start_ticks: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProcessIdentity {
    pub exe_path: String,
    pub start_ticks: u64,
}

pub fn parse_core_pid_record(raw: &str) -> Option<CorePidRecord> {
    let record: CorePidRecord = serde_json::from_str(raw.trim()).ok()?;
    if record.pid == 0 || record.exe_path.trim().is_empty() || record.start_ticks == 0 {
        return None;
    }
    Some(record)
}

pub fn strip_linux_deleted_exe_suffix(path: &str) -> &str {
    path.strip_suffix(" (deleted)").unwrap_or(path)
}

#[cfg_attr(not(target_os = "linux"), allow(dead_code))]
pub fn parse_linux_proc_stat_starttime(stat_raw: &str) -> Option<u64> {
    let close_paren = stat_raw.rfind(')')?;
    let after_comm = stat_raw.get(close_paren + 1..)?;
    // Field 3 is index 0 (`state`), so field 22 (`starttime`) is index 19
    let start_str = after_comm.split_whitespace().nth(19)?;
    let ticks = start_str.parse::<u64>().ok()?;
    (ticks > 0).then_some(ticks)
}

pub fn is_expected_core_binary_filename(exe_path: &str, is_windows: bool) -> bool {
    let cleaned = if is_windows {
        exe_path.trim()
    } else {
        strip_linux_deleted_exe_suffix(exe_path.trim())
    };
    let file_name = cleaned.rsplit(['/', '\\']).next().unwrap_or("");
    if file_name.is_empty() {
        return false;
    }
    if is_windows {
        let lower = file_name.to_ascii_lowercase();
        lower == "calibox-core.exe"
            || (lower.starts_with("calibox-core-") && lower.ends_with(".exe"))
    } else {
        file_name == "calibox-core" || file_name.starts_with("calibox-core-")
    }
}

fn normalize_exe_path_for_compare(exe_path: &str, is_windows: bool) -> Option<String> {
    if is_windows {
        normalize_windows_path_str(exe_path)
    } else {
        let cleaned = strip_linux_deleted_exe_suffix(exe_path.trim());
        if cleaned.starts_with('/') && !cleaned.chars().any(|c| c.is_control()) {
            Some(cleaned.to_string())
        } else {
            None
        }
    }
}

pub fn matches_expected_core_process(
    record: &CorePidRecord,
    live: &ProcessIdentity,
    is_windows: bool,
) -> bool {
    if record.pid == 0 || record.start_ticks == 0 || live.start_ticks == 0 {
        return false;
    }
    if record.start_ticks != live.start_ticks {
        return false;
    }
    if !is_expected_core_binary_filename(&record.exe_path, is_windows)
        || !is_expected_core_binary_filename(&live.exe_path, is_windows)
    {
        return false;
    }
    let Some(rec_norm) = normalize_exe_path_for_compare(&record.exe_path, is_windows) else {
        return false;
    };
    let Some(live_norm) = normalize_exe_path_for_compare(&live.exe_path, is_windows) else {
        return false;
    };
    rec_norm == live_norm
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_loopback_listen_addr_and_rejects_non_loopback_or_injection() {
        assert_eq!(
            validate_loopback_listen_addr("127.0.0.1:9090")
                .unwrap()
                .port(),
            9090
        );
        assert_eq!(
            validate_loopback_listen_addr("[::1]:9091").unwrap().port(),
            9091
        );
        assert!(validate_loopback_listen_addr("0.0.0.0:9090").is_err());
        assert!(validate_loopback_listen_addr("192.168.1.5:9090").is_err());
        assert!(validate_loopback_listen_addr("127.0.0.1:0").is_err());
        assert!(validate_loopback_listen_addr("localhost:9090").is_err());
        assert!(validate_loopback_listen_addr("127.0.0.1:9090\"\napi: \"x").is_err());
    }

    #[test]
    fn validates_api_secret_hex_and_base64url_only() {
        assert!(validate_api_secret_token("0123456789abcdefABCDEF").is_ok());
        assert!(validate_api_secret_token("AbCdEf012345-_xyz").is_ok());
        assert!(validate_api_secret_token("").is_err());
        assert!(validate_api_secret_token("secret with space").is_err());
        assert!(validate_api_secret_token("secret\"quote\nnewline").is_err());
        assert!(validate_api_secret_token("base64+slash/=").is_err());
    }

    #[test]
    fn validates_windows_sid_and_sha256() {
        assert!(validate_windows_sid("S-1-5-21-100000000-200000000-300000000-1001").is_ok());
        assert!(validate_windows_sid("S-1-5-21-1001)(A;;FA;;;WD").is_err());
        assert!(validate_windows_sid("S-1-5-").is_err());
        assert!(validate_sha256_hex(WINTUN_ZIP_SHA256).is_ok());
        assert!(validate_sha256_hex(WINTUN_DLL_SHA256).is_ok());
        assert!(validate_sha256_hex("1234").is_err());
    }

    #[test]
    fn plans_windows_service_dir_never_touching_user_folders() {
        let pf = r"C:\Program Files";
        // Portable build extracted to Downloads / Desktop / D:\Tools -> must use dedicated Program Files\Calibox Service
        let p_downloads =
            plan_windows_service_dir_str(pf, r"C:\Users\Public\Downloads\Calibox").unwrap();
        assert!(!p_downloads.use_existing_install_dir);
        assert!(p_downloads.is_dedicated_service_dir);

        let p_nested = plan_windows_service_dir_str(pf, r"C:\Program Files\Sub\Nested").unwrap();
        assert!(!p_nested.use_existing_install_dir);

        let p_traversal =
            plan_windows_service_dir_str(pf, r"C:\Program Files\..\Users\Public").unwrap();
        assert!(!p_traversal.use_existing_install_dir);

        // Installed directly under Program Files\Calibox -> eligible after ACL check
        let p_installed = plan_windows_service_dir_str(pf, r"C:\Program Files\Calibox").unwrap();
        assert!(p_installed.use_existing_install_dir);
        assert!(!p_installed.is_dedicated_service_dir);
    }

    #[test]
    fn guards_windows_service_removal_paths_strictly() {
        let pf = r"C:\Program Files";
        assert!(is_allowed_dedicated_service_removal_path_str(
            pf,
            r"C:\Program Files\Calibox Service"
        ));
        assert!(is_allowed_dedicated_service_removal_path_str(
            pf,
            r"\\?\c:\program files\calibox service\"
        ));
        assert!(!is_allowed_dedicated_service_removal_path_str(
            pf,
            r"C:\Program Files\Calibox"
        ));
        assert!(!is_allowed_dedicated_service_removal_path_str(
            pf,
            r"C:\Program Files"
        ));
        assert!(!is_allowed_dedicated_service_removal_path_str(
            r"C:\",
            r"C:\Calibox Service"
        ));
        assert!(!is_allowed_dedicated_service_removal_path_str(
            pf,
            r"C:\Program Files\Calibox Service\..\Calibox"
        ));

        assert!(is_allowed_install_service_data_removal_path_str(
            pf,
            r"C:\Program Files\Calibox\service-data"
        ));
        assert!(!is_allowed_install_service_data_removal_path_str(
            pf,
            r"C:\Program Files\Calibox"
        ));
    }

    #[test]
    fn verifies_protected_dir_and_service_sddl_permissions() {
        // Valid service binary directory: Owner BA, Protected DACL, SY/BA Full, Users Read+Execute (0x1200a9)
        let good_bin_dir = "O:BAG:SYD:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)";
        assert!(verify_protected_dir_sddl(good_bin_dir, true, true).is_ok());

        // Valid service-data directory: Owner BA, Protected DACL, SY/BA Full ONLY
        let good_data_dir = "O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)";
        assert!(verify_protected_dir_sddl(good_data_dir, true, false).is_ok());
        // Rejects BU even read-only on service-data directory
        assert!(verify_protected_dir_sddl(good_bin_dir, true, false).is_err());

        // Rejects unprotected DACL (missing P flag -> inherits parent user permissions!)
        let unprotected = "O:BAD:AI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)";
        assert!(verify_protected_dir_sddl(unprotected, true, true).is_err());

        // Rejects wrong owner (unprivileged user pre-created directory and kept ownership!)
        let user_owned = "O:S-1-5-21-111-222-333-1001D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)";
        assert!(verify_protected_dir_sddl(user_owned, true, true).is_err());

        // Rejects Users with Modify (0x1301bf) or Generic Write (GW) or FILE_WRITE_DATA (0x120116)
        for bad_rights in ["0x1301bf", "0x120116", "GRGXGW", "FA", "SDGR"] {
            let bad = format!("O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;{bad_rights};;;BU)");
            assert!(
                verify_protected_dir_sddl(&bad, true, true).is_err(),
                "should reject {bad_rights}"
            );
        }

        // Valid Windows default Program Files install dir pre-check (TrustedInstaller owner + CO IO)
        let default_pf_install = format!(
            "O:{TRUSTED_INSTALLER_SID}D:AI(A;;FA;;;{TRUSTED_INSTALLER_SID})(A;OICIIO;GA;;;CO)(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)"
        );
        assert!(verify_protected_dir_sddl(&default_pf_install, false, true).is_ok());

        // Service DACL verification: allows RPWP for user SID, rejects DC (ChangeConfig) or WD (WriteDAC)
        let user_sid = "S-1-5-21-111-222-333-1001";
        let good_svc = format!(
            "O:SYD:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWRPWPLOCRRC;;;{user_sid})"
        );
        assert!(verify_service_dacl_sddl(&good_svc, user_sid).is_ok());

        let bad_svc_dc = format!(
            "O:SYD:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCDCLCSWRPWPLOCRRC;;;{user_sid})"
        );
        assert!(verify_service_dacl_sddl(&bad_svc_dc, user_sid).is_err());
    }

    #[test]
    fn verifies_pid_identity_executable_and_start_time() {
        let stat = "4242 (calibox (core)) S 1 4242 4242 0 -1 4194304 120 0 0 0 15 4 0 0 20 0 8 0 987654321 50000000 1024";
        assert_eq!(parse_linux_proc_stat_starttime(stat), Some(987654321));

        // Legacy bare PID file must NOT match/kill anything
        assert!(parse_core_pid_record("4242\n").is_none());

        let rec_linux = CorePidRecord {
            pid: 4242,
            exe_path: "/usr/bin/calibox-core".to_string(),
            start_ticks: 987654321,
        };
        let raw_json = serde_json::to_string(&rec_linux).unwrap();
        assert_eq!(parse_core_pid_record(&raw_json).unwrap(), rec_linux);

        // Exact match (including kernel " (deleted)" suffix after package upgrade)
        assert!(matches_expected_core_process(
            &rec_linux,
            &ProcessIdentity {
                exe_path: "/usr/bin/calibox-core (deleted)".to_string(),
                start_ticks: 987654321,
            },
            false,
        ));

        // Reused PID with different executable -> DO NOT KILL
        assert!(!matches_expected_core_process(
            &rec_linux,
            &ProcessIdentity {
                exe_path: "/usr/bin/python3".to_string(),
                start_ticks: 987654321,
            },
            false,
        ));

        // Reused PID with same executable but different start time -> DO NOT KILL
        assert!(!matches_expected_core_process(
            &rec_linux,
            &ProcessIdentity {
                exe_path: "/usr/bin/calibox-core".to_string(),
                start_ticks: 987654999,
            },
            false,
        ));

        // Windows case-insensitive path & filename verification
        let rec_win = CorePidRecord {
            pid: 8800,
            exe_path: r"C:\Program Files\Calibox\calibox-core.exe".to_string(),
            start_ticks: 133800000000000000,
        };
        assert!(matches_expected_core_process(
            &rec_win,
            &ProcessIdentity {
                exe_path: r"c:\program files\calibox\CALIBOX-CORE.EXE".to_string(),
                start_ticks: 133800000000000000,
            },
            true,
        ));
        assert!(!matches_expected_core_process(
            &rec_win,
            &ProcessIdentity {
                exe_path: r"C:\Windows\System32\svchost.exe".to_string(),
                start_ticks: 133800000000000000,
            },
            true,
        ));
    }

    #[test]
    fn detects_outdated_privileged_core_copy_and_parses_service_cmd() {
        let h1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        let h2 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        assert_eq!(
            evaluate_privileged_core_hash(h1, None),
            PrivilegedCoreState::Missing
        );
        assert_eq!(
            evaluate_privileged_core_hash(h1, Some(h1)),
            PrivilegedCoreState::UpToDate
        );
        assert_eq!(
            evaluate_privileged_core_hash(h1, Some(h2)),
            PrivilegedCoreState::Outdated
        );

        assert_eq!(
            extract_exe_from_windows_service_command(
                r#""C:\Program Files\Calibox Service\calibox-core.exe" --service --service-name calibox-core"#
            )
            .as_deref(),
            Some(r"C:\Program Files\Calibox Service\calibox-core.exe")
        );
    }

    #[test]
    fn maps_elevation_exit_codes_and_uac_cancel_to_bilingual_messages() {
        for raw in 10u32..=19u32 {
            let code = ElevationExitCode::from_exit_code(raw).expect("mapped exit code");
            assert_eq!(code.as_exit_code(), raw as i32);
            let zh = ElevationError::ExitCode(code).localized_message(true);
            let en = ElevationError::ExitCode(code).localized_message(false);
            assert!(!zh.is_empty());
            assert!(!en.is_empty());
            assert_ne!(zh, en);
        }
        assert!(ElevationExitCode::from_exit_code(1).is_none());
        let zh_cancel = ElevationError::CancelledByUser.localized_message(true);
        let en_cancel = ElevationError::CancelledByUser.localized_message(false);
        assert!(zh_cancel.contains("取消"));
        assert!(en_cancel.contains("declined"));

        assert_eq!(
            classify_reparse_or(
                "Security error: 'C:\\Program Files\\Calibox Service' is a reparse point",
                ElevationExitCode::DirectoryPermissionFailed
            ),
            ElevationExitCode::ReparsePointRejected
        );
        assert_eq!(
            classify_reparse_or(
                "SetNamedSecurityInfoW(DACL) failed",
                ElevationExitCode::DirectoryPermissionFailed
            ),
            ElevationExitCode::DirectoryPermissionFailed
        );
    }
}
