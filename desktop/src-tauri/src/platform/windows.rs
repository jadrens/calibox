use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::ffi::{c_void, OsStr};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::os::windows::ffi::OsStrExt;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};
use tokio::process::Child;
use uuid::Uuid;

use super::security::{
    classify_reparse_or, evaluate_privileged_core_hash, extract_exe_from_windows_service_command,
    is_allowed_dedicated_service_removal_path_str,
    is_allowed_install_service_data_removal_path_str, matches_expected_core_process,
    plan_windows_service_dir_str, validate_api_secret_token, validate_loopback_listen_addr,
    validate_sha256_hex, validate_windows_sid, verify_protected_dir_sddl, verify_service_dacl_sddl,
    CorePidRecord, ElevationError, ElevationExitCode, PrivilegedCoreState, ProcessIdentity,
    WINDIVERT64_SYS_AMD64_SHA256, WINDIVERT_DLL_AMD64_SHA256, WINDOWS_DEDICATED_SERVICE_DIR_NAME,
    WINDOWS_SERVICE_DATA_SUBDIR_NAME, WINTUN_ARCH, WINTUN_DLL_SHA256, WINTUN_ZIP_SHA256,
};
use super::{
    is_valid_lan_ipv4, sha256_bytes, sha256_file, sha256_file_cached, PlatformCapabilities,
};

pub const PLATFORM_NAME: &str = "windows";

#[link(name = "dwmapi")]
unsafe extern "system" {
    fn DwmSetWindowAttribute(
        window: isize,
        attribute: u32,
        value: *const std::ffi::c_void,
        size: u32,
    ) -> i32;
}

/// Colors the title bar like the page below it. Before Windows 11 this does nothing.
pub fn color_title_bar(window: isize, background: &str, text: &str) {
    const DWMWA_BORDER_COLOR: u32 = 34;
    const DWMWA_CAPTION_COLOR: u32 = 35;
    const DWMWA_TEXT_COLOR: u32 = 36;
    let set = |attribute: u32, color: &str| {
        // `#rrggbb` becomes 0x00bbggrr.
        let Ok(rgb) = u32::from_str_radix(color.trim_start_matches('#'), 16) else {
            return;
        };
        let bgr = (rgb & 0xff) << 16 | (rgb & 0xff00) | (rgb >> 16) & 0xff;
        // SAFETY: `value` points to a COLORREF of the given size, which is only read.
        unsafe {
            DwmSetWindowAttribute(window, attribute, (&raw const bgr).cast(), 4);
        }
    };
    set(DWMWA_CAPTION_COLOR, background);
    set(DWMWA_BORDER_COLOR, background);
    set(DWMWA_TEXT_COLOR, text);
}
pub const CORE_BINARY_NAME: &str = "calibox-core.exe";
pub const CORE_SERVICE_NAME: &str = "calibox-core";

const CREATE_NO_WINDOW: u32 = 0x0800_0000;
const WINTUN_URL: &str = "https://www.wintun.net/builds/wintun-0.14.1.zip";

const SERVICE_DIR_SDDL: &str = "O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)";
const SERVICE_DATA_DIR_SDDL: &str = "O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)";

const INTERNET_SETTINGS_SUBKEY: &str =
    r"Software\Microsoft\Windows\CurrentVersion\Internet Settings";

type Handle = *mut c_void;
type Hkey = *mut c_void;
type ScHandle = *mut c_void;
type Bool = i32;

const INVALID_HANDLE_VALUE: Handle = -1isize as Handle;
const HKEY_CURRENT_USER: Hkey = -2147483647isize as Hkey;
const KEY_QUERY_VALUE: u32 = 0x0001;
const KEY_SET_VALUE: u32 = 0x0002;
const REG_SZ: u32 = 1;
const REG_DWORD: u32 = 4;

const ERROR_FILE_NOT_FOUND: u32 = 2;
const ERROR_INSUFFICIENT_BUFFER: u32 = 122;
const ERROR_ALREADY_EXISTS: u32 = 183;
const ERROR_SERVICE_ALREADY_RUNNING: u32 = 1056;
const ERROR_SERVICE_DOES_NOT_EXIST: u32 = 1060;
const ERROR_SERVICE_NOT_ACTIVE: u32 = 1062;
const ERROR_SERVICE_MARKED_FOR_DELETE: u32 = 1072;
const ERROR_SERVICE_EXISTS: u32 = 1073;
const ERROR_CANCELLED: u32 = 1223;

const TOKEN_QUERY: u32 = 0x0008;
const TOKEN_ADJUST_PRIVILEGES: u32 = 0x0020;
const SE_PRIVILEGE_ENABLED: u32 = 0x0000_0002;
const TOKEN_USER_CLASS: u32 = 1;
const TOKEN_ELEVATION_CLASS: u32 = 20;

const PROCESS_TERMINATE: u32 = 0x0001;
const PROCESS_QUERY_LIMITED_INFORMATION: u32 = 0x1000;
const SYNCHRONIZE: u32 = 0x0010_0000;
const WAIT_OBJECT_0: u32 = 0;

const INVALID_FILE_ATTRIBUTES: u32 = 0xffff_ffff;
const FILE_ATTRIBUTE_READONLY: u32 = 0x0000_0001;
const FILE_ATTRIBUTE_DIRECTORY: u32 = 0x0000_0010;
const FILE_ATTRIBUTE_NORMAL: u32 = 0x0000_0080;
const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0000_0400;
const FILE_READ_ATTRIBUTES: u32 = 0x0080;
const FILE_SHARE_READ: u32 = 0x0001;
const FILE_SHARE_WRITE: u32 = 0x0002;
const FILE_SHARE_DELETE: u32 = 0x0004;
const OPEN_EXISTING: u32 = 3;
const FILE_FLAG_BACKUP_SEMANTICS: u32 = 0x0200_0000;
const FILE_FLAG_OPEN_REPARSE_POINT: u32 = 0x0020_0000;

const SDDL_REVISION_1: u32 = 1;
const SE_FILE_OBJECT: u32 = 1;
const OWNER_SECURITY_INFORMATION: u32 = 0x0000_0001;
const DACL_SECURITY_INFORMATION: u32 = 0x0000_0004;
const PROTECTED_DACL_SECURITY_INFORMATION: u32 = 0x8000_0000;

const DELETE_ACCESS: u32 = 0x0001_0000;
const READ_CONTROL: u32 = 0x0002_0000;
const WRITE_DAC: u32 = 0x0004_0000;
const SC_MANAGER_CONNECT: u32 = 0x0001;
const SC_MANAGER_CREATE_SERVICE: u32 = 0x0002;
const SERVICE_QUERY_CONFIG: u32 = 0x0001;
const SERVICE_CHANGE_CONFIG: u32 = 0x0002;
const SERVICE_QUERY_STATUS: u32 = 0x0004;
const SERVICE_START: u32 = 0x0010;
const SERVICE_STOP: u32 = 0x0020;
const SERVICE_WIN32_OWN_PROCESS: u32 = 0x0000_0010;
const SERVICE_DEMAND_START: u32 = 0x0000_0003;
const SERVICE_ERROR_NORMAL: u32 = 0x0000_0001;
const SERVICE_NO_CHANGE: u32 = 0xffff_ffff;
const SERVICE_CONTROL_STOP: u32 = 0x0000_0001;
const SERVICE_STOPPED: u32 = 0x0000_0001;
const SERVICE_START_PENDING: u32 = 0x0000_0002;
const SERVICE_RUNNING: u32 = 0x0000_0004;

const SEE_MASK_NOCLOSEPROCESS: u32 = 0x0000_0040;
const SW_HIDE: i32 = 0;
const INFINITE: u32 = 0xffff_ffff;
const CTRL_BREAK_EVENT: u32 = 1;

const INTERNET_OPTION_SETTINGS_CHANGED: u32 = 39;
const INTERNET_OPTION_REFRESH: u32 = 37;

#[repr(C)]
struct Guid {
    data1: u32,
    data2: u16,
    data3: u16,
    data4: [u8; 8],
}

// FOLDERID_ProgramFiles (native 64-bit Program Files on x86_64 Windows)
const FOLDERID_PROGRAM_FILES: Guid = Guid {
    data1: 0x905e_63b6,
    data2: 0xc1bf,
    data3: 0x494e,
    data4: [0xb2, 0x9c, 0x65, 0xb7, 0x32, 0xd3, 0xd2, 0x1a],
};

#[repr(C)]
#[derive(Default, Clone, Copy)]
struct FileTime {
    dw_low_date_time: u32,
    dw_high_date_time: u32,
}

#[repr(C)]
#[derive(Default)]
struct ByHandleFileInformation {
    dw_file_attributes: u32,
    ft_creation_time: FileTime,
    ft_last_access_time: FileTime,
    ft_last_write_time: FileTime,
    dw_volume_serial_number: u32,
    n_file_size_high: u32,
    n_file_size_low: u32,
    n_number_of_links: u32,
    n_file_index_high: u32,
    n_file_index_low: u32,
}

#[repr(C)]
#[derive(Default, Clone, Copy)]
struct Luid {
    low_part: u32,
    high_part: i32,
}

#[repr(C)]
struct LuidAndAttributes {
    luid: Luid,
    attributes: u32,
}

#[repr(C)]
struct TokenPrivileges1 {
    privilege_count: u32,
    privileges: [LuidAndAttributes; 1],
}

#[repr(C)]
#[derive(Default)]
struct TokenElevation {
    token_is_elevated: u32,
}

#[repr(C)]
struct SidAndAttributes {
    sid: *mut c_void,
    attributes: u32,
}

#[repr(C)]
struct TokenUser {
    user: SidAndAttributes,
}

#[repr(C)]
#[derive(Default)]
struct ServiceStatus {
    service_type: u32,
    current_state: u32,
    controls_accepted: u32,
    win32_exit_code: u32,
    service_specific_exit_code: u32,
    check_point: u32,
    wait_hint: u32,
}

#[repr(C)]
struct QueryServiceConfigStructW {
    dw_service_type: u32,
    dw_start_type: u32,
    dw_error_control: u32,
    lp_binary_path_name: *mut u16,
    lp_load_order_group: *mut u16,
    dw_tag_id: u32,
    lp_dependencies: *mut u16,
    lp_service_start_name: *mut u16,
    lp_display_name: *mut u16,
}

#[repr(C)]
struct ShellExecuteInfoW {
    cb_size: u32,
    f_mask: u32,
    hwnd: Handle,
    lp_verb: *const u16,
    lp_file: *const u16,
    lp_parameters: *const u16,
    lp_directory: *const u16,
    n_show: i32,
    h_inst_app: Handle,
    lp_id_list: *mut c_void,
    lp_class: *const u16,
    hkey_class: Hkey,
    dw_hot_key: u32,
    h_icon_or_monitor: Handle,
    h_process: Handle,
}

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetCurrentProcess() -> Handle;
    fn OpenProcess(desired_access: u32, inherit_handle: Bool, process_id: u32) -> Handle;
    fn QueryFullProcessImageNameW(
        process: Handle,
        flags: u32,
        exe_name: *mut u16,
        size: *mut u32,
    ) -> Bool;
    fn GetProcessTimes(
        process: Handle,
        creation_time: *mut FileTime,
        exit_time: *mut FileTime,
        kernel_time: *mut FileTime,
        user_time: *mut FileTime,
    ) -> Bool;
    fn TerminateProcess(process: Handle, exit_code: u32) -> Bool;
    fn WaitForSingleObject(handle: Handle, milliseconds: u32) -> u32;
    fn GetExitCodeProcess(process: Handle, exit_code: *mut u32) -> Bool;
    fn CloseHandle(object: Handle) -> Bool;
    fn LocalFree(mem: *mut c_void) -> *mut c_void;
    fn GetSystemDirectoryW(buffer: *mut u16, size: u32) -> u32;
    fn GetFileAttributesW(file_name: *const u16) -> u32;
    fn SetFileAttributesW(file_name: *const u16, file_attributes: u32) -> Bool;
    fn CreateDirectoryW(path_name: *const u16, security_attributes: *const c_void) -> Bool;
    fn CreateFileW(
        file_name: *const u16,
        desired_access: u32,
        share_mode: u32,
        security_attributes: *const c_void,
        creation_disposition: u32,
        flags_and_attributes: u32,
        template_file: Handle,
    ) -> Handle;
    fn GetFileInformationByHandle(
        file: Handle,
        file_information: *mut ByHandleFileInformation,
    ) -> Bool;
    fn FreeConsole() -> Bool;
    fn AttachConsole(process_id: u32) -> Bool;
    fn SetConsoleCtrlHandler(routine: *const c_void, add: Bool) -> Bool;
    fn GenerateConsoleCtrlEvent(ctrl_event: u32, process_group_id: u32) -> Bool;
}

#[link(name = "advapi32")]
unsafe extern "system" {
    fn OpenProcessToken(process: Handle, desired_access: u32, token: *mut Handle) -> Bool;
    fn GetTokenInformation(
        token: Handle,
        info_class: u32,
        info: *mut c_void,
        info_len: u32,
        return_len: *mut u32,
    ) -> Bool;
    fn LookupPrivilegeValueW(system_name: *const u16, name: *const u16, luid: *mut Luid) -> Bool;
    fn AdjustTokenPrivileges(
        token: Handle,
        disable_all: Bool,
        new_state: *const TokenPrivileges1,
        buffer_len: u32,
        prev_state: *mut c_void,
        return_len: *mut u32,
    ) -> Bool;
    fn ConvertSidToStringSidW(sid: *mut c_void, string_sid: *mut *mut u16) -> Bool;

    fn ConvertStringSecurityDescriptorToSecurityDescriptorW(
        string_sd: *const u16,
        string_sd_revision: u32,
        security_descriptor: *mut *mut c_void,
        security_descriptor_size: *mut u32,
    ) -> Bool;
    fn ConvertSecurityDescriptorToStringSecurityDescriptorW(
        security_descriptor: *mut c_void,
        requested_string_sd_revision: u32,
        security_information: u32,
        string_security_descriptor: *mut *mut u16,
        string_security_descriptor_len: *mut u32,
    ) -> Bool;
    fn GetSecurityDescriptorOwner(
        security_descriptor: *mut c_void,
        owner: *mut *mut c_void,
        owner_defaulted: *mut Bool,
    ) -> Bool;
    fn GetSecurityDescriptorDacl(
        security_descriptor: *mut c_void,
        dacl_present: *mut Bool,
        dacl: *mut *mut c_void,
        dacl_defaulted: *mut Bool,
    ) -> Bool;
    fn SetNamedSecurityInfoW(
        object_name: *const u16,
        object_type: u32,
        security_info: u32,
        psid_owner: *mut c_void,
        psid_group: *mut c_void,
        pdacl: *mut c_void,
        psacl: *mut c_void,
    ) -> u32;
    fn GetNamedSecurityInfoW(
        object_name: *const u16,
        object_type: u32,
        security_info: u32,
        ppsid_owner: *mut *mut c_void,
        ppsid_group: *mut *mut c_void,
        ppdacl: *mut *mut c_void,
        ppsacl: *mut *mut c_void,
        pp_security_descriptor: *mut *mut c_void,
    ) -> u32;

    fn OpenSCManagerW(machine: *const u16, db: *const u16, access: u32) -> ScHandle;
    fn CreateServiceW(
        scm: ScHandle,
        service_name: *const u16,
        display_name: *const u16,
        desired_access: u32,
        service_type: u32,
        start_type: u32,
        error_control: u32,
        binary_path_name: *const u16,
        load_order_group: *mut u16,
        tag_id: *mut u32,
        dependencies: *const u16,
        service_start_name: *const u16,
        password: *const u16,
    ) -> ScHandle;
    fn OpenServiceW(scm: ScHandle, service_name: *const u16, desired_access: u32) -> ScHandle;
    fn ChangeServiceConfigW(
        service: ScHandle,
        service_type: u32,
        start_type: u32,
        error_control: u32,
        binary_path_name: *const u16,
        load_order_group: *const u16,
        tag_id: *mut u32,
        dependencies: *const u16,
        service_start_name: *const u16,
        password: *const u16,
        display_name: *const u16,
    ) -> Bool;
    fn QueryServiceConfigW(
        service: ScHandle,
        service_config: *mut QueryServiceConfigStructW,
        cb_buf_size: u32,
        pcb_bytes_needed: *mut u32,
    ) -> Bool;
    fn StartServiceW(service: ScHandle, num_args: u32, arg_vectors: *const *const u16) -> Bool;
    fn ControlService(service: ScHandle, control: u32, status: *mut ServiceStatus) -> Bool;
    fn QueryServiceStatus(service: ScHandle, status: *mut ServiceStatus) -> Bool;
    fn DeleteService(service: ScHandle) -> Bool;
    fn SetServiceObjectSecurity(
        service: ScHandle,
        dw_security_information: u32,
        lp_security_descriptor: *mut c_void,
    ) -> Bool;
    fn QueryServiceObjectSecurity(
        service: ScHandle,
        dw_security_information: u32,
        lp_security_descriptor: *mut c_void,
        cb_buf_size: u32,
        pcb_bytes_needed: *mut u32,
    ) -> Bool;
    fn CloseServiceHandle(object: ScHandle) -> Bool;

    fn RegCreateKeyExW(
        key: Hkey,
        sub_key: *const u16,
        reserved: u32,
        class: *const u16,
        options: u32,
        sam_desired: u32,
        security_attrs: *const c_void,
        result: *mut Hkey,
        disposition: *mut u32,
    ) -> u32;
    fn RegOpenKeyExW(
        key: Hkey,
        sub_key: *const u16,
        options: u32,
        sam_desired: u32,
        result: *mut Hkey,
    ) -> u32;
    fn RegQueryValueExW(
        key: Hkey,
        value_name: *const u16,
        reserved: *const u32,
        reg_type: *mut u32,
        data: *mut u8,
        cb_data: *mut u32,
    ) -> u32;
    fn RegSetValueExW(
        key: Hkey,
        value_name: *const u16,
        reserved: u32,
        dw_type: u32,
        data: *const u8,
        cb_data: u32,
    ) -> u32;
    fn RegDeleteValueW(key: Hkey, value_name: *const u16) -> u32;
    fn RegCloseKey(key: Hkey) -> u32;
}

#[link(name = "shell32")]
unsafe extern "system" {
    fn ShellExecuteExW(exec_info: *mut ShellExecuteInfoW) -> Bool;
    fn SHGetKnownFolderPath(
        rfid: *const Guid,
        dw_flags: u32,
        h_token: Handle,
        ppsz_path: *mut *mut u16,
    ) -> i32;
}

#[link(name = "ole32")]
unsafe extern "system" {
    fn CoTaskMemFree(pv: *mut c_void);
}

#[link(name = "wininet")]
unsafe extern "system" {
    fn InternetSetOptionW(
        internet: Handle,
        option: u32,
        buffer: *const c_void,
        buffer_len: u32,
    ) -> Bool;
}

fn wide_nul(s: impl AsRef<OsStr>) -> Vec<u16> {
    s.as_ref().encode_wide().chain(std::iter::once(0)).collect()
}

unsafe fn wide_ptr_to_string(ptr: *const u16) -> String {
    if ptr.is_null() {
        return String::new();
    }
    let mut len = 0usize;
    unsafe {
        while *ptr.add(len) != 0 {
            len += 1;
        }
        String::from_utf16_lossy(std::slice::from_raw_parts(ptr, len))
    }
}

fn quote_win_arg(arg: &str) -> String {
    if !arg.is_empty() && !arg.contains([' ', '\t', '"']) {
        return arg.to_string();
    }
    let mut out = String::from("\"");
    let mut backslashes = 0usize;
    for ch in arg.chars() {
        if ch == '\\' {
            backslashes += 1;
        } else if ch == '"' {
            out.push_str(&"\\".repeat(backslashes * 2 + 1));
            out.push('"');
            backslashes = 0;
        } else {
            out.push_str(&"\\".repeat(backslashes));
            out.push(ch);
            backslashes = 0;
        }
    }
    out.push_str(&"\\".repeat(backslashes * 2));
    out.push('"');
    out
}

struct ScmHandle(ScHandle);
impl Drop for ScmHandle {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                let _ = CloseServiceHandle(self.0);
            }
        }
    }
}

struct WinHandle(Handle);
impl Drop for WinHandle {
    fn drop(&mut self) {
        if !self.0.is_null() && self.0 != INVALID_HANDLE_VALUE {
            unsafe {
                let _ = CloseHandle(self.0);
            }
        }
    }
}

struct LocalAllocGuard(*mut c_void);
impl Drop for LocalAllocGuard {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                let _ = LocalFree(self.0);
            }
        }
    }
}

struct RegKey(Hkey);
impl Drop for RegKey {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                let _ = RegCloseKey(self.0);
            }
        }
    }
}

/// Resolves the system directory (`C:\Windows\System32`) via `GetSystemDirectoryW` without
/// trusting environment variables (`SystemRoot` / `windir` / `PATH`).
pub fn get_system32_dir() -> Result<PathBuf, String> {
    unsafe {
        let needed = GetSystemDirectoryW(std::ptr::null_mut(), 0);
        if needed == 0 {
            return Err(format!(
                "GetSystemDirectoryW failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let mut buf = vec![0u16; needed as usize + 1];
        let written = GetSystemDirectoryW(buf.as_mut_ptr(), buf.len() as u32);
        if written == 0 || written as usize >= buf.len() {
            return Err(format!(
                "GetSystemDirectoryW read failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let dir = PathBuf::from(String::from_utf16_lossy(&buf[..written as usize]));
        if !dir.is_dir() {
            return Err("Resolved System32 directory does not exist".to_string());
        }
        Ok(dir)
    }
}

pub fn system32_tool(name: &str) -> Result<PathBuf, String> {
    Ok(get_system32_dir()?.join(name))
}

/// Resolves `C:\Program Files` via `SHGetKnownFolderPath(FOLDERID_ProgramFiles)` without
/// reading `ProgramFiles` or `ProgramData` environment variables.
pub fn get_known_program_files_dir() -> Result<PathBuf, String> {
    unsafe {
        let mut raw_ptr: *mut u16 = std::ptr::null_mut();
        let hr = SHGetKnownFolderPath(
            &FOLDERID_PROGRAM_FILES,
            0,
            std::ptr::null_mut(),
            &mut raw_ptr,
        );
        if hr < 0 || raw_ptr.is_null() {
            if !raw_ptr.is_null() {
                CoTaskMemFree(raw_ptr.cast());
            }
            return Err(format!(
                "SHGetKnownFolderPath(FOLDERID_ProgramFiles) failed (HRESULT=0x{hr:08x})"
            ));
        }
        let path_str = wide_ptr_to_string(raw_ptr);
        CoTaskMemFree(raw_ptr.cast());
        if path_str.trim().is_empty() {
            return Err("SHGetKnownFolderPath returned empty Program Files path".to_string());
        }
        Ok(PathBuf::from(path_str))
    }
}

fn file_attributes(path: &Path) -> Option<u32> {
    let wpath = wide_nul(path.as_os_str());
    let attrs = unsafe { GetFileAttributesW(wpath.as_ptr()) };
    (attrs != INVALID_FILE_ATTRIBUTES).then_some(attrs)
}

fn verify_handle_not_reparse_point(path: &Path, expect_dir: bool) -> Result<(), String> {
    let wpath = wide_nul(path.as_os_str());
    let handle = unsafe {
        CreateFileW(
            wpath.as_ptr(),
            FILE_READ_ATTRIBUTES,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            std::ptr::null(),
            OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT,
            std::ptr::null_mut(),
        )
    };
    if handle.is_null() || handle == INVALID_HANDLE_VALUE {
        return Err(format!(
            "Failed to open '{}' for reparse inspection: {}",
            path.display(),
            std::io::Error::last_os_error()
        ));
    }
    let _guard = WinHandle(handle);
    let mut info = ByHandleFileInformation::default();
    let ok = unsafe { GetFileInformationByHandle(handle, &mut info) };
    if ok == 0 {
        return Err(format!(
            "GetFileInformationByHandle('{}') failed: {}",
            path.display(),
            std::io::Error::last_os_error()
        ));
    }
    if (info.dw_file_attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
        return Err(format!(
            "Refusing to operate on reparse point (junction or symlink): {}",
            path.display()
        ));
    }
    let is_dir = (info.dw_file_attributes & FILE_ATTRIBUTE_DIRECTORY) != 0;
    if expect_dir && !is_dir {
        return Err(format!("Expected a directory at '{}'", path.display()));
    }
    if !expect_dir && is_dir {
        return Err(format!("Expected a regular file at '{}'", path.display()));
    }
    Ok(())
}

fn ensure_non_reparse_dir(dir: &Path) -> Result<bool, String> {
    if let Some(attrs) = file_attributes(dir) {
        if (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
            return Err(format!(
                "Security error: '{}' is a reparse point (junction/symlink)",
                dir.display()
            ));
        }
        if (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0 {
            return Err(format!(
                "Security error: '{}' exists and is not a directory",
                dir.display()
            ));
        }
        verify_handle_not_reparse_point(dir, true)?;
        return Ok(false);
    }

    let wdir = wide_nul(dir.as_os_str());
    let created = unsafe { CreateDirectoryW(wdir.as_ptr(), std::ptr::null()) };
    if created == 0 {
        let err = std::io::Error::last_os_error();
        if err.raw_os_error() != Some(ERROR_ALREADY_EXISTS as i32) {
            return Err(format!(
                "CreateDirectoryW('{}') failed: {err}",
                dir.display()
            ));
        }
        verify_handle_not_reparse_point(dir, true)?;
        return Ok(false);
    }
    verify_handle_not_reparse_point(dir, true)?;
    Ok(true)
}

/// Recursively deletes a directory tree while refusing to traverse or follow any reparse point.
fn remove_dir_tree_no_reparse(dir: &Path) -> Result<(), String> {
    let Some(attrs) = file_attributes(dir) else {
        return Ok(());
    };
    if (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
        return Err(format!(
            "Refusing to delete reparse point '{}'",
            dir.display()
        ));
    }
    if (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0 {
        return Err(format!(
            "Refusing directory deletion on non-directory '{}'",
            dir.display()
        ));
    }
    verify_handle_not_reparse_point(dir, true)?;

    let entries = std::fs::read_dir(dir).map_err(|e| {
        format!(
            "Failed reading directory '{}' for cleanup: {e}",
            dir.display()
        )
    })?;
    for entry_res in entries {
        let entry =
            entry_res.map_err(|e| format!("Failed enumerating '{}': {e}", dir.display()))?;
        let child_path = entry.path();
        let Some(cattrs) = file_attributes(&child_path) else {
            continue;
        };
        if (cattrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
            return Err(format!(
                "Refusing cleanup because child '{}' is a reparse point",
                child_path.display()
            ));
        }
        if (cattrs & FILE_ATTRIBUTE_DIRECTORY) != 0 {
            remove_dir_tree_no_reparse(&child_path)?;
        } else {
            if (cattrs & FILE_ATTRIBUTE_READONLY) != 0 {
                let wchild = wide_nul(child_path.as_os_str());
                unsafe {
                    let _ = SetFileAttributesW(wchild.as_ptr(), FILE_ATTRIBUTE_NORMAL);
                }
            }
            std::fs::remove_file(&child_path).map_err(|e| {
                format!(
                    "Failed removing file '{}' during cleanup: {e}",
                    child_path.display()
                )
            })?;
        }
    }
    std::fs::remove_dir(dir)
        .map_err(|e| format!("Failed removing directory '{}': {e}", dir.display()))
}

fn enable_current_token_privileges(names: &[&str]) {
    unsafe {
        let mut token: Handle = std::ptr::null_mut();
        if OpenProcessToken(
            GetCurrentProcess(),
            TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY,
            &mut token,
        ) == 0
        {
            return;
        }
        let _guard = WinHandle(token);
        for name in names {
            let wname = wide_nul(name);
            let mut luid = Luid::default();
            if LookupPrivilegeValueW(std::ptr::null(), wname.as_ptr(), &mut luid) != 0 {
                let tp = TokenPrivileges1 {
                    privilege_count: 1,
                    privileges: [LuidAndAttributes {
                        luid,
                        attributes: SE_PRIVILEGE_ENABLED,
                    }],
                };
                let _ = AdjustTokenPrivileges(
                    token,
                    0,
                    &tp,
                    size_of::<TokenPrivileges1>() as u32,
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                );
            }
        }
    }
}

fn read_dir_security_sddl(dir: &Path) -> Result<String, String> {
    verify_handle_not_reparse_point(dir, true)?;
    let wpath = wide_nul(dir.as_os_str());
    unsafe {
        let mut sd: *mut c_void = std::ptr::null_mut();
        let rc = GetNamedSecurityInfoW(
            wpath.as_ptr(),
            SE_FILE_OBJECT,
            OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            &mut sd,
        );
        if rc != 0 || sd.is_null() {
            return Err(format!(
                "GetNamedSecurityInfoW('{}') failed (win32={rc})",
                dir.display()
            ));
        }
        let _sd_guard = LocalAllocGuard(sd);
        let mut sddl_ptr: *mut u16 = std::ptr::null_mut();
        let ok = ConvertSecurityDescriptorToStringSecurityDescriptorW(
            sd,
            SDDL_REVISION_1,
            OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION,
            &mut sddl_ptr,
            std::ptr::null_mut(),
        );
        if ok == 0 || sddl_ptr.is_null() {
            return Err(format!(
                "ConvertSecurityDescriptorToStringSecurityDescriptorW('{}') failed: {}",
                dir.display(),
                std::io::Error::last_os_error()
            ));
        }
        let _sddl_guard = LocalAllocGuard(sddl_ptr.cast());
        Ok(wide_ptr_to_string(sddl_ptr))
    }
}

fn apply_and_verify_dir_security(
    dir: &Path,
    sddl_to_apply: &str,
    allow_users_read_exec: bool,
) -> Result<(), String> {
    verify_handle_not_reparse_point(dir, true)?;
    enable_current_token_privileges(&["SeTakeOwnershipPrivilege", "SeRestorePrivilege"]);

    let wsddl = wide_nul(sddl_to_apply);
    let wpath = wide_nul(dir.as_os_str());
    unsafe {
        let mut sd: *mut c_void = std::ptr::null_mut();
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(
            wsddl.as_ptr(),
            SDDL_REVISION_1,
            &mut sd,
            std::ptr::null_mut(),
        ) == 0
            || sd.is_null()
        {
            return Err(format!(
                "Failed to build directory security descriptor: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _sd_guard = LocalAllocGuard(sd);

        let mut owner_sid: *mut c_void = std::ptr::null_mut();
        let mut owner_defaulted: Bool = 0;
        if GetSecurityDescriptorOwner(sd, &mut owner_sid, &mut owner_defaulted) == 0
            || owner_sid.is_null()
        {
            return Err("GetSecurityDescriptorOwner failed".to_string());
        }

        let mut dacl_present: Bool = 0;
        let mut dacl: *mut c_void = std::ptr::null_mut();
        let mut dacl_defaulted: Bool = 0;
        if GetSecurityDescriptorDacl(sd, &mut dacl_present, &mut dacl, &mut dacl_defaulted) == 0
            || dacl_present == 0
            || dacl.is_null()
        {
            return Err("GetSecurityDescriptorDacl failed".to_string());
        }

        // First set Owner = Administrators, then apply Protected DACL (or both together)
        let rc_owner = SetNamedSecurityInfoW(
            wpath.as_ptr(),
            SE_FILE_OBJECT,
            OWNER_SECURITY_INFORMATION,
            owner_sid,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
        );
        if rc_owner != 0 {
            return Err(format!(
                "SetNamedSecurityInfoW(OWNER) on '{}' failed (win32={rc_owner})",
                dir.display()
            ));
        }

        let rc_dacl = SetNamedSecurityInfoW(
            wpath.as_ptr(),
            SE_FILE_OBJECT,
            DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            dacl,
            std::ptr::null_mut(),
        );
        if rc_dacl != 0 {
            return Err(format!(
                "SetNamedSecurityInfoW(DACL) on '{}' failed (win32={rc_dacl})",
                dir.display()
            ));
        }
    }

    // Read back from NTFS and verify owner == Administrators, Protected DACL, and zero user write rights
    let actual_sddl = read_dir_security_sddl(dir)?;
    verify_protected_dir_sddl(&actual_sddl, true, allow_users_read_exec)
}

fn copy_file_no_reparse(src: &Path, dst: &Path) -> Result<(), String> {
    verify_handle_not_reparse_point(src, false)?;
    if let Some(attrs) = file_attributes(dst) {
        if (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
            return Err(format!(
                "Destination '{}' is a reparse point; aborting copy",
                dst.display()
            ));
        }
        if (attrs & FILE_ATTRIBUTE_DIRECTORY) != 0 {
            return Err(format!(
                "Destination '{}' is a directory; aborting copy",
                dst.display()
            ));
        }
        if (attrs & FILE_ATTRIBUTE_READONLY) != 0 {
            let wdst = wide_nul(dst.as_os_str());
            unsafe {
                let _ = SetFileAttributesW(wdst.as_ptr(), FILE_ATTRIBUTE_NORMAL);
            }
        }
    }
    std::fs::copy(src, dst).map_err(|e| {
        format!(
            "Failed copying '{}' -> '{}': {e}",
            src.display(),
            dst.display()
        )
    })?;
    verify_handle_not_reparse_point(dst, false)?;
    Ok(())
}

/// Keeps the newest copy of each database next to the core, where the app and the service find it.
fn install_rule_databases(work_dir: &Path, data_dir: &Path, service_dir: &Path) {
    let modified = |path: &Path| {
        std::fs::metadata(path)
            .and_then(|meta| meta.modified())
            .ok()
    };
    for name in super::RULE_DATABASES {
        let dst = service_dir.join(name);
        let old = data_dir.join(name);
        for src in [&old, &work_dir.join(name)] {
            if src.is_file()
                && modified(src) > modified(&dst)
                && copy_file_no_reparse(src, &dst).is_err()
            {
                let _ = std::fs::remove_file(&dst);
            }
        }
        if dst.is_file() {
            let _ = std::fs::remove_file(&old);
        }
    }
}

pub fn is_tun_supported() -> bool {
    true
}

pub fn post_resolve_core_binary(found: PathBuf) -> PathBuf {
    found
}

pub fn is_current_process_elevated() -> bool {
    unsafe {
        let mut token: Handle = std::ptr::null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return false;
        }
        let _guard = WinHandle(token);
        let mut elev = TokenElevation::default();
        let mut ret_len = 0u32;
        let ok = GetTokenInformation(
            token,
            TOKEN_ELEVATION_CLASS,
            std::ptr::from_mut(&mut elev).cast(),
            size_of::<TokenElevation>() as u32,
            &mut ret_len,
        );
        ok != 0 && elev.token_is_elevated != 0
    }
}

fn current_user_sid_string() -> Result<String, String> {
    unsafe {
        let mut token: Handle = std::ptr::null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return Err(format!(
                "OpenProcessToken failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _guard = WinHandle(token);
        let mut needed = 0u32;
        let _ = GetTokenInformation(
            token,
            TOKEN_USER_CLASS,
            std::ptr::null_mut(),
            0,
            &mut needed,
        );
        if needed == 0 {
            return Err("Failed to query TokenUser buffer size".to_string());
        }
        let mut buf = vec![0u8; needed as usize];
        if GetTokenInformation(
            token,
            TOKEN_USER_CLASS,
            buf.as_mut_ptr().cast(),
            needed,
            &mut needed,
        ) == 0
        {
            return Err(format!(
                "GetTokenInformation(TokenUser) failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let tu = &*(buf.as_ptr() as *const TokenUser);
        let mut wide_sid: *mut u16 = std::ptr::null_mut();
        if ConvertSidToStringSidW(tu.user.sid, &mut wide_sid) == 0 || wide_sid.is_null() {
            return Err(format!(
                "ConvertSidToStringSidW failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _sid_guard = LocalAllocGuard(wide_sid.cast());
        let sid_str = wide_ptr_to_string(wide_sid);
        validate_windows_sid(&sid_str)?;
        Ok(sid_str)
    }
}

fn has_wintun_dll_impl(binary_path: &Path, use_cache: bool) -> bool {
    let Some(dir) = binary_path.parent() else {
        return false;
    };
    let dll = dir.join("wintun.dll");
    if !dll.is_file() || verify_handle_not_reparse_point(&dll, false).is_err() {
        return false;
    }
    let res = if use_cache {
        sha256_file_cached(&dll)
    } else {
        sha256_file(&dll)
    };
    res.is_ok_and(|h| h == WINTUN_DLL_SHA256)
}

pub fn has_wintun_dll_for_status(binary_path: &Path) -> bool {
    has_wintun_dll_impl(binary_path, true)
}

pub fn has_wintun_dll_uncached(binary_path: &Path) -> bool {
    has_wintun_dll_impl(binary_path, false)
}

pub fn has_windivert_files_for_status(binary_path: &Path) -> bool {
    let Some(dir) = binary_path.parent() else {
        return false;
    };
    let dll = dir.join("WinDivert.dll");
    let sys = dir.join("WinDivert64.sys");
    cfg!(target_arch = "x86_64")
        && dll.is_file()
        && sys.is_file()
        && sha256_file_cached(&dll).is_ok_and(|h| h == WINDIVERT_DLL_AMD64_SHA256)
        && sha256_file_cached(&sys).is_ok_and(|h| h == WINDIVERT64_SYS_AMD64_SHA256)
}

fn query_core_service_command_line() -> Option<String> {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return None;
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(scm, wname.as_ptr(), SERVICE_QUERY_CONFIG);
        if svc.is_null() {
            return None;
        }
        let _svc_guard = ScmHandle(svc);
        let mut needed = 0u32;
        let _ = QueryServiceConfigW(svc, std::ptr::null_mut(), 0, &mut needed);
        if needed == 0 || needed > 64 * 1024 {
            return None;
        }
        let mut buf = vec![0u8; needed as usize];
        let cfg_ptr = buf.as_mut_ptr() as *mut QueryServiceConfigStructW;
        if QueryServiceConfigW(svc, cfg_ptr, needed, &mut needed) == 0 {
            return None;
        }
        let cmd = wide_ptr_to_string((*cfg_ptr).lp_binary_path_name);
        (!cmd.is_empty()).then_some(cmd)
    }
}

pub fn query_core_service_binary_path() -> Option<PathBuf> {
    let cmd = query_core_service_command_line()?;
    let exe = extract_exe_from_windows_service_command(&cmd)?;
    Some(PathBuf::from(exe))
}

pub fn is_core_service_installed() -> bool {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return false;
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(scm, wname.as_ptr(), SERVICE_QUERY_STATUS);
        if svc.is_null() {
            return false;
        }
        let _svc_guard = ScmHandle(svc);
        true
    }
}

pub fn has_dedicated_service_directory() -> bool {
    get_known_program_files_dir()
        .ok()
        .map(|pf| pf.join(WINDOWS_DEDICATED_SERVICE_DIR_NAME))
        .is_some_and(|d| file_attributes(&d).is_some())
}

pub fn resolve_service_launch_data_dir(binary_path: &Path, wants_tun: bool) -> Option<PathBuf> {
    if is_current_process_elevated() {
        return None;
    }
    if !wants_tun && !is_core_service_running() {
        return None;
    }
    let caps = check_core_privileges(binary_path);
    if !caps.privilege_ready {
        return None;
    }
    active_windows_service_data_dir()
}

pub fn active_windows_service_data_dir() -> Option<PathBuf> {
    let svc_exe = query_core_service_binary_path()?;
    let svc_dir = svc_exe.parent()?;
    Some(svc_dir.join(WINDOWS_SERVICE_DATA_SUBDIR_NAME))
}

pub fn can_control_core_service() -> bool {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return false;
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(
            scm,
            wname.as_ptr(),
            SERVICE_QUERY_STATUS | SERVICE_START | SERVICE_STOP,
        );
        if svc.is_null() {
            return false;
        }
        let _svc_guard = ScmHandle(svc);
        true
    }
}

pub fn is_core_service_running() -> bool {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return false;
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(scm, wname.as_ptr(), SERVICE_QUERY_STATUS);
        if svc.is_null() {
            return false;
        }
        let _svc_guard = ScmHandle(svc);
        let mut st = ServiceStatus::default();
        if QueryServiceStatus(svc, &mut st) == 0 {
            return false;
        }
        st.current_state == SERVICE_RUNNING || st.current_state == SERVICE_START_PENDING
    }
}

pub fn start_core_service() -> Result<(), String> {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return Err(format!(
                "OpenSCManagerW failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(scm, wname.as_ptr(), SERVICE_START | SERVICE_QUERY_STATUS);
        if svc.is_null() {
            return Err(format!(
                "OpenServiceW({CORE_SERVICE_NAME}) failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _svc_guard = ScmHandle(svc);
        if StartServiceW(svc, 0, std::ptr::null()) == 0 {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() != Some(ERROR_SERVICE_ALREADY_RUNNING as i32) {
                return Err(format!("StartServiceW failed: {err}"));
            }
        }
    }
    let deadline = Instant::now() + Duration::from_secs(6);
    while Instant::now() < deadline {
        if is_core_service_running() {
            return Ok(());
        }
        std::thread::sleep(Duration::from_millis(120));
    }
    Ok(())
}

pub fn stop_core_service() -> Result<(), String> {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return Err(format!(
                "OpenSCManagerW failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(scm, wname.as_ptr(), SERVICE_STOP | SERVICE_QUERY_STATUS);
        if svc.is_null() {
            return Ok(());
        }
        let _svc_guard = ScmHandle(svc);
        let mut st = ServiceStatus::default();
        if ControlService(svc, SERVICE_CONTROL_STOP, &mut st) == 0 {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(ERROR_SERVICE_NOT_ACTIVE as i32) {
                return Ok(());
            }
            return Err(format!("ControlService(STOP) failed: {err}"));
        }
        let deadline = Instant::now() + Duration::from_secs(8);
        while Instant::now() < deadline {
            if QueryServiceStatus(svc, &mut st) != 0 && st.current_state == SERVICE_STOPPED {
                return Ok(());
            }
            std::thread::sleep(Duration::from_millis(120));
        }
    }
    Ok(())
}

fn delete_core_service_if_present() -> Result<(), String> {
    let _ = stop_core_service();
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_CONNECT);
        if scm.is_null() {
            return Err(format!(
                "OpenSCManagerW failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let svc = OpenServiceW(scm, wname.as_ptr(), DELETE_ACCESS | SERVICE_QUERY_STATUS);
        if svc.is_null() {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(ERROR_SERVICE_DOES_NOT_EXIST as i32) {
                return Ok(());
            }
            return Err(format!("OpenServiceW(DELETE) failed: {err}"));
        }
        let _svc_guard = ScmHandle(svc);
        if DeleteService(svc) == 0 {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() != Some(ERROR_SERVICE_MARKED_FOR_DELETE as i32) {
                return Err(format!("DeleteService failed: {err}"));
            }
        }
    }
    Ok(())
}

fn apply_and_verify_service_dacl(svc: ScHandle, user_sid: &str) -> Result<(), String> {
    validate_windows_sid(user_sid)?;
    let sddl = format!(
        "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWRPWPLOCRRC;;;{user_sid})"
    );
    let wsddl = wide_nul(&sddl);
    unsafe {
        let mut sd: *mut c_void = std::ptr::null_mut();
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(
            wsddl.as_ptr(),
            SDDL_REVISION_1,
            &mut sd,
            std::ptr::null_mut(),
        ) == 0
            || sd.is_null()
        {
            return Err(format!(
                "ConvertStringSecurityDescriptorToSecurityDescriptorW(service) failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _sd_guard = LocalAllocGuard(sd);

        if SetServiceObjectSecurity(svc, DACL_SECURITY_INFORMATION, sd) == 0 {
            return Err(format!(
                "SetServiceObjectSecurity failed: {}",
                std::io::Error::last_os_error()
            ));
        }

        // Read back service DACL and verify non-admin trustees have no ChangeConfig / WriteDAC rights
        let mut needed = 0u32;
        let _ = QueryServiceObjectSecurity(
            svc,
            DACL_SECURITY_INFORMATION,
            std::ptr::null_mut(),
            0,
            &mut needed,
        );
        let last_err = std::io::Error::last_os_error();
        if needed == 0 || last_err.raw_os_error() != Some(ERROR_INSUFFICIENT_BUFFER as i32) {
            return Err(format!(
                "QueryServiceObjectSecurity size failed: {last_err}"
            ));
        }
        let mut buf = vec![0u8; needed as usize];
        if QueryServiceObjectSecurity(
            svc,
            DACL_SECURITY_INFORMATION,
            buf.as_mut_ptr().cast(),
            needed,
            &mut needed,
        ) == 0
        {
            return Err(format!(
                "QueryServiceObjectSecurity read failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let mut out_sddl_ptr: *mut u16 = std::ptr::null_mut();
        if ConvertSecurityDescriptorToStringSecurityDescriptorW(
            buf.as_mut_ptr().cast(),
            SDDL_REVISION_1,
            DACL_SECURITY_INFORMATION,
            &mut out_sddl_ptr,
            std::ptr::null_mut(),
        ) == 0
            || out_sddl_ptr.is_null()
        {
            return Err(format!(
                "ConvertSecurityDescriptorToStringSecurityDescriptorW(service) failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _sddl_guard = LocalAllocGuard(out_sddl_ptr.cast());
        let actual_sddl = wide_ptr_to_string(out_sddl_ptr);
        verify_service_dacl_sddl(&actual_sddl, user_sid)
    }
}

pub fn check_core_privileges(binary_path: &Path) -> PlatformCapabilities {
    let elevated = is_current_process_elevated();

    if elevated {
        let service_installed = is_core_service_installed() || has_dedicated_service_directory();
        let wintun_ok = has_wintun_dll_for_status(binary_path);
        let windivert_ok = has_windivert_files_for_status(binary_path);
        let mut caps = vec!["administrator".to_string()];
        if wintun_ok {
            caps.push("wintun.dll".to_string());
        }
        if windivert_ok {
            caps.push("WinDivert".to_string());
        }
        let hint = if wintun_ok {
            "Running with Administrator privileges and verified Wintun 0.14.1.".to_string()
        } else {
            "Official Wintun 0.14.1 wintun.dll is missing or unverified next to calibox-core.exe."
                .to_string()
        };
        return PlatformCapabilities {
            platform: PLATFORM_NAME,
            tun_supported: true,
            privilege_ready: wintun_ok,
            service_installed,
            capabilities_summary: caps,
            hint,
        };
    }

    let svc_exe = query_core_service_binary_path();
    let service_installed = svc_exe.is_some() || has_dedicated_service_directory();
    let svc_control = svc_exe.is_some() && can_control_core_service();

    let (core_hash_state, svc_dir_secure, svc_wintun_ok, svc_windivert_ok) = if let Some(ref exe) =
        svc_exe
    {
        let local_sha = sha256_file_cached(binary_path).ok();
        let svc_sha = sha256_file_cached(exe).ok();
        let state = match local_sha.as_deref() {
            Some(cur) => evaluate_privileged_core_hash(cur, svc_sha.as_deref()),
            None => PrivilegedCoreState::Missing,
        };
        let secure = exe
            .parent()
            .and_then(|dir| read_dir_security_sddl(dir).ok())
            .is_some_and(|sddl| verify_protected_dir_sddl(&sddl, false, true).is_ok());
        let wt = has_wintun_dll_for_status(exe);
        let wd = has_windivert_files_for_status(exe) || has_windivert_files_for_status(binary_path);
        (state, secure, wt, wd)
    } else {
        (
            PrivilegedCoreState::Missing,
            false,
            false,
            has_windivert_files_for_status(binary_path),
        )
    };

    let mut caps = Vec::new();
    if svc_wintun_ok {
        caps.push("wintun.dll".to_string());
    }
    if svc_windivert_ok {
        caps.push("WinDivert".to_string());
    }
    if svc_control && core_hash_state == PrivilegedCoreState::UpToDate && svc_dir_secure {
        caps.push("service".to_string());
    } else if core_hash_state == PrivilegedCoreState::Outdated {
        caps.push("service-outdated".to_string());
    }

    let privilege_ready = svc_control
        && core_hash_state == PrivilegedCoreState::UpToDate
        && svc_wintun_ok
        && svc_dir_secure;

    let hint = if core_hash_state == PrivilegedCoreState::Outdated {
        "calibox-core was updated; re-authorize to update the protected Windows service copy under Program Files."
            .to_string()
    } else if service_installed && !svc_dir_secure {
        "Windows service directory permissions could not be verified. Re-authorize to repair the protected Program Files service directory."
            .to_string()
    } else if service_installed && !svc_wintun_ok {
        "Protected Windows service directory is missing verified Wintun 0.14.1 wintun.dll. Re-authorize to install it."
            .to_string()
    } else if !privilege_ready {
        "Authorize to install calibox-core and Wintun 0.14.1 into a protected Program Files service directory via UAC (the desktop UI stays unprivileged)."
            .to_string()
    } else {
        "Protected Program Files core service and verified Wintun 0.14.1 are ready.".to_string()
    };

    PlatformCapabilities {
        platform: PLATFORM_NAME,
        tun_supported: true,
        privilege_ready,
        service_installed,
        capabilities_summary: caps,
        hint,
    }
}

fn download_and_stage_official_wintun() -> Result<(PathBuf, PathBuf, PathBuf), String> {
    let stage_dir = std::env::temp_dir().join(format!("calibox-wintun-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&stage_dir)
        .map_err(|e| format!("Failed to create temporary Wintun staging directory: {e}"))?;

    let bytes = tauri::async_runtime::block_on(async {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(60))
            .build()
            .map_err(|e| format!("Failed to initialize HTTPS client: {}", e.without_url()))?;
        let resp = client.get(WINTUN_URL).send().await.map_err(|e| {
            format!(
                "Failed to download official Wintun archive: {}",
                e.without_url()
            )
        })?;
        if !resp.status().is_success() {
            return Err(format!(
                "Official Wintun download returned HTTP {}",
                resp.status()
            ));
        }
        resp.bytes()
            .await
            .map(|b| b.to_vec())
            .map_err(|e| format!("Failed to read Wintun archive stream: {}", e.without_url()))
    })?;

    let actual_sha = sha256_bytes(&bytes);
    if actual_sha != WINTUN_ZIP_SHA256 {
        let _ = std::fs::remove_dir_all(&stage_dir);
        return Err(format!(
            "Wintun SHA-256 verification failed (expected {WINTUN_ZIP_SHA256}, got {actual_sha})"
        ));
    }

    let zip_path = stage_dir.join("wintun.zip");
    std::fs::write(&zip_path, &bytes)
        .map_err(|e| format!("Failed to write staged wintun.zip: {e}"))?;

    let tar_exe = match system32_tool("tar.exe") {
        Ok(p) => p,
        Err(e) => {
            let _ = std::fs::remove_dir_all(&stage_dir);
            return Err(e);
        }
    };

    let out = Command::new(&tar_exe)
        .arg("-xf")
        .arg(&zip_path)
        .arg("-C")
        .arg(&stage_dir)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|e| format!("Failed to extract Wintun archive with System32\\tar.exe: {e}"))?;

    if !out.status.success() {
        let _ = std::fs::remove_dir_all(&stage_dir);
        return Err(format!(
            "Extracting wintun.zip failed: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ));
    }

    // Strictly the official Wintun 0.14.1 binary for this processor
    let dll_path = stage_dir
        .join("wintun")
        .join("bin")
        .join(WINTUN_ARCH)
        .join("wintun.dll");
    let lic_path = stage_dir.join("wintun").join("LICENSE.txt");

    if !dll_path.is_file() || !lic_path.is_file() {
        let _ = std::fs::remove_dir_all(&stage_dir);
        return Err(
            "Extracted Wintun archive did not contain expected wintun.dll and LICENSE.txt"
                .to_string(),
        );
    }
    let dll_sha = match sha256_file(&dll_path) {
        Ok(h) => h,
        Err(e) => {
            let _ = std::fs::remove_dir_all(&stage_dir);
            return Err(e);
        }
    };
    if dll_sha != WINTUN_DLL_SHA256 {
        let _ = std::fs::remove_dir_all(&stage_dir);
        return Err(format!(
            "Extracted wintun.dll SHA-256 mismatch (expected {WINTUN_DLL_SHA256}, got {dll_sha})"
        ));
    }

    Ok((stage_dir, dll_path, lic_path))
}

fn run_elevated_self(args: &[String]) -> Result<(), ElevationError> {
    let self_exe = std::env::current_exe().map_err(|_| ElevationError::ElevationLaunchFailed)?;
    let params = args
        .iter()
        .map(|a| quote_win_arg(a))
        .collect::<Vec<_>>()
        .join(" ");

    let verb_w = wide_nul("runas");
    let file_w = wide_nul(self_exe.as_os_str());
    let params_w = wide_nul(&params);

    unsafe {
        let mut info = ShellExecuteInfoW {
            cb_size: size_of::<ShellExecuteInfoW>() as u32,
            f_mask: SEE_MASK_NOCLOSEPROCESS,
            hwnd: std::ptr::null_mut(),
            lp_verb: verb_w.as_ptr(),
            lp_file: file_w.as_ptr(),
            lp_parameters: params_w.as_ptr(),
            lp_directory: std::ptr::null(),
            n_show: SW_HIDE,
            h_inst_app: std::ptr::null_mut(),
            lp_id_list: std::ptr::null_mut(),
            lp_class: std::ptr::null(),
            hkey_class: std::ptr::null_mut(),
            dw_hot_key: 0,
            h_icon_or_monitor: Handle::default(),
            h_process: std::ptr::null_mut(),
        };

        if ShellExecuteExW(&mut info) == 0 {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(ERROR_CANCELLED as i32) {
                return Err(ElevationError::CancelledByUser);
            }
            return Err(ElevationError::ElevationLaunchFailed);
        }
        if info.h_process.is_null() {
            return Err(ElevationError::ElevationLaunchFailed);
        }
        let proc_guard = WinHandle(info.h_process);
        let _ = WaitForSingleObject(proc_guard.0, INFINITE);
        let mut code = 1u32;
        if GetExitCodeProcess(proc_guard.0, &mut code) == 0 {
            return Err(ElevationError::ElevationLaunchFailed);
        }
        if code != 0 {
            return Err(match ElevationExitCode::from_exit_code(code) {
                Some(mapped) => ElevationError::ExitCode(mapped),
                None => ElevationError::UnexpectedExitCode(code),
            });
        }
    }
    Ok(())
}

pub fn elevate_core_privileges(
    binary_path: &Path,
    listen_addr: &str,
    api_secret: &str,
    work_dir: &Path,
) -> Result<PlatformCapabilities, ElevationError> {
    if !binary_path.is_file() {
        return Err(ElevationError::CoreBinaryMissing);
    }
    let listen_sock = validate_loopback_listen_addr(listen_addr.trim())
        .map_err(|_| ElevationError::ExitCode(ElevationExitCode::InvalidArguments))?;
    let validated_secret = validate_api_secret_token(api_secret.trim())
        .map_err(|_| ElevationError::ExitCode(ElevationExitCode::InvalidArguments))?;
    let expected_core_sha256 =
        sha256_file(binary_path).map_err(|_| ElevationError::CoreBinaryMissing)?;
    let user_sid = current_user_sid_string().map_err(|_| ElevationError::BootstrapPrepareFailed)?;

    let staged = if !has_wintun_dll_uncached(binary_path) {
        Some(
            download_and_stage_official_wintun()
                .map_err(|_| ElevationError::WintunPrepareFailed)?,
        )
    } else {
        None
    };

    let secret_dir = std::env::temp_dir().join(format!("calibox-svc-bootstrap-{}", Uuid::new_v4()));
    if std::fs::create_dir_all(&secret_dir).is_err() {
        if let Some((stage_dir, _, _)) = staged {
            let _ = std::fs::remove_dir_all(&stage_dir);
        }
        return Err(ElevationError::BootstrapPrepareFailed);
    }
    let secret_file = secret_dir.join("secret.txt");
    if std::fs::write(&secret_file, validated_secret.as_bytes()).is_err() {
        let _ = std::fs::remove_dir_all(&secret_dir);
        if let Some((stage_dir, _, _)) = staged {
            let _ = std::fs::remove_dir_all(&stage_dir);
        }
        return Err(ElevationError::BootstrapPrepareFailed);
    }

    let dll_arg = staged
        .as_ref()
        .map(|(_, dll, _)| dll.to_string_lossy().to_string())
        .unwrap_or_default();
    let lic_arg = staged
        .as_ref()
        .map(|(_, _, lic)| lic.to_string_lossy().to_string())
        .unwrap_or_default();

    let args = vec![
        "--windows-setup-service".to_string(),
        binary_path.to_string_lossy().to_string(),
        expected_core_sha256,
        listen_sock.to_string(),
        secret_file.to_string_lossy().to_string(),
        user_sid,
        dll_arg,
        lic_arg,
        work_dir.to_string_lossy().to_string(),
    ];

    let res = if is_current_process_elevated() {
        run_windows_setup_service_elevated(&args[1..]).map_err(ElevationError::ExitCode)
    } else {
        run_elevated_self(&args)
    };

    let _ = std::fs::remove_dir_all(&secret_dir);
    if let Some((stage_dir, _, _)) = staged {
        let _ = std::fs::remove_dir_all(&stage_dir);
    }

    res?;
    for name in super::RULE_DATABASES {
        if binary_path.with_file_name(name).is_file() {
            let _ = std::fs::remove_file(work_dir.join(name));
        }
    }
    Ok(check_core_privileges(binary_path))
}

pub fn remove_core_privileges(
    binary_path: Option<&Path>,
) -> Result<PlatformCapabilities, ElevationError> {
    let args = vec!["--windows-remove-service".to_string()];
    if is_current_process_elevated() {
        run_windows_remove_service_elevated().map_err(ElevationError::ExitCode)?;
    } else {
        run_elevated_self(&args)?;
    }
    match binary_path {
        Some(bin) => Ok(check_core_privileges(bin)),
        None => Ok(PlatformCapabilities {
            platform: PLATFORM_NAME,
            tun_supported: true,
            privilege_ready: false,
            service_installed: is_core_service_installed() || has_dedicated_service_directory(),
            capabilities_summary: Vec::new(),
            hint: "Windows background service removed.".to_string(),
        }),
    }
}

pub fn run_windows_setup_service_elevated(args: &[String]) -> Result<(), ElevationExitCode> {
    if args.len() < 8 {
        return Err(ElevationExitCode::InvalidArguments);
    }
    let source_core_exe = PathBuf::from(&args[0]);
    let expected_core_sha256 =
        validate_sha256_hex(&args[1]).map_err(|_| ElevationExitCode::InvalidArguments)?;
    let listen_sock = validate_loopback_listen_addr(args[2].trim())
        .map_err(|_| ElevationExitCode::InvalidArguments)?;
    let secret_file = PathBuf::from(&args[3]);
    let user_sid = validate_windows_sid(args[4].trim())
        .map_err(|_| ElevationExitCode::InvalidArguments)?
        .to_string();
    let staged_dll = args[5].trim();
    let staged_lic = args[6].trim();
    let work_dir = PathBuf::from(&args[7]);

    let raw_secret = std::fs::read_to_string(&secret_file)
        .unwrap_or_default()
        .trim()
        .to_string();
    let _ = std::fs::remove_file(&secret_file);
    let secret = validate_api_secret_token(&raw_secret)
        .map_err(|_| ElevationExitCode::InvalidArguments)?
        .to_string();

    verify_handle_not_reparse_point(&source_core_exe, false)
        .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;
    let source_core_dir = source_core_exe
        .parent()
        .ok_or(ElevationExitCode::InvalidArguments)?;
    verify_handle_not_reparse_point(source_core_dir, true)
        .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;

    // Resolve Program Files strictly via SHGetKnownFolderPath (never env vars)
    let program_files =
        get_known_program_files_dir().map_err(|_| ElevationExitCode::SystemPathUnavailable)?;
    verify_handle_not_reparse_point(&program_files, true)
        .map_err(|e| classify_reparse_or(&e, ElevationExitCode::SystemPathUnavailable))?;

    let plan = plan_windows_service_dir_str(
        &program_files.to_string_lossy(),
        &source_core_dir.to_string_lossy(),
    )
    .map_err(|_| ElevationExitCode::InvalidArguments)?;

    // If installed under Program Files, verify existing directory permissions BEFORE reusing it.
    // Never touch permissions on user/portable folders outside Program Files.
    let (service_dir, manage_dedicated_dir) = if plan.use_existing_install_dir
        && !plan.is_dedicated_service_dir
    {
        let existing_sddl = read_dir_security_sddl(source_core_dir)
            .map_err(|e| classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed))?;
        verify_protected_dir_sddl(&existing_sddl, false, true)
            .map_err(|_| ElevationExitCode::DirectoryPermissionFailed)?;
        (source_core_dir.to_path_buf(), false)
    } else {
        (program_files.join(WINDOWS_DEDICATED_SERVICE_DIR_NAME), true)
    };

    let data_dir = service_dir.join(WINDOWS_SERVICE_DATA_SUBDIR_NAME);

    // Stop any running instance before replacing locked files
    let _ = stop_core_service();

    let mut touched_service = false;
    let setup_res = (|| -> Result<(), ElevationExitCode> {
        if manage_dedicated_dir {
            let _ = ensure_non_reparse_dir(&service_dir).map_err(|e| {
                classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed)
            })?;
            apply_and_verify_dir_security(&service_dir, SERVICE_DIR_SDDL, true).map_err(|e| {
                classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed)
            })?;
        } else {
            apply_and_verify_dir_security(&service_dir, SERVICE_DIR_SDDL, true).map_err(|e| {
                classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed)
            })?;
        }

        let _ = ensure_non_reparse_dir(&data_dir)
            .map_err(|e| classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed))?;
        apply_and_verify_dir_security(&data_dir, SERVICE_DATA_DIR_SDDL, false)
            .map_err(|e| classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed))?;

        let licenses_dir = service_dir.join("licenses");
        let _ = ensure_non_reparse_dir(&licenses_dir)
            .map_err(|e| classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed))?;
        apply_and_verify_dir_security(&licenses_dir, SERVICE_DIR_SDDL, true)
            .map_err(|e| classify_reparse_or(&e, ElevationExitCode::DirectoryPermissionFailed))?;

        let dst_core_exe = service_dir.join(CORE_BINARY_NAME);
        let dst_wintun_dll = service_dir.join("wintun.dll");

        if manage_dedicated_dir {
            copy_file_no_reparse(&source_core_exe, &dst_core_exe)
                .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;
        }

        if !staged_dll.is_empty() {
            copy_file_no_reparse(Path::new(staged_dll), &dst_wintun_dll)
                .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;
        } else if manage_dedicated_dir {
            let src_wintun = source_core_dir.join("wintun.dll");
            if !src_wintun.is_file() {
                return Err(ElevationExitCode::FileCopyFailed);
            }
            copy_file_no_reparse(&src_wintun, &dst_wintun_dll)
                .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;
        }

        if manage_dedicated_dir {
            let src_wd_dll = source_core_dir.join("WinDivert.dll");
            let src_wd_sys = source_core_dir.join("WinDivert64.sys");
            if src_wd_dll.is_file() && src_wd_sys.is_file() {
                copy_file_no_reparse(&src_wd_dll, &service_dir.join("WinDivert.dll"))
                    .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;
                copy_file_no_reparse(&src_wd_sys, &service_dir.join("WinDivert64.sys"))
                    .map_err(|e| classify_reparse_or(&e, ElevationExitCode::FileCopyFailed))?;
            }
        }

        for lic_name in [
            "LICENSE.txt",
            "NOTICE.txt",
            "WinDivert-LICENSE.txt",
            "Wintun-LICENSE.txt",
            "THIRD-PARTY-NOTICES.md",
        ] {
            for candidate_dir in [
                source_core_dir.join("licenses"),
                source_core_dir.to_path_buf(),
            ] {
                let src_lic = candidate_dir.join(lic_name);
                if src_lic.is_file()
                    && std::fs::metadata(&src_lic).is_ok_and(|m| m.len() <= 512 * 1024)
                {
                    let dst_lic = licenses_dir.join(lic_name);
                    if src_lic != dst_lic {
                        let _ = copy_file_no_reparse(&src_lic, &dst_lic);
                    }
                    break;
                }
            }
        }
        if !staged_lic.is_empty() && Path::new(staged_lic).is_file() {
            let _ = copy_file_no_reparse(
                Path::new(staged_lic),
                &licenses_dir.join("Wintun-LICENSE.txt"),
            );
        }

        // Verify SHA-256 on the DESTINATION files inside the protected directory AFTER copying
        let actual_core_sha =
            sha256_file(&dst_core_exe).map_err(|_| ElevationExitCode::HashMismatch)?;
        if actual_core_sha != expected_core_sha256 {
            return Err(ElevationExitCode::HashMismatch);
        }

        let actual_wintun_sha =
            sha256_file(&dst_wintun_dll).map_err(|_| ElevationExitCode::HashMismatch)?;
        if actual_wintun_sha != WINTUN_DLL_SHA256 {
            return Err(ElevationExitCode::HashMismatch);
        }

        let dst_wd_dll = service_dir.join("WinDivert.dll");
        let dst_wd_sys = service_dir.join("WinDivert64.sys");
        if file_attributes(&dst_wd_dll).is_some() || file_attributes(&dst_wd_sys).is_some() {
            let dll_sha = sha256_file(&dst_wd_dll).map_err(|_| ElevationExitCode::HashMismatch)?;
            let sys_sha = sha256_file(&dst_wd_sys).map_err(|_| ElevationExitCode::HashMismatch)?;
            if dll_sha != WINDIVERT_DLL_AMD64_SHA256 || sys_sha != WINDIVERT64_SYS_AMD64_SHA256 {
                return Err(ElevationExitCode::HashMismatch);
            }
        }

        install_rule_databases(&work_dir, &data_dir, &service_dir);

        let runtime_yaml = data_dir.join("runtime.yaml");
        let data_dir_str = data_dir.to_string_lossy().replace('\\', "/");
        let listen_str = listen_sock.to_string();
        let bootstrap_yaml = format!(
            "config:\n  mode: rule\n  data-dir: \"{data_dir_str}\"\n  on-unprivileged: degrade\napi:\n  enable: true\n  listen: \"{listen_str}\"\n  secret: \"{secret}\"\n  redact-logs: true\ninbounds:\n  - name: mixed-in\n    type: mixed\n    listen: 127.0.0.1:7890\noutbounds:\n  - name: DIRECT\n    type: direct\nroute:\n  - MATCH,DIRECT\n"
        );
        if let Some(attrs) = file_attributes(&runtime_yaml) {
            if (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
                return Err(ElevationExitCode::ReparsePointRejected);
            }
        }
        std::fs::write(&runtime_yaml, bootstrap_yaml.as_bytes())
            .map_err(|_| ElevationExitCode::ConfigWriteFailed)?;

        let bin_cmd = format!(
            "{} --service --service-name {} -d {} -c {}",
            quote_win_arg(&dst_core_exe.to_string_lossy()),
            CORE_SERVICE_NAME,
            quote_win_arg(&data_dir.to_string_lossy()),
            quote_win_arg(&runtime_yaml.to_string_lossy()),
        );

        unsafe {
            let scm = OpenSCManagerW(
                std::ptr::null(),
                std::ptr::null(),
                SC_MANAGER_CONNECT | SC_MANAGER_CREATE_SERVICE,
            );
            if scm.is_null() {
                return Err(ElevationExitCode::ServiceControlFailed);
            }
            let _scm_guard = ScmHandle(scm);
            let wname = wide_nul(CORE_SERVICE_NAME);
            let wdisp = wide_nul("Calibox Core Service");
            let wbin = wide_nul(&bin_cmd);
            let access = SERVICE_START
                | SERVICE_STOP
                | SERVICE_CHANGE_CONFIG
                | SERVICE_QUERY_STATUS
                | READ_CONTROL
                | WRITE_DAC;

            let created = CreateServiceW(
                scm,
                wname.as_ptr(),
                wdisp.as_ptr(),
                access,
                SERVICE_WIN32_OWN_PROCESS,
                SERVICE_DEMAND_START,
                SERVICE_ERROR_NORMAL,
                wbin.as_ptr(),
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                std::ptr::null(),
                std::ptr::null(),
                std::ptr::null(),
            );
            if created.is_null() {
                let err = std::io::Error::last_os_error();
                if err.raw_os_error() == Some(ERROR_SERVICE_EXISTS as i32) {
                    let svc = OpenServiceW(scm, wname.as_ptr(), access);
                    if svc.is_null() {
                        return Err(ElevationExitCode::ServiceControlFailed);
                    }
                    let svc_guard = ScmHandle(svc);
                    touched_service = true;
                    if ChangeServiceConfigW(
                        svc_guard.0,
                        SERVICE_WIN32_OWN_PROCESS,
                        SERVICE_DEMAND_START,
                        SERVICE_NO_CHANGE,
                        wbin.as_ptr(),
                        std::ptr::null(),
                        std::ptr::null_mut(),
                        std::ptr::null(),
                        std::ptr::null(),
                        std::ptr::null(),
                        wdisp.as_ptr(),
                    ) == 0
                    {
                        return Err(ElevationExitCode::ServiceControlFailed);
                    }
                    apply_and_verify_service_dacl(svc_guard.0, &user_sid)
                        .map_err(|_| ElevationExitCode::ServiceDaclFailed)?;
                } else {
                    return Err(ElevationExitCode::ServiceControlFailed);
                }
            } else {
                let created_guard = ScmHandle(created);
                touched_service = true;
                apply_and_verify_service_dacl(created_guard.0, &user_sid)
                    .map_err(|_| ElevationExitCode::ServiceDaclFailed)?;
            }
        }

        Ok(())
    })();

    if let Err(err) = setup_res {
        if touched_service {
            let _ = delete_core_service_if_present();
        }
        if manage_dedicated_dir
            && is_allowed_dedicated_service_removal_path_str(
                &program_files.to_string_lossy(),
                &service_dir.to_string_lossy(),
            )
        {
            let _ = remove_dir_tree_no_reparse(&service_dir);
        } else if is_allowed_install_service_data_removal_path_str(
            &program_files.to_string_lossy(),
            &data_dir.to_string_lossy(),
        ) {
            let _ = remove_dir_tree_no_reparse(&data_dir);
        }
        return Err(err);
    }

    Ok(())
}

pub fn run_windows_remove_service_elevated() -> Result<(), ElevationExitCode> {
    let prev_svc_exe = query_core_service_binary_path();
    delete_core_service_if_present().map_err(|_| ElevationExitCode::ServiceControlFailed)?;

    let program_files =
        get_known_program_files_dir().map_err(|_| ElevationExitCode::SystemPathUnavailable)?;
    verify_handle_not_reparse_point(&program_files, true)
        .map_err(|e| classify_reparse_or(&e, ElevationExitCode::SystemPathUnavailable))?;
    let pf_str = program_files.to_string_lossy();

    // 1. Remove dedicated `<ProgramFiles>\Calibox Service` if present and verified
    let dedicated_dir = program_files.join(WINDOWS_DEDICATED_SERVICE_DIR_NAME);
    if file_attributes(&dedicated_dir).is_some() {
        if !is_allowed_dedicated_service_removal_path_str(&pf_str, &dedicated_dir.to_string_lossy())
        {
            return Err(ElevationExitCode::InvalidArguments);
        }
        remove_dir_tree_no_reparse(&dedicated_dir)
            .map_err(|e| classify_reparse_or(&e, ElevationExitCode::DirectoryCleanupFailed))?;
    }

    // 2. If the service ran from `<ProgramFiles>\<InstallDir>\calibox-core.exe`, remove its `service-data` subdir
    if let Some(svc_exe) = prev_svc_exe {
        if let Some(svc_dir) = svc_exe.parent() {
            let install_data_dir = svc_dir.join(WINDOWS_SERVICE_DATA_SUBDIR_NAME);
            if file_attributes(&install_data_dir).is_some()
                && is_allowed_install_service_data_removal_path_str(
                    &pf_str,
                    &install_data_dir.to_string_lossy(),
                )
            {
                verify_handle_not_reparse_point(svc_dir, true).map_err(|e| {
                    classify_reparse_or(&e, ElevationExitCode::DirectoryCleanupFailed)
                })?;
                remove_dir_tree_no_reparse(&install_data_dir).map_err(|e| {
                    classify_reparse_or(&e, ElevationExitCode::DirectoryCleanupFailed)
                })?;
            }
        }
    }

    Ok(())
}

pub fn inspect_process_identity(pid: u32) -> Option<ProcessIdentity> {
    if pid == 0 {
        return None;
    }
    unsafe {
        let proc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if proc.is_null() {
            return None;
        }
        let _guard = WinHandle(proc);

        let mut exit_code = 0u32;
        if GetExitCodeProcess(proc, &mut exit_code) != 0 && exit_code != 259 {
            // 259 == STILL_ACTIVE; already terminated
            return None;
        }

        let mut buf = vec![0u16; 1024];
        let mut size = buf.len() as u32;
        if QueryFullProcessImageNameW(proc, 0, buf.as_mut_ptr(), &mut size) == 0 || size == 0 {
            return None;
        }
        let exe_path = String::from_utf16_lossy(&buf[..size as usize]);

        let mut creation = FileTime::default();
        let mut exit = FileTime::default();
        let mut kernel = FileTime::default();
        let mut user = FileTime::default();
        if GetProcessTimes(proc, &mut creation, &mut exit, &mut kernel, &mut user) == 0 {
            return None;
        }
        let start_ticks =
            ((creation.dw_high_date_time as u64) << 32) | (creation.dw_low_date_time as u64);
        if start_ticks == 0 {
            return None;
        }
        Some(ProcessIdentity {
            exe_path,
            start_ticks,
        })
    }
}

pub fn send_ctrl_break_in_helper_process(pid: u32) -> Result<(), String> {
    if pid == 0 {
        return Ok(());
    }
    unsafe {
        let _ = FreeConsole();
        if AttachConsole(pid) != 0 {
            let _ = SetConsoleCtrlHandler(std::ptr::null(), 1);
            let _ = GenerateConsoleCtrlEvent(CTRL_BREAK_EVENT, 0);
            let _ = FreeConsole();
        }
    }
    Ok(())
}

fn trigger_ctrl_break_child(pid: u32) {
    if let Ok(self_exe) = std::env::current_exe() {
        let _ = Command::new(self_exe)
            .args(["--windows-ctrl-break", &pid.to_string()])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .creation_flags(CREATE_NO_WINDOW)
            .status();
    }
}

pub async fn stop_process_gracefully(child: &mut Child, pid: u32) {
    if pid > 0 {
        tokio::task::spawn_blocking(move || trigger_ctrl_break_child(pid))
            .await
            .ok();
    }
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
    if !matches_expected_core_process(record, &live, true) {
        return;
    }
    unsafe {
        let proc = OpenProcess(
            PROCESS_TERMINATE | PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE,
            0,
            record.pid,
        );
        if proc.is_null() {
            return;
        }
        let _guard = WinHandle(proc);
        // Re-verify on the opened process handle to eliminate any PID reuse race
        let mut buf = vec![0u16; 1024];
        let mut size = buf.len() as u32;
        let mut creation = FileTime::default();
        let mut exit = FileTime::default();
        let mut kernel = FileTime::default();
        let mut user = FileTime::default();
        if QueryFullProcessImageNameW(proc, 0, buf.as_mut_ptr(), &mut size) == 0
            || size == 0
            || GetProcessTimes(proc, &mut creation, &mut exit, &mut kernel, &mut user) == 0
        {
            return;
        }
        let handle_identity = ProcessIdentity {
            exe_path: String::from_utf16_lossy(&buf[..size as usize]),
            start_ticks: ((creation.dw_high_date_time as u64) << 32)
                | (creation.dw_low_date_time as u64),
        };
        if !matches_expected_core_process(record, &handle_identity, true) {
            return;
        }

        trigger_ctrl_break_child(record.pid);
        if WaitForSingleObject(proc, 800) != WAIT_OBJECT_0 {
            let _ = TerminateProcess(proc, 1);
            let _ = WaitForSingleObject(proc, 1000);
        }
    }
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct WinInetSnapshot {
    pub proxy_enable: Option<u32>,
    pub proxy_server: Option<String>,
    pub proxy_override: Option<String>,
    pub auto_config_url: Option<String>,
}

fn open_internet_settings(write: bool) -> Result<RegKey, String> {
    let wide = wide_nul(INTERNET_SETTINGS_SUBKEY);
    let mut hkey: Hkey = std::ptr::null_mut();
    let access = if write {
        KEY_QUERY_VALUE | KEY_SET_VALUE
    } else {
        KEY_QUERY_VALUE
    };
    let rc = unsafe {
        if write {
            RegCreateKeyExW(
                HKEY_CURRENT_USER,
                wide.as_ptr(),
                0,
                std::ptr::null(),
                0,
                access,
                std::ptr::null(),
                &mut hkey,
                std::ptr::null_mut(),
            )
        } else {
            RegOpenKeyExW(HKEY_CURRENT_USER, wide.as_ptr(), 0, access, &mut hkey)
        }
    };
    if rc != 0 {
        return Err(format!(
            "RegOpenKeyExW(Internet Settings) failed (win32={rc})"
        ));
    }
    Ok(RegKey(hkey))
}

fn reg_read_dword(key: Hkey, name: &str) -> Option<u32> {
    let wname = wide_nul(name);
    let mut ty = 0u32;
    let mut val = 0u32;
    let mut len = size_of::<u32>() as u32;
    let rc = unsafe {
        RegQueryValueExW(
            key,
            wname.as_ptr(),
            std::ptr::null(),
            &mut ty,
            std::ptr::from_mut(&mut val).cast(),
            &mut len,
        )
    };
    if rc == 0 && ty == REG_DWORD && len == size_of::<u32>() as u32 {
        Some(val)
    } else {
        None
    }
}

fn reg_read_sz(key: Hkey, name: &str) -> Option<String> {
    let wname = wide_nul(name);
    let mut ty = 0u32;
    let mut len = 0u32;
    let rc = unsafe {
        RegQueryValueExW(
            key,
            wname.as_ptr(),
            std::ptr::null(),
            &mut ty,
            std::ptr::null_mut(),
            &mut len,
        )
    };
    if rc != 0 || ty != REG_SZ || len == 0 {
        return None;
    }
    let mut buf = vec![0u16; (len as usize).div_ceil(2)];
    let mut actual = (buf.len() * 2) as u32;
    let rc2 = unsafe {
        RegQueryValueExW(
            key,
            wname.as_ptr(),
            std::ptr::null(),
            &mut ty,
            buf.as_mut_ptr().cast(),
            &mut actual,
        )
    };
    if rc2 != 0 {
        return None;
    }
    let units = (actual as usize / 2).min(buf.len());
    let slice = &buf[..units];
    let end = slice.iter().position(|&c| c == 0).unwrap_or(slice.len());
    Some(String::from_utf16_lossy(&slice[..end]))
}

fn reg_write_dword(key: Hkey, name: &str, val: u32) -> Result<(), String> {
    let wname = wide_nul(name);
    let rc = unsafe {
        RegSetValueExW(
            key,
            wname.as_ptr(),
            0,
            REG_DWORD,
            std::ptr::from_ref(&val).cast(),
            size_of::<u32>() as u32,
        )
    };
    if rc != 0 {
        return Err(format!("RegSetValueExW({name}) failed (win32={rc})"));
    }
    Ok(())
}

fn reg_write_sz(key: Hkey, name: &str, val: &str) -> Result<(), String> {
    let wname = wide_nul(name);
    let wval = wide_nul(val);
    let rc = unsafe {
        RegSetValueExW(
            key,
            wname.as_ptr(),
            0,
            REG_SZ,
            wval.as_ptr().cast(),
            (wval.len() * 2) as u32,
        )
    };
    if rc != 0 {
        return Err(format!("RegSetValueExW({name}) failed (win32={rc})"));
    }
    Ok(())
}

fn reg_delete_val(key: Hkey, name: &str) {
    let wname = wide_nul(name);
    let rc = unsafe { RegDeleteValueW(key, wname.as_ptr()) };
    let _ = rc == ERROR_FILE_NOT_FOUND;
}

pub fn notify_wininet_changed() {
    unsafe {
        let _ = InternetSetOptionW(
            std::ptr::null_mut(),
            INTERNET_OPTION_SETTINGS_CHANGED,
            std::ptr::null(),
            0,
        );
        let _ = InternetSetOptionW(
            std::ptr::null_mut(),
            INTERNET_OPTION_REFRESH,
            std::ptr::null(),
            0,
        );
    }
}

pub fn snapshot_wininet() -> WinInetSnapshot {
    let Ok(key) = open_internet_settings(false) else {
        return WinInetSnapshot::default();
    };
    WinInetSnapshot {
        proxy_enable: reg_read_dword(key.0, "ProxyEnable"),
        proxy_server: reg_read_sz(key.0, "ProxyServer"),
        proxy_override: reg_read_sz(key.0, "ProxyOverride"),
        auto_config_url: reg_read_sz(key.0, "AutoConfigURL"),
    }
}

pub fn restore_wininet(snap: &WinInetSnapshot) {
    if let Ok(key) = open_internet_settings(true) {
        match snap.proxy_enable {
            Some(v) => {
                let _ = reg_write_dword(key.0, "ProxyEnable", v);
            }
            None => reg_delete_val(key.0, "ProxyEnable"),
        }
        match snap.proxy_server.as_deref() {
            Some(s) => {
                let _ = reg_write_sz(key.0, "ProxyServer", s);
            }
            None => reg_delete_val(key.0, "ProxyServer"),
        }
        match snap.proxy_override.as_deref() {
            Some(s) => {
                let _ = reg_write_sz(key.0, "ProxyOverride", s);
            }
            None => reg_delete_val(key.0, "ProxyOverride"),
        }
        match snap.auto_config_url.as_deref() {
            Some(s) => {
                let _ = reg_write_sz(key.0, "AutoConfigURL", s);
            }
            None => reg_delete_val(key.0, "AutoConfigURL"),
        }
        notify_wininet_changed();
    }
}

pub fn set_wininet_auto_proxy(pac_url: Option<&str>) -> Result<(), String> {
    let key = open_internet_settings(true)?;
    match pac_url {
        Some(url) => {
            reg_write_dword(key.0, "ProxyEnable", 0)?;
            reg_write_sz(key.0, "AutoConfigURL", url)?;
        }
        None => {
            reg_delete_val(key.0, "AutoConfigURL");
        }
    }
    notify_wininet_changed();
    Ok(())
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

    if let Ok(ipconfig_exe) = system32_tool("ipconfig.exe") {
        if let Ok(out) = Command::new(ipconfig_exe)
            .creation_flags(CREATE_NO_WINDOW)
            .output()
        {
            if out.status.success() {
                parse_ipconfig_windows(&String::from_utf8_lossy(&out.stdout), &mut set);
            }
        }
    }

    set.into_iter().map(|ip| ip.to_string()).collect()
}

pub fn format_proxy_env_command(port: u16) -> String {
    format!(
        "$env:HTTP_PROXY=\"http://127.0.0.1:{port}\"; $env:HTTPS_PROXY=\"http://127.0.0.1:{port}\"; $env:ALL_PROXY=\"socks5://127.0.0.1:{port}\""
    )
}

pub fn copy_text_to_clipboard(text: &str) -> Result<(), String> {
    let clip_exe = system32_tool("clip.exe")?;
    let mut child = Command::new(clip_exe)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .map_err(|e| format!("Failed to spawn clip.exe: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        use std::io::Write;
        let _ = stdin.write_all(text.as_bytes());
    }
    let status = child
        .wait()
        .map_err(|e| format!("Failed waiting for clip.exe: {e}"))?;
    if status.success() {
        Ok(())
    } else {
        Err("clip.exe failed".to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wide_nul_and_wide_ptr_roundtrip_utf16() {
        let null_str = unsafe { wide_ptr_to_string(std::ptr::null()) };
        assert!(null_str.is_empty());

        for sample in ["C:\\Program Files\\Calibox", "配置测试 🚀", ""] {
            let encoded = wide_nul(sample);
            assert_eq!(*encoded.last().unwrap(), 0u16);
            let decoded = unsafe { wide_ptr_to_string(encoded.as_ptr()) };
            assert_eq!(decoded, sample);
        }
    }

    #[test]
    fn quote_win_arg_follows_commandlinetoargvw_escaping_rules() {
        assert_eq!(quote_win_arg(""), "\"\"");
        assert_eq!(
            quote_win_arg("--windows-setup-service"),
            "--windows-setup-service"
        );
        assert_eq!(
            quote_win_arg(r"C:\Program Files\Calibox\calibox-core.exe"),
            r#""C:\Program Files\Calibox\calibox-core.exe""#
        );
        // Trailing backslashes before closing quote must be doubled
        assert_eq!(
            quote_win_arg(r"C:\Program Files\Calibox\"),
            r#""C:\Program Files\Calibox\\""#
        );
        // Embedded quote preceded by backslash
        assert_eq!(quote_win_arg(r#"a\"b"#), r#""a\\\"b""#);
    }

    #[test]
    fn parse_ipconfig_extracts_private_lan_ipv4_and_filters_special_ranges() {
        let sample = r#"
Windows IP Configuration

Ethernet adapter Ethernet:
   IPv4 Address. . . . . . . . . . . : 192.168.50.12(Preferred)
   Subnet Mask . . . . . . . . . . . : 255.255.255.0

Unknown adapter calibox0:
   IPv4 Address. . . . . . . . . . . : 172.19.0.1(Preferred)

Unknown adapter Loopback:
   IPv4 Address. . . . . . . . . . . : 127.0.0.1
   Autoconfiguration IPv4 Address. . : 169.254.10.20
   IP Address. . . . . . . . . . . . : 10.10.0.8
   IPv4 Address. . . . . . . . . . . : 198.18.0.1
   IPv4 Address. . . . . . . . . . . : 8.8.8.8
"#;
        let mut ips = BTreeSet::new();
        parse_ipconfig_windows(sample, &mut ips);
        let list: Vec<String> = ips.into_iter().map(|ip| ip.to_string()).collect();
        assert_eq!(list, vec!["10.10.0.8", "192.168.50.12"]);
    }

    #[test]
    fn formats_powershell_proxy_env_command() {
        let cmd = format_proxy_env_command(7890);
        assert!(cmd.contains("$env:HTTP_PROXY=\"http://127.0.0.1:7890\""));
        assert!(cmd.contains("$env:HTTPS_PROXY=\"http://127.0.0.1:7890\""));
        assert!(cmd.contains("$env:ALL_PROXY=\"socks5://127.0.0.1:7890\""));
    }
}
