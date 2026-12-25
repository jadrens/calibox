use std::collections::BTreeSet;
use std::ffi::{c_void, OsStr};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::os::windows::ffi::OsStrExt;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};
use serde::{Deserialize, Serialize};
use tokio::process::Child;
use uuid::Uuid;

use super::{is_valid_lan_ipv4, sha256_bytes, sha256_file, PlatformCapabilities};

pub const PLATFORM_NAME: &str = "windows";
pub const CORE_BINARY_NAME: &str = "calibox-core.exe";
pub const CORE_SERVICE_NAME: &str = "calibox-core";

const CREATE_NO_WINDOW: u32 = 0x0800_0000;
const WINTUN_URL: &str = "https://www.wintun.net/builds/wintun-0.14.1.zip";
const WINTUN_ZIP_SHA256: &str =
    "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51";
pub const WINTUN_DLL_AMD64_SHA256: &str =
    "e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce";

const INTERNET_SETTINGS_SUBKEY: &str =
    r"Software\Microsoft\Windows\CurrentVersion\Internet Settings";

type Handle = *mut c_void;
type Hkey = *mut c_void;
type ScHandle = *mut c_void;
type Bool = i32;

const HKEY_CURRENT_USER: Hkey = -2147483647isize as Hkey; // 0x80000001
const KEY_QUERY_VALUE: u32 = 0x0001;
const KEY_SET_VALUE: u32 = 0x0002;
const REG_SZ: u32 = 1;
const REG_DWORD: u32 = 4;
const ERROR_FILE_NOT_FOUND: u32 = 2;
const ERROR_SERVICE_EXISTS: u32 = 1073;
const ERROR_SERVICE_ALREADY_RUNNING: u32 = 1056;
const ERROR_SERVICE_NOT_ACTIVE: u32 = 1062;

const TOKEN_QUERY: u32 = 0x0008;
const TOKEN_USER_CLASS: u32 = 1;
const TOKEN_ELEVATION_CLASS: u32 = 20;

const SC_MANAGER_CONNECT: u32 = 0x0001;
const SC_MANAGER_CREATE_SERVICE: u32 = 0x0002;
const SERVICE_QUERY_STATUS: u32 = 0x0004;
const SERVICE_START: u32 = 0x0010;
const SERVICE_STOP: u32 = 0x0020;
const SERVICE_CHANGE_CONFIG: u32 = 0x0002;
const SERVICE_WIN32_OWN_PROCESS: u32 = 0x0000_0010;
const SERVICE_DEMAND_START: u32 = 0x0000_0003;
const SERVICE_ERROR_NORMAL: u32 = 0x0000_0001;
const SERVICE_NO_CHANGE: u32 = 0xffff_ffff;
const SERVICE_CONTROL_STOP: u32 = 0x0000_0001;
const SERVICE_STOPPED: u32 = 0x0000_0001;
const SERVICE_RUNNING: u32 = 0x0000_0004;
const SERVICE_START_PENDING: u32 = 0x0000_0002;

const SEE_MASK_NOCLOSEPROCESS: u32 = 0x0000_0040;
const SW_HIDE: i32 = 0;
const INFINITE: u32 = 0xffff_ffff;
const CTRL_BREAK_EVENT: u32 = 1;

const INTERNET_OPTION_SETTINGS_CHANGED: u32 = 39;
const INTERNET_OPTION_REFRESH: u32 = 37;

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
    fn WaitForSingleObject(handle: Handle, milliseconds: u32) -> u32;
    fn GetExitCodeProcess(process: Handle, exit_code: *mut u32) -> Bool;
    fn CloseHandle(object: Handle) -> Bool;
    fn LocalFree(mem: *mut c_void) -> *mut c_void;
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
    fn ConvertSidToStringSidW(sid: *mut c_void, string_sid: *mut *mut u16) -> Bool;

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
        load_order_group: *const u16,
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
    fn StartServiceW(service: ScHandle, num_args: u32, arg_vectors: *const *const u16) -> Bool;
    fn ControlService(service: ScHandle, control: u32, status: *mut ServiceStatus) -> Bool;
    fn QueryServiceStatus(service: ScHandle, status: *mut ServiceStatus) -> Bool;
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
        if !self.0.is_null() {
            unsafe {
                let _ = CloseHandle(self.0);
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
        let mut len = 0usize;
        while *wide_sid.add(len) != 0 {
            len += 1;
        }
        let sid_str = String::from_utf16_lossy(std::slice::from_raw_parts(wide_sid, len));
        let _ = LocalFree(wide_sid.cast());
        Ok(sid_str)
    }
}

pub fn has_wintun_dll(binary_path: &Path) -> bool {
    let Some(dir) = binary_path.parent() else {
        return false;
    };
    let dll = dir.join("wintun.dll");
    if !dll.is_file() {
        return false;
    }
    if std::env::consts::ARCH == "x86_64" {
        return sha256_file(&dll).is_ok_and(|h| h == WINTUN_DLL_AMD64_SHA256);
    }
    true
}

pub fn has_windivert_files(binary_path: &Path) -> bool {
    binary_path
        .parent()
        .is_some_and(|d| d.join("WinDivert.dll").is_file() && d.join("WinDivert64.sys").is_file())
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
        let deadline = Instant::now() + Duration::from_secs(6);
        while Instant::now() < deadline {
            if QueryServiceStatus(svc, &mut st) != 0 && st.current_state == SERVICE_STOPPED {
                return Ok(());
            }
            std::thread::sleep(Duration::from_millis(120));
        }
    }
    Ok(())
}

pub fn check_core_privileges(binary_path: &Path) -> PlatformCapabilities {
    let wintun_present = has_wintun_dll(binary_path);
    let windivert_present = has_windivert_files(binary_path);
    let elevated = is_current_process_elevated();
    let service_ready = can_control_core_service();

    let mut caps = Vec::new();
    if wintun_present {
        caps.push("wintun.dll".to_string());
    }
    if windivert_present {
        caps.push("WinDivert".to_string());
    }
    if elevated {
        caps.push("administrator".to_string());
    } else if service_ready {
        caps.push("service".to_string());
    }

    let privilege_ready = wintun_present && (elevated || service_ready);
    let hint = if !wintun_present && !(elevated || service_ready) {
        "Authorize to download official signed wintun.dll (wintun.net) and register the elevated calibox-core Windows service via UAC."
            .to_string()
    } else if !wintun_present {
        "Missing wintun.dll. Authorize to download official signed wintun.dll from wintun.net and install it beside calibox-core.exe."
            .to_string()
    } else if !(elevated || service_ready) {
        "Authorize to register the elevated calibox-core Windows service via UAC (the desktop UI remains unprivileged)."
            .to_string()
    } else {
        "Windows Wintun and elevated core service are ready.".to_string()
    };

    PlatformCapabilities {
        platform: PLATFORM_NAME,
        tun_supported: true,
        privilege_ready,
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
        let resp = client
            .get(WINTUN_URL)
            .send()
            .await
            .map_err(|e| format!("Failed to download official Wintun archive: {}", e.without_url()))?;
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

    let tar_exe = std::env::var_os("SystemRoot")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(r"C:\Windows"))
        .join("System32")
        .join("tar.exe");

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

    let arch_subdir = if std::env::consts::ARCH == "aarch64" {
        "arm64"
    } else {
        "amd64"
    };
    let dll_path = stage_dir
        .join("wintun")
        .join("bin")
        .join(arch_subdir)
        .join("wintun.dll");
    let lic_path = stage_dir.join("wintun").join("LICENSE.txt");

    if !dll_path.is_file() || !lic_path.is_file() {
        let _ = std::fs::remove_dir_all(&stage_dir);
        return Err("Extracted Wintun archive did not contain expected wintun.dll and LICENSE.txt".to_string());
    }
    if arch_subdir == "amd64" {
        let dll_sha = sha256_file(&dll_path)?;
        if dll_sha != WINTUN_DLL_AMD64_SHA256 {
            let _ = std::fs::remove_dir_all(&stage_dir);
            return Err(format!(
                "Extracted wintun.dll SHA-256 mismatch (expected {WINTUN_DLL_AMD64_SHA256}, got {dll_sha})"
            ));
        }
    }

    Ok((stage_dir, dll_path, lic_path))
}

fn run_elevated_self(args: &[String]) -> Result<(), String> {
    let self_exe = std::env::current_exe()
        .map_err(|e| format!("Failed to determine current executable path: {e}"))?;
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
            h_icon_or_monitor: std::ptr::null_mut(),
            h_process: std::ptr::null_mut(),
        };

        if ShellExecuteExW(&mut info) == 0 {
            return Err("UAC elevation was cancelled or denied.".to_string());
        }
        if !info.h_process.is_null() {
            let proc_guard = WinHandle(info.h_process);
            let _ = WaitForSingleObject(proc_guard.0, INFINITE);
            let mut code = 1u32;
            if GetExitCodeProcess(proc_guard.0, &mut code) == 0 || code != 0 {
                return Err(format!("Elevated service setup exited with code {code}."));
            }
        }
    }
    Ok(())
}

pub fn elevate_core_privileges(
    binary_path: &Path,
    listen_addr: &str,
    api_secret: &str,
) -> Result<PlatformCapabilities, String> {
    if !binary_path.is_file() {
        return Err("calibox-core.exe was not found.".to_string());
    }

    let user_sid = current_user_sid_string()?;
    let staged = if !has_wintun_dll(binary_path) {
        Some(download_and_stage_official_wintun()?)
    } else {
        None
    };

    let secret_dir = std::env::temp_dir().join(format!("calibox-svc-bootstrap-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&secret_dir)
        .map_err(|e| format!("Failed to create temporary bootstrap dir: {e}"))?;
    let secret_file = secret_dir.join("secret.txt");
    std::fs::write(&secret_file, api_secret.as_bytes())
        .map_err(|e| format!("Failed to stage bootstrap token: {e}"))?;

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
        listen_addr.to_string(),
        secret_file.to_string_lossy().to_string(),
        user_sid,
        dll_arg,
        lic_arg,
    ];

    let res = if is_current_process_elevated() {
        run_windows_setup_service_elevated(&args[1..])
    } else {
        run_elevated_self(&args)
    };

    let _ = std::fs::remove_dir_all(&secret_dir);
    if let Some((stage_dir, _, _)) = staged {
        let _ = std::fs::remove_dir_all(&stage_dir);
    }

    res?;
    Ok(check_core_privileges(binary_path))
}

fn system32_tool(name: &str) -> PathBuf {
    std::env::var_os("SystemRoot")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(r"C:\Windows"))
        .join("System32")
        .join(name)
}

pub fn run_windows_setup_service_elevated(args: &[String]) -> Result<(), String> {
    if args.len() < 6 {
        return Err("Invalid arguments for --windows-setup-service".to_string());
    }
    let core_exe = PathBuf::from(&args[0]);
    let listen_addr = args[1].trim();
    let secret_file = PathBuf::from(&args[2]);
    let user_sid = args[3].trim();
    let staged_dll = args[4].trim();
    let staged_lic = args[5].trim();

    if !core_exe.is_file() {
        return Err("calibox-core.exe does not exist".to_string());
    }
    let secret = std::fs::read_to_string(&secret_file)
        .unwrap_or_default()
        .trim()
        .to_string();
    let _ = std::fs::remove_file(&secret_file);

    let core_dir = core_exe
        .parent()
        .ok_or_else(|| "Invalid core directory".to_string())?;

    // 1. Install staged official Wintun DLL + license into core directory if provided
    if !staged_dll.is_empty() {
        std::fs::copy(staged_dll, core_dir.join("wintun.dll"))
            .map_err(|e| format!("Failed to install wintun.dll: {e}"))?;
    }
    if !staged_lic.is_empty() {
        let _ = std::fs::copy(staged_lic, core_dir.join("Wintun-LICENSE.txt"));
    }

    // 2. Restrict core directory write permissions strictly to SYSTEM and Administrators
    let icacls = system32_tool("icacls.exe");
    let _ = Command::new(&icacls)
        .arg(core_dir)
        .args([
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:(OI)(CI)F",
            "*S-1-5-32-544:(OI)(CI)F",
            "*S-1-5-32-545:(OI)(CI)RX",
        ])
        .creation_flags(CREATE_NO_WINDOW)
        .status();

    // 3. Prepare admin-only %ProgramData%\Calibox\service runtime directory
    let program_data = std::env::var_os("ProgramData")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(r"C:\ProgramData"));
    let svc_dir = program_data.join("Calibox").join("service");
    std::fs::create_dir_all(&svc_dir)
        .map_err(|e| format!("Failed to create ProgramData service dir: {e}"))?;
    let _ = Command::new(&icacls)
        .arg(&svc_dir)
        .args([
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:(OI)(CI)F",
            "*S-1-5-32-544:(OI)(CI)F",
        ])
        .creation_flags(CREATE_NO_WINDOW)
        .status();

    let runtime_yaml = svc_dir.join("runtime.yaml");
    let svc_dir_str = svc_dir.to_string_lossy().replace('\\', "/");
    let bootstrap_yaml = format!(
        "config:\n  mode: rule\n  data-dir: \"{svc_dir_str}\"\n  on-unprivileged: degrade\napi:\n  enable: true\n  listen: \"{listen_addr}\"\n  secret: \"{secret}\"\n  redact-logs: true\ninbounds:\n  - name: mixed-in\n    type: mixed\n    listen: 127.0.0.1:7890\noutbounds:\n  - name: DIRECT\n    type: direct\nroute:\n  - MATCH,DIRECT\n"
    );
    std::fs::write(&runtime_yaml, bootstrap_yaml.as_bytes())
        .map_err(|e| format!("Failed to write service bootstrap runtime.yaml: {e}"))?;

    // 4. Register or update calibox-core Windows Service
    let _ = stop_core_service();
    let bin_cmd = format!(
        "{} --service --service-name {} -d {} -c {}",
        quote_win_arg(&core_exe.to_string_lossy()),
        CORE_SERVICE_NAME,
        quote_win_arg(&svc_dir.to_string_lossy()),
        quote_win_arg(&runtime_yaml.to_string_lossy()),
    );

    unsafe {
        let scm = OpenSCManagerW(
            std::ptr::null(),
            std::ptr::null(),
            SC_MANAGER_CONNECT | SC_MANAGER_CREATE_SERVICE,
        );
        if scm.is_null() {
            return Err(format!(
                "OpenSCManagerW(CREATE_SERVICE) failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let _scm_guard = ScmHandle(scm);
        let wname = wide_nul(CORE_SERVICE_NAME);
        let wdisp = wide_nul("Calibox Core Service");
        let wbin = wide_nul(&bin_cmd);

        let created = CreateServiceW(
            scm,
            wname.as_ptr(),
            wdisp.as_ptr(),
            SERVICE_START | SERVICE_STOP | SERVICE_CHANGE_CONFIG | SERVICE_QUERY_STATUS,
            SERVICE_WIN32_OWN_PROCESS,
            SERVICE_DEMAND_START,
            SERVICE_ERROR_NORMAL,
            wbin.as_ptr(),
            std::ptr::null(),
            std::ptr::null_mut(),
            std::ptr::null(),
            std::ptr::null(),
            std::ptr::null(),
        );
        if created.is_null() {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(ERROR_SERVICE_EXISTS as i32) {
                let svc = OpenServiceW(
                    scm,
                    wname.as_ptr(),
                    SERVICE_CHANGE_CONFIG | SERVICE_QUERY_STATUS,
                );
                if svc.is_null() {
                    return Err(format!(
                        "OpenServiceW(CHANGE_CONFIG) failed: {}",
                        std::io::Error::last_os_error()
                    ));
                }
                let _svc_guard = ScmHandle(svc);
                if ChangeServiceConfigW(
                    svc,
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
                    return Err(format!(
                        "ChangeServiceConfigW failed: {}",
                        std::io::Error::last_os_error()
                    ));
                }
            } else {
                return Err(format!("CreateServiceW failed: {err}"));
            }
        } else {
            let _created_guard = ScmHandle(created);
        }
    }

    // 5. Grant current user SID Start/Stop/Query/ParamChange (RPWPCR) without ChangeConfig (DC)
    if user_sid.starts_with("S-1-5-")
        && user_sid
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-')
    {
        let sddl = format!(
            "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWRPWPLOCRRC;;;{user_sid})"
        );
        let sc_exe = system32_tool("sc.exe");
        let _ = Command::new(&sc_exe)
            .args(["sdset", CORE_SERVICE_NAME, &sddl])
            .creation_flags(CREATE_NO_WINDOW)
            .status();
    }

    Ok(())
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

pub fn is_process_alive(pid: u32) -> bool {
    Command::new("tasklist")
        .args(["/FI", &format!("PID eq {pid}"), "/NH"])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).contains(&pid.to_string()))
        .unwrap_or(false)
}

pub fn kill_pid_gracefully(pid: u32) {
    trigger_ctrl_break_child(pid);
    std::thread::sleep(Duration::from_millis(600));
    if is_process_alive(pid) {
        let _ = Command::new("taskkill")
            .args(["/PID", &pid.to_string(), "/F"])
            .creation_flags(CREATE_NO_WINDOW)
            .status();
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
        return Err(format!("RegOpenKeyExW(Internet Settings) failed (win32={rc})"));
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

pub fn copy_text_to_clipboard(text: &str) -> Result<(), String> {
    let clip_exe = system32_tool("clip.exe");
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
