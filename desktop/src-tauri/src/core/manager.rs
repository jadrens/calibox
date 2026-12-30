use chrono::Utc;
use serde::{Deserialize, Serialize};
use serde_yaml_ng::Value;
use std::collections::HashMap;
use std::fs::OpenOptions;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, SystemTime};
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::{AsyncBufReadExt, AsyncRead};
use tokio::process::Command as AsyncCommand;
use uuid::Uuid;

use crate::core::compiler::{
    compile_profile_and_check_yaml_for_os, compile_validation_yaml, controller_base_url,
    controller_http_client, needs_profile_conversion, profile_wants_tun,
};
use crate::core::release;
use crate::error::{AppError, AppResult};
use crate::i18n::{tr, Language};
use crate::platform;
use crate::profile::store as profile_store;
use crate::settings::write_private_file_sync;
use crate::state::{
    AddedNodes, AppState, ControllerConfig, ControllerSource, CoreRunState, CoreStatus,
    CoreStatusEvent, CoreUpdate, GeodataDownload, LogTailResult, TunPrivilegeRequest,
};

const MAX_LOG_SIZE_BYTES: u64 = 10 * 1024 * 1024;
const ROTATE_KEEP_BYTES: u64 = 512 * 1024;
const GEO_SAMPLE_EDGE_BYTES: usize = 8 * 1024;
const CHECK_CACHE_CAP: usize = 16;
pub(crate) const AUTO_RESTART_BACKOFFS: [Duration; 3] = [
    Duration::from_secs(1),
    Duration::from_secs(2),
    Duration::from_secs(4),
];
const AUTO_RESTART_STABLE_RESET_SECS: i64 = 60;

pub fn resolve_binary_for_state(custom_path: Option<&str>) -> Result<PathBuf, String> {
    let exe_dir = std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(Path::to_path_buf));
    platform::resolve_core_binary(exe_dir.as_deref(), custom_path)
}

/// The core that comes with the app or was downloaded, which can be newer than the authorized copy.
pub fn bundled_binary_for_state(custom_path: Option<&str>) -> Result<PathBuf, String> {
    if cfg!(not(target_os = "linux")) {
        return resolve_binary_for_state(custom_path);
    }
    let exe_dir = std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(Path::to_path_buf));
    platform::find_core_binary(exe_dir.as_deref(), custom_path)
}

fn differs(a: &Path, b: &Path) -> bool {
    match (
        platform::sha256_file_cached(a),
        platform::sha256_file_cached(b),
    ) {
        (Ok(a), Ok(b)) => a != b,
        _ => false,
    }
}

async fn core_label(path: &Path) -> String {
    let version = probe_core_version(path).await.unwrap_or_default();
    let hash = platform::sha256_file_cached(path).unwrap_or_default();
    format!("{version} ({})", hash.get(..8).unwrap_or_default())
}

/// Compares the core in use with the one in the app. Only Linux keeps a copy outside the package.
pub async fn core_update(state: &AppState) -> Option<CoreUpdate> {
    static ASKED: AtomicBool = AtomicBool::new(false);
    if cfg!(not(target_os = "linux")) {
        return None;
    }
    let custom = state.settings.lock().await.core_binary_path.clone();
    let bundled = bundled_binary_for_state(custom.as_deref()).ok()?;
    let used = resolve_binary_for_state(custom.as_deref()).ok()?;
    let running = {
        let status = state.core_status.lock().await;
        (status.state == CoreRunState::Running)
            .then(|| status.binary_path.clone().map(PathBuf::from))
            .flatten()
    };
    let (old, needs_password) = tokio::task::spawn_blocking({
        let bundled = bundled.clone();
        move || {
            if differs(&used, &bundled) {
                return Some((used, true));
            }
            running
                .filter(|path| differs(path, &bundled))
                .map(|path| (path, false))
        }
    })
    .await
    .ok()??;
    Some(CoreUpdate {
        current: core_label(&old).await,
        next: core_label(&bundled).await,
        needs_password,
        asked: ASKED.swap(true, Ordering::Relaxed),
    })
}

/// Uses the newest core from the internet, or the one of the app.
pub async fn change_core(
    app: &AppHandle,
    state: &AppState,
    download: bool,
) -> AppResult<CoreStatus> {
    let _maintenance = state.enter_core_maintenance();
    let ready = crate::tun::get_tun_status(state).await.privilege_ready;
    if download {
        let mut last = 0;
        release::install(state, |done, total| {
            let percent = done * 100 / total.max(1);
            if percent != last {
                last = percent;
                let _ = app.emit("core-download", percent);
            }
        })
        .await?;
    } else {
        release::forget(&state.paths)?;
    }
    // The Windows service has a copy of the core, which needs permission to be replaced.
    if cfg!(windows) && ready && !crate::tun::get_tun_status(state).await.privilege_ready {
        crate::tun::prepare_tun_privilege(app, state).await?;
    }
    let status = update_core(app, state).await?;
    release::clean(&state.paths);
    Ok(status)
}

pub async fn update_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let _maintenance = state.enter_core_maintenance();
    if core_update(state).await.is_some_and(|u| u.needs_password) {
        crate::tun::prepare_tun_privilege(app, state).await?;
    }
    if state.core_status.lock().await.state == CoreRunState::Running {
        return restart_core(app, state).await;
    }
    Ok(state.core_status.lock().await.clone())
}

fn emit_core_status(app: &AppHandle, status: &CoreStatus) {
    let _ = app.emit(
        "core-status-changed",
        CoreStatusEvent {
            status: status.clone(),
        },
    );
}

fn log_rotate_lock() -> &'static std::sync::Mutex<()> {
    static LOCK: OnceLock<std::sync::Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| std::sync::Mutex::new(()))
}

fn open_core_log_for_append(path: &Path) -> std::io::Result<std::fs::File> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)?;
        }
    }
    let mut opts = OpenOptions::new();
    opts.create(true).append(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        opts.share_mode(0x0000_0001 | 0x0000_0002 | 0x0000_0004);
    }
    opts.open(path)
}

fn open_shared_read_write(
    path: &Path,
    create: bool,
    truncate: bool,
) -> std::io::Result<std::fs::File> {
    let mut opts = OpenOptions::new();
    opts.read(!truncate)
        .write(true)
        .create(create)
        .truncate(truncate);
    #[cfg(unix)]
    if create {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        opts.share_mode(0x0000_0001 | 0x0000_0002 | 0x0000_0004);
    }
    opts.open(path)
}

fn write_archive_backup(backup_path: &Path, bytes: &[u8]) {
    if write_private_file_sync(backup_path, bytes).is_ok() {
        return;
    }
    if let Ok(mut backup) = open_shared_read_write(backup_path, true, true) {
        let _ = backup.write_all(bytes);
        let _ = backup.flush();
    }
}

fn align_tail_split(buf: &[u8], keep_target: usize) -> usize {
    if buf.len() <= keep_target {
        return 0;
    }
    let raw = buf.len() - keep_target;
    match buf[raw..].iter().position(|&b| b == b'\n') {
        Some(rel) if raw + rel + 1 < buf.len() => raw + rel + 1,
        _ => raw,
    }
}

fn rotate_log_with_limits(path: &Path, max_bytes: u64, keep_bytes: u64) {
    let Ok(meta) = std::fs::metadata(path) else {
        return;
    };
    if meta.len() <= max_bytes {
        return;
    }

    let _guard = log_rotate_lock().lock().unwrap_or_else(|e| e.into_inner());
    let backup = path.with_extension("log.old");
    let Ok(mut file) = open_shared_read_write(path, false, false) else {
        let _ = std::fs::rename(path, backup);
        return;
    };
    let len1 = match file.metadata() {
        Ok(m) if m.len() > max_bytes => m.len(),
        _ => return,
    };

    let keep_target = (keep_bytes.min(max_bytes / 2).max(1)) as usize;
    let window_len = len1.min(max_bytes) as usize;
    let window_start = len1 - (window_len as u64);
    if file.seek(SeekFrom::Start(window_start)).is_err() {
        return;
    }
    let mut window = vec![0u8; window_len];
    if file.read_exact(&mut window).is_err() {
        return;
    }

    let split = align_tail_split(&window, keep_target);
    write_archive_backup(&backup, &window[..split]);

    let mut kept = window[split..].to_vec();
    if let Ok(meta2) = file.metadata() {
        if meta2.len() > len1 {
            let added = (meta2.len() - len1).min(keep_target as u64) as usize;
            let read_from = meta2.len() - (added as u64);
            let mut extra = vec![0u8; added];
            if file.seek(SeekFrom::Start(read_from)).is_ok() && file.read_exact(&mut extra).is_ok()
            {
                kept.extend_from_slice(&extra);
                if kept.len() > max_bytes as usize {
                    let trim = align_tail_split(&kept, keep_target);
                    kept.drain(..trim);
                }
            }
        }
    }

    if file.seek(SeekFrom::Start(0)).is_ok() && file.write_all(&kept).is_ok() {
        let _ = file.set_len(kept.len() as u64);
        let _ = file.flush();
    }
}

fn rotate_log_if_needed(path: &Path) {
    rotate_log_with_limits(path, MAX_LOG_SIZE_BYTES, ROTATE_KEEP_BYTES);
}

type CoreVersionCache = HashMap<PathBuf, (u64, Option<SystemTime>, String)>;

fn core_version_cache() -> &'static std::sync::Mutex<CoreVersionCache> {
    static CACHE: OnceLock<std::sync::Mutex<CoreVersionCache>> = OnceLock::new();
    CACHE.get_or_init(|| std::sync::Mutex::new(HashMap::new()))
}

pub async fn probe_core_version(binary_path: &Path) -> Option<String> {
    let bin = binary_path.to_path_buf();
    tokio::task::spawn_blocking(move || {
        let key = std::fs::canonicalize(&bin).unwrap_or_else(|_| bin.clone());
        let meta = std::fs::metadata(&key).ok();
        let stamp = meta.map(|m| (m.len(), m.modified().ok()));
        if let Some((len, mtime)) = stamp {
            if let Ok(cache) = core_version_cache().lock() {
                if let Some((cached_len, cached_mtime, ver)) = cache.get(&key) {
                    if *cached_len == len && *cached_mtime == mtime {
                        return Some(ver.clone());
                    }
                }
            }
        }

        let mut cmd = Command::new(&bin);
        cmd.arg("-V");
        platform::configure_std_command(&mut cmd);
        let out = cmd.output().ok()?;
        if !out.status.success() {
            return None;
        }
        let text = String::from_utf8_lossy(&out.stdout).trim().to_string();
        let resolved = if text.is_empty() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            if err.is_empty() {
                None
            } else {
                Some(err)
            }
        } else {
            Some(text)
        }?;

        if let Some((len, mtime)) = stamp {
            if let Ok(mut cache) = core_version_cache().lock() {
                if cache.len() >= 32 {
                    cache.clear();
                }
                cache.insert(key, (len, mtime, resolved.clone()));
            }
        }
        Some(resolved)
    })
    .await
    .ok()
    .flatten()
}

pub async fn convert_profile_if_needed(state: &AppState, raw_content: &str) -> AppResult<String> {
    let (auto_convert, custom_path) = {
        let s = state.settings.lock().await;
        (s.auto_convert_clash_profiles, s.core_binary_path.clone())
    };
    if !auto_convert {
        return Ok(raw_content.to_string());
    }

    let raw_owned = raw_content.to_string();
    let tmp_dir = state.paths.work_dir.join("tmp");
    let prep =
        tokio::task::spawn_blocking(move || -> AppResult<Option<(PathBuf, PathBuf, PathBuf)>> {
            if !needs_profile_conversion(&raw_owned) {
                return Ok(None);
            }
            let binary =
                resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;
            std::fs::create_dir_all(&tmp_dir)?;
            let id = Uuid::new_v4();
            let in_path = tmp_dir.join(format!("convert-in-{id}.tmp"));
            let out_path = tmp_dir.join(format!("convert-out-{id}.yaml"));
            write_private_file_sync(&in_path, raw_owned.as_bytes())?;
            Ok(Some((binary, in_path, out_path)))
        })
        .await
        .map_err(|e| AppError::Core(format!("Profile conversion task failed: {e}")))??;

    let Some((binary, in_path, out_path)) = prep else {
        return Ok(raw_content.to_string());
    };

    let mut cmd = AsyncCommand::new(&binary);
    cmd.args(["convert", "--from", "auto", "-o"])
        .arg(&out_path)
        .arg("--work-dir")
        .arg(&state.paths.work_dir)
        .arg(&in_path);
    platform::configure_tokio_command(&mut cmd);
    let output = cmd.output().await;

    let result = match output {
        Ok(o) if o.status.success() => {
            let converted = tokio::fs::read_to_string(&out_path).await?;
            Ok(converted)
        }
        Ok(o) => {
            let stderr = String::from_utf8_lossy(&o.stderr).trim().to_string();
            Err(AppError::Core(format!(
                "calibox-core convert failed: {stderr}"
            )))
        }
        Err(e) => Err(AppError::Core(format!(
            "Failed to run calibox-core convert: {e}"
        ))),
    };

    let _ = tokio::fs::remove_file(&in_path).await;
    let _ = tokio::fs::remove_file(&out_path).await;
    result
}

/// Adds the nodes of share links with `calibox-core add-nodes`, which drops the comments.
pub async fn add_nodes_to_yaml(
    state: &AppState,
    yaml: &str,
    links: &str,
) -> AppResult<(String, AddedNodes)> {
    let custom_path = state.settings.lock().await.core_binary_path.clone();
    let tmp_dir = state.paths.work_dir.join("tmp");
    let id = Uuid::new_v4();
    let path = |name: &str| tmp_dir.join(format!("nodes-{name}-{id}.tmp"));
    let (config, links_file, out) = (path("config"), path("links"), path("out"));
    let files = [
        (config.clone(), yaml.to_string()),
        (links_file.clone(), links.to_string()),
    ];
    let binary = tokio::task::spawn_blocking(move || -> AppResult<PathBuf> {
        let binary = resolve_binary_for_state(custom_path.as_deref()).map_err(AppError::Core)?;
        std::fs::create_dir_all(&tmp_dir)?;
        for (path, text) in &files {
            write_private_file_sync(path, text.as_bytes())?;
        }
        Ok(binary)
    })
    .await
    .map_err(|e| AppError::Core(format!("Adding nodes failed: {e}")))?;

    let result = async {
        let mut cmd = AsyncCommand::new(binary?);
        cmd.args(["add-nodes", "--json", "-o"])
            .args([&out, &config, &links_file]);
        platform::configure_tokio_command(&mut cmd);
        let output = cmd.output().await?;
        if !output.status.success() {
            return Err(AppError::Core(check_error_detail(
                &String::from_utf8_lossy(&output.stderr),
                "",
            )));
        }
        // The core may write log lines before the result.
        let stdout = String::from_utf8_lossy(&output.stdout);
        let json = stdout.lines().rfind(|line| line.starts_with('{'));
        let added = serde_json::from_str(json.unwrap_or_default())?;
        Ok((tokio::fs::read_to_string(&out).await?, added))
    }
    .await;
    for file in [&config, &links_file, &out] {
        let _ = tokio::fs::remove_file(file).await;
    }
    result
}

/// Keeps the error of `calibox-core --check` and drops the log lines and warnings printed before it.
fn check_error_detail(stderr: &str, stdout: &str) -> String {
    let text = if stderr.trim().is_empty() {
        stdout
    } else {
        stderr
    };
    let lines: Vec<&str> = text.lines().map(str::trim).collect();
    let Some(start) = lines.iter().rposition(|line| line.starts_with("Error: ")) else {
        return lines
            .into_iter()
            .filter(|line| {
                !line.is_empty() && !line.contains("WARN") && !line.starts_with("Warnings (")
            })
            .collect::<Vec<_>>()
            .join("\n");
    };
    lines[start..]
        .iter()
        .filter(|line| !line.is_empty() && **line != "Caused by:")
        .map(|line| {
            let line = line.trim_start_matches("Error: ");
            match line.split_once(": ") {
                Some((index, rest)) if index.parse::<u32>().is_ok() => rest,
                _ => line,
            }
        })
        .collect::<Vec<_>>()
        .join(": ")
}

/// Reads the progress of a database download from a log line of the core.
fn geodata_download(line: &str) -> Option<GeodataDownload> {
    let (_, fields) = line.split_once("downloading a missing database")?;
    let field = |name: &str| {
        fields
            .split_whitespace()
            .find_map(|field| field.strip_prefix(name)?.strip_prefix('='))
            .map(|value| value.trim_matches('"'))
    };
    let number = |name| field(name).and_then(|value| value.parse().ok());
    Some(GeodataDownload {
        name: field("file")?.to_string(),
        received: number("received").unwrap_or(0),
        total: number("total").unwrap_or(0),
    })
}

/// Reads the name of a database that finished installing from a log line of the core.
fn geodata_installed(line: &str) -> Option<&str> {
    let (_, fields) = line.split_once("database installed")?;
    fields
        .split_whitespace()
        .find_map(|field| field.strip_prefix("file="))
        .map(|value| value.trim_matches('"'))
        .filter(|value| !value.is_empty())
}

pub(crate) fn current_geodata_download(state: &AppState) -> Option<GeodataDownload> {
    state
        .geodata_download
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

fn update_geodata_state(
    slot: &std::sync::Mutex<Option<GeodataDownload>>,
    next: Option<GeodataDownload>,
) -> Option<Option<GeodataDownload>> {
    let mut guard = slot.lock().unwrap_or_else(|e| e.into_inner());
    if *guard == next {
        return None;
    }
    *guard = next.clone();
    Some(next)
}

pub(crate) fn set_geodata_download(
    app: &AppHandle,
    state: &AppState,
    progress: Option<GeodataDownload>,
) {
    if let Some(payload) = update_geodata_state(&state.geodata_download, progress) {
        let _ = app.emit("geodata-download", payload);
    }
}

/// Incrementally scans newly appended complete lines in `log_path` starting at `*offset`
/// for rule database download progress or completion.
fn scan_core_log_geodata(
    log_path: &Path,
    offset: &mut u64,
) -> (Option<Option<GeodataDownload>>, bool) {
    let Ok(mut file) = std::fs::File::open(log_path) else {
        return (None, false);
    };
    let Ok(len) = file.metadata().map(|m| m.len()) else {
        return (None, false);
    };
    if len < *offset {
        *offset = 0;
    }
    if len == *offset {
        return (None, false);
    }
    let read_len = (len - *offset).min(256 * 1024) as usize;
    if file.seek(SeekFrom::Start(*offset)).is_err() {
        return (None, false);
    }
    let mut buf = vec![0u8; read_len];
    if file.read_exact(&mut buf).is_err() {
        return (None, false);
    }
    let Some(last_nl) = buf.iter().rposition(|&b| b == b'\n') else {
        return (None, false);
    };
    let complete = &buf[..=last_nl];
    *offset += complete.len() as u64;

    let mut latest: Option<Option<GeodataDownload>> = None;
    let mut saw_activity = false;
    for line in String::from_utf8_lossy(complete).lines() {
        if let Some(progress) = geodata_download(line) {
            saw_activity = true;
            latest = Some(Some(progress));
        } else if geodata_installed(line).is_some() {
            saw_activity = true;
            latest = Some(None);
        }
    }
    (latest, saw_activity)
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct GeoFileStamp {
    slot: String,
    exists: bool,
    len: u64,
    mtime_nanos: Option<u128>,
    sample_sha256: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CoreCheckStamp {
    work_dir: String,
    extra_data_dir: Option<String>,
    config_sha256: String,
    binary_path: String,
    binary_sha256: String,
    geo_files: Vec<GeoFileStamp>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct CoreCheckCacheFile {
    entries: Vec<CoreCheckStamp>,
}

fn check_cache_lock() -> &'static std::sync::Mutex<()> {
    static LOCK: OnceLock<std::sync::Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| std::sync::Mutex::new(()))
}

fn canonical_or_lossy(path: &Path) -> String {
    std::fs::canonicalize(path)
        .unwrap_or_else(|_| path.to_path_buf())
        .to_string_lossy()
        .to_string()
}

fn sample_file_edge_sha256(path: &Path, len: u64) -> Option<String> {
    let mut file = std::fs::File::open(path).ok()?;
    let head_len = (len.min(GEO_SAMPLE_EDGE_BYTES as u64)) as usize;
    let mut sample = vec![0u8; head_len];
    file.read_exact(&mut sample).ok()?;
    if len > GEO_SAMPLE_EDGE_BYTES as u64 {
        let tail_start = len.saturating_sub(GEO_SAMPLE_EDGE_BYTES as u64);
        let tail_len = (len - tail_start) as usize;
        let mut tail = vec![0u8; tail_len];
        file.seek(SeekFrom::Start(tail_start)).ok()?;
        file.read_exact(&mut tail).ok()?;
        sample.extend_from_slice(&tail);
    }
    Some(platform::sha256_bytes(&sample))
}

fn fingerprint_geo_slot(slot: String, path: &Path) -> GeoFileStamp {
    match std::fs::metadata(path) {
        Ok(meta) if meta.is_file() => {
            let len = meta.len();
            let mtime_nanos = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(SystemTime::UNIX_EPOCH).ok())
                .map(|d| d.as_nanos());
            GeoFileStamp {
                slot,
                exists: true,
                len,
                mtime_nanos,
                sample_sha256: sample_file_edge_sha256(path, len),
            }
        }
        _ => GeoFileStamp {
            slot,
            exists: false,
            len: 0,
            mtime_nanos: None,
            sample_sha256: None,
        },
    }
}

fn compute_core_check_stamp(
    work_dir: &Path,
    extra_data_dir: Option<&Path>,
    binary: &Path,
    compiled_yaml: &str,
) -> Result<CoreCheckStamp, String> {
    let binary_sha256 = platform::sha256_file_cached(binary)?;
    let extra_distinct = extra_data_dir.filter(|d| *d != work_dir);
    let bin_parent = binary
        .parent()
        .filter(|d| *d != work_dir && Some(*d) != extra_distinct);

    let mut geo_files = Vec::with_capacity(platform::RULE_DATABASES.len() * 3);
    for name in platform::RULE_DATABASES {
        geo_files.push(fingerprint_geo_slot(
            format!("work/{name}"),
            &work_dir.join(name),
        ));
        if let Some(extra) = extra_distinct {
            geo_files.push(fingerprint_geo_slot(
                format!("service/{name}"),
                &extra.join(name),
            ));
        }
        if let Some(bin_dir) = bin_parent {
            geo_files.push(fingerprint_geo_slot(
                format!("bin/{name}"),
                &bin_dir.join(name),
            ));
        }
    }

    Ok(CoreCheckStamp {
        work_dir: canonical_or_lossy(work_dir),
        extra_data_dir: extra_distinct.map(canonical_or_lossy),
        config_sha256: platform::sha256_bytes(compiled_yaml.as_bytes()),
        binary_path: canonical_or_lossy(binary),
        binary_sha256,
        geo_files,
    })
}

fn load_check_cache_unlocked(cache_file: &Path) -> CoreCheckCacheFile {
    std::fs::read_to_string(cache_file)
        .ok()
        .and_then(|raw| serde_json::from_str::<CoreCheckCacheFile>(&raw).ok())
        .unwrap_or_default()
}

fn save_check_cache_unlocked(cache_file: &Path, cache: &CoreCheckCacheFile) {
    if let Ok(json) = serde_json::to_vec(cache) {
        let _ = write_private_file_sync(cache_file, &json);
    }
}

fn check_cache_contains(cache_file: &Path, stamp: &CoreCheckStamp) -> bool {
    let _guard = check_cache_lock().lock().unwrap_or_else(|e| e.into_inner());
    load_check_cache_unlocked(cache_file)
        .entries
        .iter()
        .any(|entry| entry == stamp)
}

fn record_check_cache_stamp(cache_file: &Path, stamp: CoreCheckStamp) {
    let _guard = check_cache_lock().lock().unwrap_or_else(|e| e.into_inner());
    let mut cache = load_check_cache_unlocked(cache_file);
    cache.entries.retain(|entry| entry != &stamp);
    cache.entries.insert(0, stamp);
    cache.entries.truncate(CHECK_CACHE_CAP);
    save_check_cache_unlocked(cache_file, &cache);
}

fn evict_check_cache_config(cache_file: &Path, config_sha256: &str) {
    let _guard = check_cache_lock().lock().unwrap_or_else(|e| e.into_inner());
    let mut cache = load_check_cache_unlocked(cache_file);
    let before = cache.entries.len();
    cache
        .entries
        .retain(|entry| entry.config_sha256 != config_sha256);
    if cache.entries.len() != before {
        save_check_cache_unlocked(cache_file, &cache);
    }
}

/// Collects the output and tells the window how far the core is with a database for the rules.
async fn read_check_output<F>(pipe: Option<impl AsyncRead + Unpin>, on_progress: &F) -> String
where
    F: Fn(Option<GeodataDownload>),
{
    let mut text = String::new();
    let Some(pipe) = pipe else {
        return text;
    };
    let mut reader = tokio::io::BufReader::new(pipe);
    let mut line = Vec::new();
    while reader
        .read_until(b'\n', &mut line)
        .await
        .is_ok_and(|n| n > 0)
    {
        let part = String::from_utf8_lossy(&line);
        if let Some(progress) = geodata_download(&part) {
            on_progress(Some(progress));
        } else if geodata_installed(&part).is_some() {
            on_progress(None);
        }
        text.push_str(&part);
        line.clear();
    }
    text
}

/// Runs `calibox-core --check`. The core downloads the databases that the rules need.
async fn run_core_check_command<F>(
    state: &AppState,
    binary: &Path,
    config_path: &Path,
    on_progress: F,
) -> AppResult<()>
where
    F: Fn(Option<GeodataDownload>),
{
    let language = Language::from_setting(&state.settings.lock().await.language);
    let failed = |e| AppError::Core(format!("Failed to execute calibox-core --check: {e}"));
    let mut cmd = AsyncCommand::new(binary);
    cmd.arg("-d")
        .arg(&state.paths.work_dir)
        .arg("-c")
        .arg(config_path)
        .arg("--check")
        .env("NO_COLOR", "1")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true);
    platform::configure_tokio_command(&mut cmd);
    let mut child = cmd.spawn().map_err(failed)?;
    let (stdout, stderr) = (child.stdout.take(), child.stderr.take());
    let (stdout, stderr, status) = tokio::join!(
        read_check_output(stdout, &on_progress),
        read_check_output(stderr, &on_progress),
        child.wait()
    );
    on_progress(None);
    if status.map_err(failed)?.success() {
        return Ok(());
    }
    let detail = check_error_detail(&stderr, &stdout);
    Err(AppError::Core(tr(
        language,
        "Configuration check failed: {0}",
        &[&detail],
    )))
}

async fn check_config_with_cache<F>(
    state: &AppState,
    binary: &Path,
    existing_config_path: Option<&Path>,
    compiled_yaml: &str,
    extra_data_dir: Option<&Path>,
    on_progress: F,
) -> AppResult<bool>
where
    F: Fn(Option<GeodataDownload>),
{
    let cache_file = state.paths.core_check_cache_file();
    let work_dir = state.paths.work_dir.clone();
    let extra_owned = extra_data_dir.map(Path::to_path_buf);
    let bin_owned = binary.to_path_buf();
    let yaml_owned = compiled_yaml.to_string();
    let existing_owned = existing_config_path.map(Path::to_path_buf);

    let prep = tokio::task::spawn_blocking(move || -> AppResult<Option<(PathBuf, bool)>> {
        if let Ok(pre_stamp) =
            compute_core_check_stamp(&work_dir, extra_owned.as_deref(), &bin_owned, &yaml_owned)
        {
            if check_cache_contains(&cache_file, &pre_stamp) {
                return Ok(None);
            }
        }
        if let Some(existing) = existing_owned {
            return Ok(Some((existing, false)));
        }
        let tmp_dir = work_dir.join("tmp");
        std::fs::create_dir_all(&tmp_dir)?;
        let tmp_yaml = tmp_dir.join(format!("check-{}.yaml", Uuid::new_v4()));
        write_private_file_sync(&tmp_yaml, yaml_owned.as_bytes())?;
        Ok(Some((tmp_yaml, true)))
    })
    .await
    .map_err(|e| AppError::Core(format!("Config check preparation failed: {e}")))??;

    let Some((check_path, is_temp)) = prep else {
        return Ok(false);
    };

    let check_res = run_core_check_command(state, binary, &check_path, on_progress).await;
    if is_temp {
        let _ = tokio::fs::remove_file(&check_path).await;
    }

    let cache_file = state.paths.core_check_cache_file();
    let work_dir = state.paths.work_dir.clone();
    let extra_owned = extra_data_dir.map(Path::to_path_buf);
    let bin_owned = binary.to_path_buf();
    let yaml_owned = compiled_yaml.to_string();
    match check_res {
        Ok(()) => {
            let _ = tokio::task::spawn_blocking(move || {
                if let Ok(post_stamp) = compute_core_check_stamp(
                    &work_dir,
                    extra_owned.as_deref(),
                    &bin_owned,
                    &yaml_owned,
                ) {
                    record_check_cache_stamp(&cache_file, post_stamp);
                }
            })
            .await;
            Ok(true)
        }
        Err(err) => {
            let cfg_hash = platform::sha256_bytes(yaml_owned.as_bytes());
            let _ = tokio::task::spawn_blocking(move || {
                evict_check_cache_config(&cache_file, &cfg_hash)
            })
            .await;
            Err(err)
        }
    }
}

async fn check_config_if_needed(
    app: &AppHandle,
    state: &AppState,
    binary: &Path,
    existing_config_path: Option<&Path>,
    compiled_yaml: &str,
    extra_data_dir: Option<&Path>,
) -> AppResult<bool> {
    check_config_with_cache(
        state,
        binary,
        existing_config_path,
        compiled_yaml,
        extra_data_dir,
        |progress| {
            set_geodata_download(app, state, progress);
        },
    )
    .await
}

/// Missing privileges are not a mistake in the profile. The app asks for them when the core starts.
#[cfg(test)]
fn without_privilege_errors(config: &str) -> AppResult<String> {
    let mut root: Value = serde_yaml_ng::from_str(config)?;
    root["config"]["on-unprivileged"] = Value::from("degrade");
    Ok(serde_yaml_ng::to_string(&root)?)
}

/// Checking the active profile downloads the databases that its rules need.
#[cfg(target_os = "windows")]
pub async fn fetch_rule_databases(app: &AppHandle, state: &AppState) {
    let Ok(profiles) = profile_store::list_profiles(&state.paths).await else {
        return;
    };
    let Some(active) = profiles.into_iter().find(|p| p.active) else {
        return;
    };
    if let Ok(yaml) = profile_store::read_effective_profile_yaml(&state.paths, &active.id).await {
        let _ = validate_profile_yaml(app, state, &yaml).await;
    }
}

pub async fn validate_profile_yaml(
    app: &AppHandle,
    state: &AppState,
    raw_yaml: &str,
) -> AppResult<()> {
    let settings = state.settings.lock().await.clone();
    let work_dir = state.paths.work_dir.clone();
    let raw_owned = raw_yaml.to_string();

    let (binary, config_yaml) =
        tokio::task::spawn_blocking(move || -> AppResult<(PathBuf, String)> {
            let config = compile_validation_yaml(&raw_owned, &settings, &work_dir)?;
            let binary = resolve_binary_for_state(settings.core_binary_path.as_deref())
                .map_err(AppError::Core)?;
            Ok((binary, config))
        })
        .await
        .map_err(|e| AppError::Core(format!("Profile validation task failed: {e}")))??;

    let _ = check_config_if_needed(app, state, &binary, None, &config_yaml, None).await?;
    Ok(())
}

async fn tun_needs_privilege_with_yaml(
    app: &AppHandle,
    state: &AppState,
    settings: &crate::state::AppSettings,
    raw_yaml: &str,
) -> AppResult<bool> {
    let wants_tun = match settings.tun_enabled {
        Some(enabled) => enabled,
        None => {
            let settings_clone = settings.clone();
            let yaml_clone = raw_yaml.to_string();
            tokio::task::spawn_blocking(move || profile_wants_tun(&yaml_clone, &settings_clone))
                .await
                .map_err(|e| AppError::Core(format!("Profile TUN check failed: {e}")))??
        }
    };
    if !wants_tun {
        return Ok(false);
    }
    let tun = crate::tun::get_tun_status(state).await;
    if !tun.supported || tun.privilege_ready {
        return Ok(false);
    }
    crate::tun::request_privilege(app, state, TunPrivilegeRequest::Start).await;
    Ok(true)
}

/// Asks for authorization in the window when TUN is wanted but the core has no privileges for it.
async fn tun_needs_privilege(app: &AppHandle, state: &AppState) -> AppResult<bool> {
    let settings = state.settings.lock().await.clone();
    let raw_yaml = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let Some(active) = profiles.into_iter().find(|p| p.active) else {
            return Ok(false);
        };
        if settings.tun_enabled == Some(false) {
            return Ok(false);
        }
        profile_store::read_effective_profile_yaml(&state.paths, &active.id).await?
    };
    tun_needs_privilege_with_yaml(app, state, &settings, &raw_yaml).await
}

fn listen_addresses(config: &str) -> Vec<String> {
    let root: Value = serde_yaml_ng::from_str(config).unwrap_or_default();
    let listen = |node: Option<&Value>| {
        node.and_then(|n| n.get("listen"))
            .and_then(Value::as_str)
            .map(str::to_string)
    };
    let mut addresses: Vec<String> = listen(root.get("api")).into_iter().collect();
    if let Some(inbounds) = root.get("inbounds").and_then(Value::as_sequence) {
        addresses.extend(inbounds.iter().filter_map(|inbound| listen(Some(inbound))));
    }
    addresses.push(listen(root.get("dns")).unwrap_or_else(|| "127.0.0.1:1053".to_string()));
    addresses
}

/// Explains why the core stopped, from what it wrote to the log after `log_start`.
fn exit_reason(
    log_path: &Path,
    log_start: u64,
    config: &str,
    language: Language,
) -> Option<String> {
    let log = std::fs::read(log_path).ok()?;
    let log = String::from_utf8_lossy(log.get(log_start as usize..).unwrap_or(&log)).into_owned();
    if !log.lines().any(|line| line.starts_with("Error: ")) {
        return None;
    }
    let detail = check_error_detail(&log, "");
    if !detail.contains("os error 98") && !detail.contains("os error 10048") {
        return Some(tr(language, "The core failed to start: {0}", &[&detail]));
    }
    let busy: Vec<String> = listen_addresses(config)
        .into_iter()
        .filter(|address| {
            std::net::TcpListener::bind(address.as_str())
                .is_err_and(|e| e.kind() == std::io::ErrorKind::AddrInUse)
        })
        .collect();
    let busy = if busy.is_empty() {
        detail
    } else {
        busy.join(", ")
    };
    Some(tr(
        language,
        "Another program is using: {0}. Quit it first (it may be another calibox), or change the port in the profile",
        &[&busy],
    ))
}

async fn wait_for_controller_ready(
    controller: &ControllerConfig,
    timeout: Duration,
) -> Option<String> {
    let client = controller_http_client();
    let url = format!("{}/version", controller_base_url(controller));
    let deadline = tokio::time::Instant::now() + timeout;
    while tokio::time::Instant::now() < deadline {
        let mut req = client.get(&url).timeout(Duration::from_millis(700));
        if !controller.secret.is_empty() {
            req = req.bearer_auth(&controller.secret);
        }
        if let Ok(resp) = req.send().await {
            if resp.status().is_success() {
                if let Ok(val) = resp.json::<serde_json::Value>().await {
                    if let Some(v) = val.get("version").and_then(serde_json::Value::as_str) {
                        return Some(v.to_string());
                    }
                }
                return Some("unknown".to_string());
            }
        }
        tokio::time::sleep(Duration::from_millis(180)).await;
    }
    None
}

/// Polls controller `/version` while tailing `core.log` for rule database download progress.
/// Extends the startup readiness deadline whenever `calibox-core` is actively downloading geodata.
async fn wait_for_controller_ready_with_geodata(
    app: &AppHandle,
    state: &AppState,
    controller: &ControllerConfig,
    log_tail: Option<(&Path, u64)>,
    base_timeout: Duration,
) -> Option<String> {
    let client = controller_http_client();
    let url = format!("{}/version", controller_base_url(controller));
    let now = tokio::time::Instant::now();
    let mut deadline = now + base_timeout;
    let hard_cap = now + Duration::from_secs(300);
    let mut log_cursor = log_tail.map(|(p, off)| (p.to_path_buf(), off));

    while tokio::time::Instant::now() < deadline {
        if let Some((ref path, ref mut offset)) = log_cursor {
            let p = path.clone();
            let cur_off = *offset;
            if let Ok((next_off, latest, saw_activity)) = tokio::task::spawn_blocking(move || {
                let mut off = cur_off;
                let (latest, saw_activity) = scan_core_log_geodata(&p, &mut off);
                (off, latest, saw_activity)
            })
            .await
            {
                *offset = next_off;
                if let Some(next_progress) = latest {
                    set_geodata_download(app, state, next_progress);
                }
                if saw_activity || current_geodata_download(state).is_some() {
                    let extended = tokio::time::Instant::now() + Duration::from_secs(45);
                    deadline = deadline.max(extended).min(hard_cap);
                }
            }
        }

        let mut req = client.get(&url).timeout(Duration::from_millis(700));
        if !controller.secret.is_empty() {
            req = req.bearer_auth(&controller.secret);
        }
        if let Ok(resp) = req.send().await {
            if resp.status().is_success() {
                set_geodata_download(app, state, None);
                if let Ok(val) = resp.json::<serde_json::Value>().await {
                    if let Some(v) = val.get("version").and_then(serde_json::Value::as_str) {
                        return Some(v.to_string());
                    }
                }
                return Some("unknown".to_string());
            }
        }
        tokio::time::sleep(Duration::from_millis(180)).await;
    }
    set_geodata_download(app, state, None);
    None
}

async fn wait_for_exit(state: &AppState) {
    loop {
        if let Some(child) = state.core_child.lock().await.as_mut() {
            if matches!(child.try_wait(), Ok(Some(_))) {
                return;
            }
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
}

fn redact_line(line: &str, secret: &str) -> String {
    let trimmed = secret.trim();
    if trimmed.is_empty() || !line.contains(trimmed) {
        return line.to_string();
    }
    line.replace(trimmed, "<redacted>")
}

async fn core_exit(state: &AppState, watched_pid: u32) -> Option<String> {
    {
        let mut child_guard = state.core_child.lock().await;
        if let Some(child) = child_guard.as_mut() {
            if child.id() != Some(watched_pid) {
                return None;
            }
            let exit = child.try_wait().ok()??;
            *child_guard = None;
            return Some(format!(
                "calibox-core exited unexpectedly with status {exit}"
            ));
        }
    }
    let pid_file = state.paths.core_pid_file();
    let alive = tokio::task::spawn_blocking(move || platform::verified_core_pid(&pid_file))
        .await
        .ok()
        .flatten();
    (alive != Some(watched_pid)).then(|| "calibox-core exited unexpectedly".to_string())
}

pub(crate) fn format_auto_restart_exhausted_message(
    language: Language,
    attempts: u32,
    detail: &str,
    system_proxy_was_enabled: bool,
) -> String {
    let count = attempts.to_string();
    let clean_detail = detail.trim();
    if system_proxy_was_enabled {
        tr(
            language,
            "The core stopped unexpectedly and could not restart after {0} attempts ({1}). System proxy was turned off so your network stays reachable.",
            &[&count, clean_detail],
        )
    } else {
        tr(
            language,
            "The core stopped unexpectedly and could not restart after {0} attempts: {1}",
            &[&count, clean_detail],
        )
    }
}

fn recent_crash_detail(
    log_path: &Path,
    runtime_path: &Path,
    language: Language,
    fallback: &str,
) -> String {
    let tail_lines = read_last_lines_with_chunk(log_path, 40, LOG_TAIL_CHUNK_BYTES);
    if tail_lines
        .iter()
        .any(|line| line.trim_start().starts_with("Error: "))
    {
        let tail_blob = tail_lines.join("\n");
        let cfg = std::fs::read_to_string(runtime_path).unwrap_or_default();
        let detail = check_error_detail(&tail_blob, "");
        if detail.contains("os error 98") || detail.contains("os error 10048") {
            let busy: Vec<String> = listen_addresses(&cfg)
                .into_iter()
                .filter(|address| {
                    std::net::TcpListener::bind(address.as_str())
                        .is_err_and(|e| e.kind() == std::io::ErrorKind::AddrInUse)
                })
                .collect();
            let busy = if busy.is_empty() {
                detail
            } else {
                busy.join(", ")
            };
            return tr(
                language,
                "Another program is using: {0}. Quit it first (it may be another calibox), or change the port in the profile",
                &[&busy],
            );
        }
        if !detail.is_empty() {
            return detail;
        }
    }
    fallback.to_string()
}

/// Waits for upgrades and approvals to end. `None` means that somebody else took over the core.
async fn lock_for_recovery(
    state: &AppState,
    watched_gen: u64,
) -> Option<tokio::sync::MutexGuard<'_, ()>> {
    loop {
        let guard = state.core_lock.lock().await;
        if state.quitting_flag.load(Ordering::SeqCst)
            || state.core_lifecycle_gen.load(Ordering::SeqCst) != watched_gen
        {
            return None;
        }
        if !state.is_in_core_maintenance() {
            return Some(guard);
        }
        drop(guard);
        tokio::select! {
            () = tokio::time::sleep(Duration::from_millis(250)) => {}
            () = state.lifecycle_notify.notified() => {}
        }
    }
}

async fn handle_unexpected_core_exit<P, PFut, L, LFut, E, EFut>(
    state: &AppState,
    watched_gen: u64,
    initial_reason: String,
    backoffs: &[Duration],
    mut on_prepare_recovery: P,
    mut try_launch: L,
    mut on_exhausted: E,
) where
    P: FnMut(CoreStatus) -> PFut,
    PFut: std::future::Future<Output = ()>,
    L: FnMut() -> LFut,
    LFut: std::future::Future<Output = AppResult<CoreStatus>>,
    E: FnMut(String) -> EFut,
    EFut: std::future::Future<Output = ()>,
{
    let max_attempts = backoffs.len() as u32;
    let mut last_detail = initial_reason;

    let exhausted_immediately = {
        let Some(_guard) = lock_for_recovery(state, watched_gen).await else {
            return;
        };
        let ran_stably =
            state.core_started_at.lock().await.is_some_and(|at| {
                (Utc::now() - at).num_seconds() >= AUTO_RESTART_STABLE_RESET_SECS
            });
        if ran_stably {
            state.auto_restart_failures.store(0, Ordering::SeqCst);
        }
        *state.core_started_at.lock().await = None;
        let _ = tokio::fs::remove_file(state.paths.core_session_file()).await;

        if state.auto_restart_failures.load(Ordering::SeqCst) >= max_attempts {
            true
        } else {
            let snap = {
                let mut status = state.core_status.lock().await;
                status.state = CoreRunState::Starting;
                status.pid = None;
                status.started_at = None;
                status.uptime_secs = 0;
                status.error = None;
                status.clone()
            };
            on_prepare_recovery(snap).await;
            false
        }
    };

    if !exhausted_immediately {
        loop {
            let attempt_idx = state.auto_restart_failures.fetch_add(1, Ordering::SeqCst);
            if attempt_idx >= max_attempts {
                break;
            }
            let delay = backoffs[attempt_idx as usize];
            tokio::select! {
                () = tokio::time::sleep(delay) => {}
                () = state.lifecycle_notify.notified() => {}
            }

            let Some(_guard) = lock_for_recovery(state, watched_gen).await else {
                return;
            };

            match try_launch().await {
                Ok(_) => return,
                Err(err) => {
                    last_detail = err.to_string();
                    if attempt_idx + 1 >= max_attempts {
                        break;
                    }
                }
            }
        }
    }

    let Some(_guard) = lock_for_recovery(state, watched_gen).await else {
        return;
    };
    let (language, sysproxy_pref) = {
        let s = state.settings.lock().await;
        (Language::from_setting(&s.language), s.system_proxy_enabled)
    };
    let message =
        format_auto_restart_exhausted_message(language, max_attempts, &last_detail, sysproxy_pref);
    on_exhausted(message).await;
}

async fn recover_unexpected_exit(
    app: &AppHandle,
    state: &AppState,
    watched_gen: u64,
    initial_reason: String,
) {
    handle_unexpected_core_exit(
        state,
        watched_gen,
        initial_reason,
        &AUTO_RESTART_BACKOFFS,
        |snap| async move {
            emit_core_status(app, &snap);
            crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;
            crate::tray::rebuild_or_sync_tray(app).await;
        },
        || launch_core(app, state),
        |message| async move {
            fail(app, state, message).await;
            if !state.quitting_flag.load(Ordering::SeqCst) {
                crate::show_or_recreate_main_window(app);
            }
        },
    )
    .await;
}

fn spawn_unexpected_exit_watcher(app: AppHandle, watched_pid: u32, watched_gen: u64) {
    tokio::spawn(async move {
        let mut ticks: u64 = 0;
        loop {
            let state = app.state::<AppState>();
            tokio::select! {
                () = tokio::time::sleep(Duration::from_secs(2)) => {}
                () = state.lifecycle_notify.notified() => {}
            }
            if state.quitting_flag.load(Ordering::SeqCst)
                || state.core_lifecycle_gen.load(Ordering::SeqCst) != watched_gen
            {
                break;
            }
            if state.is_in_core_maintenance() {
                tokio::time::sleep(Duration::from_millis(250)).await;
                continue;
            }
            {
                let status = state.core_status.lock().await;
                if status.state != CoreRunState::Running || status.pid != Some(watched_pid) {
                    break;
                }
            }

            ticks = ticks.wrapping_add(1);
            if ticks.is_multiple_of(2) {
                let log_path = state.paths.core_log_file();
                let _ = tokio::task::spawn_blocking(move || rotate_log_if_needed(&log_path)).await;
            }
            if state.auto_restart_failures.load(Ordering::SeqCst) > 0 {
                let stable = state.core_started_at.lock().await.is_some_and(|at| {
                    (Utc::now() - at).num_seconds() >= AUTO_RESTART_STABLE_RESET_SECS
                });
                if stable {
                    state.auto_restart_failures.store(0, Ordering::SeqCst);
                }
            }

            let Some(reason) = core_exit(&state, watched_pid).await else {
                continue;
            };
            if state.is_in_core_maintenance() {
                continue;
            }
            if state.quitting_flag.load(Ordering::SeqCst)
                || state.core_lifecycle_gen.load(Ordering::SeqCst) != watched_gen
            {
                break;
            }
            let _ = std::fs::remove_file(state.paths.core_pid_file());
            let language = Language::from_setting(&state.settings.lock().await.language);
            let log_path = state.paths.core_log_file();
            let runtime_path = state.paths.runtime_config_file();
            let reason_for_log = reason.clone();
            let detail = tokio::task::spawn_blocking(move || {
                recent_crash_detail(&log_path, &runtime_path, language, &reason_for_log)
            })
            .await
            .unwrap_or(reason);

            recover_unexpected_exit(&app, &state, watched_gen, detail).await;
            break;
        }
    });
}

fn spawn_windows_service_exit_watcher(app: AppHandle, watched_gen: u64) {
    tokio::spawn(async move {
        let mut ticks: u64 = 0;
        loop {
            let state = app.state::<AppState>();
            tokio::select! {
                () = tokio::time::sleep(Duration::from_secs(2)) => {}
                () = state.lifecycle_notify.notified() => {}
            }
            if state.quitting_flag.load(Ordering::SeqCst)
                || state.core_lifecycle_gen.load(Ordering::SeqCst) != watched_gen
            {
                break;
            }
            if state.is_in_core_maintenance() {
                tokio::time::sleep(Duration::from_millis(250)).await;
                continue;
            }
            {
                let status = state.core_status.lock().await;
                if status.state != CoreRunState::Running || status.pid.is_some() {
                    break;
                }
            }
            if !*state.windows_service_managed.lock().await {
                break;
            }

            ticks = ticks.wrapping_add(1);
            if ticks.is_multiple_of(2) {
                let log_path = state.paths.core_log_file();
                let _ = tokio::task::spawn_blocking(move || rotate_log_if_needed(&log_path)).await;
            }
            if state.auto_restart_failures.load(Ordering::SeqCst) > 0 {
                let stable = state.core_started_at.lock().await.is_some_and(|at| {
                    (Utc::now() - at).num_seconds() >= AUTO_RESTART_STABLE_RESET_SECS
                });
                if stable {
                    state.auto_restart_failures.store(0, Ordering::SeqCst);
                }
            }

            let alive = tokio::task::spawn_blocking(platform::is_core_service_running)
                .await
                .unwrap_or(true);
            if alive {
                continue;
            }
            if state.is_in_core_maintenance() {
                continue;
            }
            if state.quitting_flag.load(Ordering::SeqCst)
                || state.core_lifecycle_gen.load(Ordering::SeqCst) != watched_gen
            {
                break;
            }
            let recheck = tokio::task::spawn_blocking(platform::is_core_service_running)
                .await
                .unwrap_or(true);
            if !recheck {
                *state.windows_service_managed.lock().await = false;
                recover_unexpected_exit(
                    &app,
                    &state,
                    watched_gen,
                    "calibox-core Windows service exited unexpectedly".to_string(),
                )
                .await;
                break;
            }
        }
    });
}

async fn fail(app: &AppHandle, state: &AppState, reason: String) {
    set_geodata_download(app, state, None);
    let _ = tokio::fs::remove_file(state.paths.core_session_file()).await;
    *state.core_started_at.lock().await = None;
    {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Error;
        status.pid = None;
        status.started_at = None;
        status.uptime_secs = 0;
        status.error = Some(reason);
        emit_core_status(app, &status);
    }
    crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;
    crate::sysproxy::disarm_crash_guard_if_idle(state).await;
    crate::tray::rebuild_or_sync_tray(app).await;
}

async fn save_session_async(state: &AppState, status: &CoreStatus) {
    let session_file = state.paths.core_session_file();
    if let Ok(json) = serde_json::to_vec(status) {
        let _ = tokio::task::spawn_blocking(move || write_private_file_sync(&session_file, &json))
            .await;
    }
}

fn read_session_sync(paths: &crate::state::AppPaths) -> Option<CoreStatus> {
    let raw = std::fs::read(paths.core_session_file()).ok()?;
    let status: CoreStatus = serde_json::from_slice(&raw).ok()?;
    let alive = match status.pid {
        Some(pid) => platform::verified_core_pid(&paths.core_pid_file()) == Some(pid),
        None => platform::is_core_service_running(),
    };
    alive.then_some(status)
}

pub async fn attach_core(app: &AppHandle, state: &AppState) -> bool {
    let _guard = state.core_lock.lock().await;
    if state.core_status.lock().await.state == CoreRunState::Running {
        return true;
    }
    let paths = state.paths.clone();
    let session = tokio::task::spawn_blocking(move || read_session_sync(&paths))
        .await
        .ok()
        .flatten();
    let ready = match &session {
        Some(status) => wait_for_controller_ready(&status.controller, Duration::from_secs(3))
            .await
            .is_some(),
        None => false,
    };
    let Some(mut status) = session.filter(|_| ready) else {
        let paths = state.paths.clone();
        let _ = tokio::task::spawn_blocking(move || {
            cleanup_stale_pid(&paths.core_pid_file());
            let _ = std::fs::remove_file(paths.core_session_file());
            crate::sysproxy::recover_stale_system_proxy(&paths);
        })
        .await;
        return false;
    };
    status.state = CoreRunState::Running;
    state.auto_restart_failures.store(0, Ordering::SeqCst);
    *state.active_proxy_port.lock().await = status.proxy_port;
    *state.windows_service_managed.lock().await = status.pid.is_none();
    *state.core_started_at.lock().await = status
        .started_at
        .as_deref()
        .and_then(|at| at.parse::<chrono::DateTime<Utc>>().ok());
    *state.core_status.lock().await = status.clone();
    emit_core_status(app, &status);
    let watched_gen = state.bump_core_lifecycle();
    if let Some(pid) = status.pid {
        crate::sysproxy::ensure_crash_guard(state).await;
        spawn_unexpected_exit_watcher(app.clone(), pid, watched_gen);
    } else {
        spawn_windows_service_exit_watcher(app.clone(), watched_gen);
    }
    crate::sysproxy::sync_system_proxy_with_core(app, state, true).await;
    crate::tray::rebuild_or_sync_tray(app).await;
    true
}

fn cleanup_stale_pid(pid_file: &Path) {
    platform::cleanup_verified_pid_file(pid_file);
}

/// The core may first download databases for the rules, so this waits for minutes.
/// The log entries of the core, for a service whose output the app cannot read.
async fn open_core_log(controller: &ControllerConfig) -> Option<reqwest::Response> {
    let url = format!("{}/logs?level=info", controller_base_url(controller));
    let mut req = controller_http_client().get(&url);
    if !controller.secret.is_empty() {
        req = req.bearer_auth(&controller.secret);
    }
    let resp = tokio::time::timeout(Duration::from_secs(2), req.send()).await;
    resp.ok()?.ok().filter(|resp| resp.status().is_success())
}

/// Takes the complete lines from `buffer` and returns the last progress of a download in them.
fn take_log_geodata(buffer: &mut Vec<u8>) -> Option<Option<GeodataDownload>> {
    let end = buffer.iter().rposition(|&b| b == b'\n')? + 1;
    let mut latest = None;
    for line in buffer
        .drain(..end)
        .collect::<Vec<u8>>()
        .split(|&b| b == b'\n')
    {
        let Ok(entry) = serde_json::from_slice::<serde_json::Value>(line) else {
            continue;
        };
        let Some(text) = entry.get("payload").and_then(serde_json::Value::as_str) else {
            continue;
        };
        if let Some(progress) = geodata_download(text) {
            latest = Some(Some(progress));
        } else if geodata_installed(text).is_some() {
            latest = Some(None);
        }
    }
    latest
}

/// Loads a profile into the running service, which downloads the databases that it lacks.
async fn push_payload_with_progress(
    app: &AppHandle,
    state: &AppState,
    controller: &ControllerConfig,
    yaml_payload: &str,
) -> AppResult<()> {
    let log = open_core_log(controller).await;
    let follow = async {
        if let Some(mut log) = log {
            let mut buffer = Vec::new();
            while let Ok(Some(chunk)) = log.chunk().await {
                buffer.extend_from_slice(&chunk);
                if let Some(progress) = take_log_geodata(&mut buffer) {
                    set_geodata_download(app, state, progress);
                }
            }
        }
        std::future::pending::<()>().await
    };
    let result = tokio::select! {
        result = push_payload_reload(controller, yaml_payload) => result,
        () = follow => unreachable!(),
    };
    set_geodata_download(app, state, None);
    result
}

async fn push_payload_reload(controller: &ControllerConfig, yaml_payload: &str) -> AppResult<()> {
    let failed = |e: reqwest::Error| AppError::Core(e.without_url().to_string());
    let client = controller_http_client();
    let url = format!("{}/configs", controller_base_url(controller));
    let mut req = client
        .put(&url)
        .timeout(Duration::from_secs(300))
        .json(&serde_json::json!({
            "payload": yaml_payload
        }));
    if !controller.secret.is_empty() {
        req = req.bearer_auth(&controller.secret);
    }
    let resp = req.send().await.map_err(failed)?;
    if resp.status().is_success() {
        return Ok(());
    }
    Err(AppError::Core(format!("HTTP {}", resp.status())))
}

#[cfg(target_os = "windows")]
async fn start_service_and_find_controller(
    candidates: &[ControllerConfig],
) -> AppResult<ControllerConfig> {
    for attempt in 0..2 {
        tokio::task::spawn_blocking(move || {
            if attempt > 0 {
                platform::windows::stop_core_service()?;
            }
            platform::windows::start_core_service()
        })
        .await
        .map_err(|e| AppError::Core(format!("Service start join error: {e}")))?
        .map_err(AppError::Core)?;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(6);
        while tokio::time::Instant::now() < deadline {
            for candidate in candidates {
                if wait_for_controller_ready(candidate, Duration::from_millis(50))
                    .await
                    .is_some()
                {
                    return Ok(candidate.clone());
                }
            }
        }
    }
    Err(AppError::Core(
        "The Windows service started, but it does not answer the app. Remove the service in Settings and authorize it again.".to_string(),
    ))
}

/// The service starts with its own small configuration, so the first request uses the password
/// from the app settings and not the one in the profile.
#[cfg(target_os = "windows")]
async fn start_service_with_profile(
    app: &AppHandle,
    state: &AppState,
    settings: &crate::state::AppSettings,
    profile_controller: &ControllerConfig,
    yaml: &str,
) -> AppResult<()> {
    let own = ControllerConfig {
        host: settings.controller_host.trim().to_string(),
        port: settings.controller_port,
        secret: settings.controller_secret.trim().to_string(),
        ..ControllerConfig::default()
    };
    let controller = start_service_and_find_controller(&[own, profile_controller.clone()]).await?;
    push_payload_with_progress(app, state, &controller, yaml)
        .await
        .map_err(|e| {
            AppError::Core(tr(
                Language::from_setting(&settings.language),
                "The Windows service started, but it did not accept the profile: {0}",
                &[&e.to_string()],
            ))
        })
}

pub async fn start_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    state.auto_restart_failures.store(0, Ordering::SeqCst);
    let _guard = state.core_lock.lock().await;
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running && tun_needs_privilege(app, state).await? {
        return Ok(status);
    }
    start_core_locked(app, state).await
}

async fn start_core_locked(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    let result = launch_core(app, state).await;
    if let Err(err) = &result {
        fail(app, state, err.to_string()).await;
    }
    result
}

async fn launch_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    if state.quitting_flag.load(Ordering::SeqCst) {
        return Ok(state.core_status.lock().await.clone());
    }
    if state.core_status.lock().await.state == CoreRunState::Running {
        return Ok(state.core_status.lock().await.clone());
    }

    let settings = state.settings.lock().await.clone();
    let (active_meta, raw_yaml) = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let active = profiles.into_iter().find(|p| p.active).ok_or_else(|| {
            AppError::Profile(
                "No active profile selected. Import or activate a profile first.".to_string(),
            )
        })?;
        let yaml = profile_store::read_effective_profile_yaml(&state.paths, &active.id).await?;
        (active, yaml)
    };

    let runtime_path = state.paths.runtime_config_file();
    let work_dir = state.paths.work_dir.clone();
    let settings_for_compile = settings.clone();
    let runtime_for_compile = runtime_path.clone();

    let (binary, use_windows_service, target_work_dir, compiled, check_yaml) =
        tokio::task::spawn_blocking(move || -> AppResult<_> {
            let binary = resolve_binary_for_state(settings_for_compile.core_binary_path.as_deref())
                .map_err(AppError::Core)?;
            #[cfg(target_os = "windows")]
            let service_data_dir = crate::platform::windows::resolve_service_launch_data_dir(
                &binary,
                profile_wants_tun(&raw_yaml, &settings_for_compile)?,
            );
            #[cfg(not(target_os = "windows"))]
            let service_data_dir: Option<PathBuf> = None;

            let use_windows_service = service_data_dir.is_some();
            let target_work_dir = service_data_dir.unwrap_or_else(|| work_dir.clone());

            let (compiled, check_yaml) = compile_profile_and_check_yaml_for_os(
                &raw_yaml,
                &settings_for_compile,
                &target_work_dir,
                cfg!(target_os = "windows"),
                use_windows_service,
                use_windows_service,
            )?;

            std::fs::create_dir_all(&work_dir)?;
            write_private_file_sync(&runtime_for_compile, compiled.yaml.as_bytes())?;

            Ok((
                binary,
                use_windows_service,
                target_work_dir,
                compiled,
                check_yaml,
            ))
        })
        .await
        .map_err(|e| AppError::Core(format!("Core compile task failed: {e}")))??;

    let effective_controller = match &settings.manual_controller {
        Some(manual) => {
            let mut c = manual.clone();
            c.source = ControllerSource::Manual;
            c
        }
        None => compiled.controller.clone(),
    };

    {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Starting;
        status.pid = None;
        status.started_at = None;
        status.uptime_secs = 0;
        status.binary_path = Some(binary.to_string_lossy().to_string());
        status.active_profile_id = Some(active_meta.id.clone());
        status.active_profile_name = Some(active_meta.name.clone());
        status.controller = effective_controller.clone();
        status.proxy_port = compiled.proxy_port;
        status.tun_enabled = compiled.tun_enabled;
        status.error = None;
        emit_core_status(app, &status);
    }
    crate::tray::rebuild_or_sync_tray(app).await;

    if let Some(ref cfg) = check_yaml {
        let _ =
            check_config_if_needed(app, state, &binary, None, cfg, Some(&target_work_dir)).await?;
    } else {
        let _ = check_config_if_needed(
            app,
            state,
            &binary,
            Some(&runtime_path),
            &compiled.yaml,
            Some(&target_work_dir),
        )
        .await?;
    }

    let pid_file_for_clean = state.paths.core_pid_file();
    let log_path = state.paths.core_log_file();
    let log_for_rot = log_path.clone();
    let log_start = tokio::task::spawn_blocking(move || {
        cleanup_stale_pid(&pid_file_for_clean);
        rotate_log_if_needed(&log_for_rot);
        std::fs::metadata(&log_for_rot).map_or(0, |meta| meta.len())
    })
    .await
    .unwrap_or(0);

    let pid: Option<u32>;
    if use_windows_service {
        #[cfg(target_os = "windows")]
        {
            start_service_with_profile(
                app,
                state,
                &settings,
                &effective_controller,
                &compiled.yaml,
            )
            .await?;
            *state.windows_service_managed.lock().await = true;
            pid = None;
        }
        #[cfg(not(target_os = "windows"))]
        {
            pid = None;
        }
    } else {
        let log = open_core_log_for_append(&log_path)?;
        let mut spawn_cmd = AsyncCommand::new(platform::detached_core_binary(&binary)?);
        spawn_cmd
            .arg("-d")
            .arg(&state.paths.work_dir)
            .arg("-c")
            .arg(&runtime_path)
            .current_dir(&state.paths.work_dir)
            .stdin(Stdio::null())
            .stdout(log.try_clone()?)
            .stderr(log);
        #[cfg(unix)]
        spawn_cmd.process_group(0);
        #[cfg(target_os = "linux")]
        platform::drop_inherited_files(&mut spawn_cmd);
        platform::configure_tokio_command(&mut spawn_cmd);
        let child = spawn_cmd
            .spawn()
            .map_err(|e| AppError::Core(format!("Failed to spawn calibox-core: {e}")))?;

        pid = child.id();
        if let Some(p) = pid {
            platform::write_verified_pid_file(&state.paths.core_pid_file(), p);
        }
        *state.core_child.lock().await = Some(child);
        *state.windows_service_managed.lock().await = false;

        if state.quitting_flag.load(Ordering::SeqCst) {
            if let Some(mut c) = state.core_child.lock().await.take() {
                let p = c.id().unwrap_or(0);
                if p > 0 {
                    platform::stop_process_gracefully(&mut c, p).await;
                } else {
                    let _ = c.kill().await;
                    let _ = c.wait().await;
                }
            }
            let _ = std::fs::remove_file(state.paths.core_pid_file());
            return Ok(state.core_status.lock().await.clone());
        }
    }

    *state.active_proxy_port.lock().await = compiled.proxy_port;

    let log_tail = (!use_windows_service).then_some((log_path.as_path(), log_start));
    let api_version = tokio::select! {
        version = wait_for_controller_ready_with_geodata(
            app,
            state,
            &effective_controller,
            log_tail,
            Duration::from_secs(6),
        ) => version,
        () = wait_for_exit(state), if !use_windows_service => {
            set_geodata_download(app, state, None);
            None
        }
    };
    let bin_version = probe_core_version(&binary).await;
    let started_at = Utc::now();

    if !use_windows_service {
        let exited = {
            let mut guard = state.core_child.lock().await;
            if let Some(ref mut c) = *guard {
                match c.try_wait() {
                    Ok(Some(st)) => Some(format!("calibox-core exited early with status {st}")),
                    _ => None,
                }
            } else {
                Some("calibox-core handle missing".to_string())
            }
        };

        if let Some(fallback) = exited {
            let cache_file = state.paths.core_check_cache_file();
            let cfg_hash = platform::sha256_bytes(compiled.yaml.as_bytes());
            let _ = tokio::task::spawn_blocking(move || {
                evict_check_cache_config(&cache_file, &cfg_hash)
            })
            .await;
            let err_msg = exit_reason(
                &log_path,
                log_start,
                &compiled.yaml,
                Language::from_setting(&settings.language),
            )
            .unwrap_or(fallback);
            let _ = std::fs::remove_file(state.paths.core_pid_file());
            *state.core_child.lock().await = None;
            return Err(AppError::Core(err_msg));
        }
    }

    let watched_gen = state.bump_core_lifecycle();
    if let Some(watched_pid) = pid {
        platform::write_verified_pid_file(&state.paths.core_pid_file(), watched_pid);
        crate::sysproxy::ensure_crash_guard(state).await;
        spawn_unexpected_exit_watcher(app.clone(), watched_pid, watched_gen);
    } else if use_windows_service {
        spawn_windows_service_exit_watcher(app.clone(), watched_gen);
    }

    *state.core_started_at.lock().await = Some(started_at);
    let final_status = {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Running;
        status.pid = pid;
        status.version = bin_version.or(api_version);
        status.started_at = Some(started_at.to_rfc3339());
        status.uptime_secs = 0;
        status.error = None;
        let snap = status.clone();
        emit_core_status(app, &snap);
        snap
    };
    save_session_async(state, &final_status).await;

    crate::sysproxy::sync_system_proxy_with_core(app, state, true).await;
    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(final_status)
}

pub async fn stop_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    state.bump_core_lifecycle();
    state.auto_restart_failures.store(0, Ordering::SeqCst);
    let _guard = state.core_lock.lock().await;
    stop_core_locked(app, state).await
}

async fn stop_core_locked(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    state.bump_core_lifecycle();
    set_geodata_download(app, state, None);
    // Withdraw OS system proxy BEFORE stopping calibox-core so applications never hit a closed proxy port
    crate::sysproxy::sync_system_proxy_with_core(app, state, false).await;

    {
        let mut status = state.core_status.lock().await;
        if status.state == CoreRunState::Stopped {
            crate::sysproxy::disarm_crash_guard_if_idle(state).await;
            return Ok(status.clone());
        }
        status.state = CoreRunState::Stopping;
        emit_core_status(app, &status);
    }

    #[cfg(target_os = "windows")]
    {
        let managed = *state.windows_service_managed.lock().await;
        let svc_running = managed
            || tokio::task::spawn_blocking(platform::is_core_service_running)
                .await
                .unwrap_or(false);
        if svc_running {
            let stop_res = tokio::task::spawn_blocking(crate::platform::windows::stop_core_service)
                .await
                .map_err(|e| AppError::Core(format!("Service stop join error: {e}")))?;
            if let Err(err) = stop_res {
                let still_running = tokio::task::spawn_blocking(platform::is_core_service_running)
                    .await
                    .unwrap_or(false);
                if still_running {
                    let mut status = state.core_status.lock().await;
                    status.state = CoreRunState::Running;
                    status.error = Some(err.clone());
                    emit_core_status(app, &status);
                    let gen = state.bump_core_lifecycle();
                    spawn_windows_service_exit_watcher(app.clone(), gen);
                    return Err(AppError::Core(err));
                }
            }
            *state.windows_service_managed.lock().await = false;
        }
    }

    let child_opt = state.core_child.lock().await.take();
    if let Some(mut child) = child_opt {
        let pid = child.id().unwrap_or(0);
        if pid > 0 {
            platform::stop_process_gracefully(&mut child, pid).await;
        } else {
            let _ = child.kill().await;
            let _ = child.wait().await;
        }
    }
    let pid_file = state.paths.core_pid_file();
    let _ = tokio::task::spawn_blocking(move || cleanup_stale_pid(&pid_file)).await;
    let _ = tokio::fs::remove_file(state.paths.core_session_file()).await;
    *state.core_started_at.lock().await = None;
    crate::sysproxy::disarm_crash_guard_if_idle(state).await;

    let final_status = {
        let mut status = state.core_status.lock().await;
        status.state = CoreRunState::Stopped;
        status.pid = None;
        status.started_at = None;
        status.uptime_secs = 0;
        status.error = None;
        let snap = status.clone();
        emit_core_status(app, &snap);
        snap
    };

    crate::tray::rebuild_or_sync_tray(app).await;
    Ok(final_status)
}

pub async fn restart_core(app: &AppHandle, state: &AppState) -> AppResult<CoreStatus> {
    state.auto_restart_failures.store(0, Ordering::SeqCst);
    let _guard = state.core_lock.lock().await;
    if tun_needs_privilege(app, state).await? {
        return Ok(state.core_status.lock().await.clone());
    }
    let _ = stop_core_locked(app, state).await;
    start_core_locked(app, state).await
}

pub async fn reload_core_config(app: &AppHandle, state: &AppState) -> AppResult<()> {
    let _guard = state.core_lock.lock().await;
    reload_core_config_locked(app, state).await
}

async fn reload_core_config_locked(app: &AppHandle, state: &AppState) -> AppResult<()> {
    if state.quitting_flag.load(Ordering::SeqCst) {
        return Ok(());
    }
    let is_running = state.core_status.lock().await.state == CoreRunState::Running;
    if !is_running {
        return Ok(());
    }
    let _maintenance = state.enter_core_maintenance();

    let settings = state.settings.lock().await.clone();
    let (active_meta, raw_yaml) = {
        let _pguard = state.profile_lock.lock().await;
        let profiles = profile_store::list_profiles(&state.paths).await?;
        let Some(active) = profiles.into_iter().find(|p| p.active) else {
            return Ok(());
        };
        let yaml = profile_store::read_effective_profile_yaml(&state.paths, &active.id).await?;
        (active, yaml)
    };

    let svc_managed = *state.windows_service_managed.lock().await;
    #[cfg(target_os = "windows")]
    let target_work_dir = if svc_managed {
        crate::platform::windows::active_windows_service_data_dir().ok_or_else(|| {
            AppError::Core(
                "Protected Windows service data directory is not configured.".to_string(),
            )
        })?
    } else {
        state.paths.work_dir.clone()
    };
    #[cfg(not(target_os = "windows"))]
    let target_work_dir = state.paths.work_dir.clone();

    let target_for_compile = target_work_dir.clone();
    let settings_for_compile = settings.clone();
    let raw_for_compile = raw_yaml.clone();
    let (compiled, check_pair) = tokio::task::spawn_blocking(move || -> AppResult<_> {
        let (compiled, check_yaml) = compile_profile_and_check_yaml_for_os(
            &raw_for_compile,
            &settings_for_compile,
            &target_for_compile,
            cfg!(target_os = "windows"),
            svc_managed,
            !svc_managed,
        )?;
        let check_pair = if let Some(cfg) = check_yaml {
            let binary = resolve_binary_for_state(settings_for_compile.core_binary_path.as_deref())
                .map_err(AppError::Core)?;
            Some((binary, cfg))
        } else {
            None
        };
        Ok((compiled, check_pair))
    })
    .await
    .map_err(|e| AppError::Core(format!("Reload compile task failed: {e}")))??;

    if let Some((ref binary, ref check_cfg)) = check_pair {
        let _ = check_config_if_needed(app, state, binary, None, check_cfg, Some(&target_work_dir))
            .await?;
    }

    let runtime_path = state.paths.runtime_config_file();
    let runtime_for_write = runtime_path.clone();
    let yaml_bytes = compiled.yaml.clone().into_bytes();
    tokio::task::spawn_blocking(move || write_private_file_sync(&runtime_for_write, &yaml_bytes))
        .await
        .map_err(|e| AppError::Core(format!("Failed to write runtime config: {e}")))??;

    let controller = state.core_status.lock().await.controller.clone();
    let reload_ok = if svc_managed {
        push_payload_with_progress(app, state, &controller, &compiled.yaml)
            .await
            .is_ok()
    } else {
        let client = controller_http_client();
        let url = format!("{}/configs", controller_base_url(&controller));
        let mut req = client
            .put(&url)
            .timeout(Duration::from_secs(6))
            .json(&serde_json::json!({
                "path": runtime_path.to_string_lossy().to_string()
            }));
        if !controller.secret.is_empty() {
            req = req.bearer_auth(&controller.secret);
        }
        matches!(req.send().await, Ok(resp) if resp.status().is_success())
    };

    if reload_ok {
        if let Some((binary, _)) = check_pair {
            let cache_file = state.paths.core_check_cache_file();
            let work_dir = state.paths.work_dir.clone();
            let yaml_for_stamp = compiled.yaml.clone();
            let target_for_stamp = target_work_dir.clone();
            let _ = tokio::task::spawn_blocking(move || {
                if let Ok(stamp) = compute_core_check_stamp(
                    &work_dir,
                    Some(&target_for_stamp),
                    &binary,
                    &yaml_for_stamp,
                ) {
                    record_check_cache_stamp(&cache_file, stamp);
                }
            })
            .await;
        }
        *state.active_proxy_port.lock().await = compiled.proxy_port;
        let snap = {
            let mut status = state.core_status.lock().await;
            status.active_profile_id = Some(active_meta.id);
            status.active_profile_name = Some(active_meta.name);
            status.proxy_port = compiled.proxy_port;
            status.tun_enabled = compiled.tun_enabled;
            if settings.manual_controller.is_none() {
                status.controller = compiled.controller.clone();
            }
            let snap = status.clone();
            emit_core_status(app, &snap);
            snap
        };
        save_session_async(state, &snap).await;
        crate::sysproxy::sync_system_proxy_with_core(app, state, true).await;
        Ok(())
    } else {
        if state.quitting_flag.load(Ordering::SeqCst) {
            return Ok(());
        }
        if tun_needs_privilege_with_yaml(app, state, &settings, &raw_yaml).await? {
            return Ok(());
        }
        let _ = stop_core_locked(app, state).await;
        start_core_locked(app, state).await?;
        Ok(())
    }
}

const LOG_TAIL_CHUNK_BYTES: usize = 64 * 1024;

fn read_last_lines_with_chunk(path: &Path, max_lines: usize, chunk_size: usize) -> Vec<String> {
    let cap = max_lines.clamp(1, 5000);
    let step = chunk_size.max(1);
    let Ok(mut file) = std::fs::File::open(path) else {
        return Vec::new();
    };
    let Ok(file_len) = file.seek(SeekFrom::End(0)) else {
        return Vec::new();
    };
    if file_len == 0 {
        return Vec::new();
    }

    let mut pos = file_len;
    let mut chunks: Vec<Vec<u8>> = Vec::new();
    let mut newlines = 0usize;
    let mut cut_in_earliest: Option<usize> = None;

    while pos > 0 {
        let read_len = (pos.min(step as u64)) as usize;
        pos -= read_len as u64;
        if file.seek(SeekFrom::Start(pos)).is_err() {
            return Vec::new();
        }
        let mut buf = vec![0u8; read_len];
        if file.read_exact(&mut buf).is_err() {
            return Vec::new();
        }

        let scan_end = if pos + (read_len as u64) == file_len && buf.last() == Some(&b'\n') {
            read_len - 1
        } else {
            read_len
        };

        for idx in (0..scan_end).rev() {
            if buf[idx] == b'\n' {
                newlines += 1;
                if newlines == cap {
                    cut_in_earliest = Some(idx + 1);
                    break;
                }
            }
        }
        chunks.push(buf);
        if cut_in_earliest.is_some() {
            break;
        }
    }

    let total_bytes: usize = chunks
        .iter()
        .enumerate()
        .map(|(i, c)| {
            if i + 1 == chunks.len() {
                c.len().saturating_sub(cut_in_earliest.unwrap_or(0))
            } else {
                c.len()
            }
        })
        .sum();
    let mut combined = Vec::with_capacity(total_bytes);
    for (i, c) in chunks.iter().enumerate().rev() {
        let start = if i + 1 == chunks.len() {
            cut_in_earliest.unwrap_or(0)
        } else {
            0
        };
        combined.extend_from_slice(&c[start..]);
    }

    String::from_utf8_lossy(&combined)
        .lines()
        .map(str::to_string)
        .collect()
}

fn read_rotated_log_tail_lines(
    log_path: &Path,
    max_lines: usize,
    chunk_size: usize,
) -> Vec<String> {
    rotate_log_if_needed(log_path);
    let _guard = log_rotate_lock().lock().unwrap_or_else(|e| e.into_inner());
    let cap = max_lines.clamp(1, 5000);
    let mut current = read_last_lines_with_chunk(log_path, cap, chunk_size);
    if current.len() < cap {
        let backup = log_path.with_extension("log.old");
        if backup.is_file() {
            let needed = cap - current.len();
            let mut older = read_last_lines_with_chunk(&backup, needed, chunk_size);
            older.append(&mut current);
            return older;
        }
    }
    current
}

pub async fn read_core_log_tail(state: &AppState, max_lines: usize) -> AppResult<LogTailResult> {
    let log_path = state.paths.core_log_file();
    let path_str = log_path.to_string_lossy().to_string();
    if !log_path.is_file() && !log_path.with_extension("log.old").is_file() {
        return Ok(LogTailResult {
            path: path_str,
            lines: Vec::new(),
        });
    }
    let secret = state.core_status.lock().await.controller.secret.clone();
    let lines = tokio::task::spawn_blocking(move || -> Vec<String> {
        read_rotated_log_tail_lines(&log_path, max_lines, LOG_TAIL_CHUNK_BYTES)
            .into_iter()
            .map(|line| redact_line(&line, &secret))
            .collect()
    })
    .await
    .map_err(|e| AppError::Core(format!("Failed to read core log: {e}")))?;

    Ok(LogTailResult {
        path: path_str,
        lines,
    })
}

#[cfg(test)]
mod check_tests {
    use super::{
        check_error_detail, exit_reason, geodata_download, geodata_installed,
        scan_core_log_geodata, take_log_geodata, update_geodata_state, without_privilege_errors,
        GeodataDownload, Language,
    };
    use std::io::Write;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;
    use std::time::Duration;

    #[test]
    fn import_check_ignores_missing_privileges() {
        let config = without_privilege_errors("config:\n  mode: rule\n").unwrap();
        assert_eq!(
            config,
            "config:\n  mode: rule\n  on-unprivileged: degrade\n"
        );
    }

    #[test]
    fn names_the_port_that_is_in_use() {
        let taken = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let address = taken.local_addr().unwrap().to_string();
        let log = std::env::temp_dir().join(format!("calibox-log-{}", uuid::Uuid::new_v4()));
        std::fs::write(&log, "Error: old\nError: Address in use (os error 98)\n").unwrap();
        let config = format!("api:\n  listen: {address}\n");
        let reason = exit_reason(&log, 11, &config, Language::from_setting("en-US")).unwrap();
        std::fs::remove_file(&log).unwrap();
        assert!(reason.contains(&address), "{reason}");
    }

    #[test]
    fn reads_the_progress_of_a_database_download() {
        let line = "2026-12-27T03:56:20Z  INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=1024 total=4096\n";
        assert_eq!(
            geodata_download(line),
            Some(GeodataDownload {
                name: "geosite.dat".to_string(),
                received: 1024,
                total: 4096
            })
        );
        assert_eq!(geodata_download("INFO database installed file=\"a\""), None);
        assert_eq!(
            geodata_installed(
                "2026-12-27T03:56:25Z  INFO calibox::upgrade: database installed file=\"geosite.dat\"\n"
            ),
            Some("geosite.dat")
        );
        assert_eq!(geodata_installed(line), None);
    }

    #[test]
    fn log_stream_of_the_service_gives_the_download_progress() {
        let mut buffer = concat!(
            r#"{"type":"info","payload":"downloading a missing database file=geoip.dat received=5 total=9"}"#,
            "\n",
            r#"{"type":"info","payload":"other"}"#,
            "\n{\"type\":\"info\",\"pay",
        )
        .as_bytes()
        .to_vec();
        let progress = GeodataDownload {
            name: "geoip.dat".to_string(),
            received: 5,
            total: 9,
        };
        assert_eq!(take_log_geodata(&mut buffer), Some(Some(progress)));
        buffer.extend_from_slice(b"load\":\"database installed file=geoip.dat\"}\n");
        assert_eq!(take_log_geodata(&mut buffer), Some(None));
        assert!(buffer.is_empty());
    }

    #[test]
    fn geodata_state_deduplicates_and_log_scanner_tracks_streaming_and_completion() {
        let slot = std::sync::Mutex::new(None);
        let p1 = GeodataDownload {
            name: "geosite.dat".to_string(),
            received: 0,
            total: 0,
        };
        assert_eq!(update_geodata_state(&slot, None), None);
        assert_eq!(
            update_geodata_state(&slot, Some(p1.clone())),
            Some(Some(p1.clone()))
        );
        assert_eq!(update_geodata_state(&slot, Some(p1)), None);
        assert_eq!(update_geodata_state(&slot, None), Some(None));

        let log = std::env::temp_dir().join(format!("calibox-geolog-{}", uuid::Uuid::new_v4()));
        std::fs::write(&log, b"boot line\n").unwrap();
        let mut offset = std::fs::metadata(&log).unwrap().len();
        assert_eq!(scan_core_log_geodata(&log, &mut offset), (None, false));

        // Partial line without newline waits for completion
        {
            let mut f = std::fs::OpenOptions::new().append(true).open(&log).unwrap();
            write!(
                f,
                "2026-12-28T00:00:01Z INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=2048"
            )
            .unwrap();
        }
        assert_eq!(scan_core_log_geodata(&log, &mut offset), (None, false));

        // Finishing the line emits progress
        {
            let mut f = std::fs::OpenOptions::new().append(true).open(&log).unwrap();
            writeln!(f, " total=8192").unwrap();
        }
        assert_eq!(
            scan_core_log_geodata(&log, &mut offset),
            (
                Some(Some(GeodataDownload {
                    name: "geosite.dat".to_string(),
                    received: 2048,
                    total: 8192,
                })),
                true
            )
        );

        // Installed followed by second database (`geoip.dat`) surfaces `geoip.dat`, then `None` on install
        {
            let mut f = std::fs::OpenOptions::new().append(true).open(&log).unwrap();
            writeln!(
                f,
                "2026-12-28T00:00:02Z INFO calibox::upgrade: database installed file=\"geosite.dat\""
            )
            .unwrap();
            writeln!(
                f,
                "2026-12-28T00:00:02Z INFO calibox::upgrade: downloading a missing database file=\"geoip.dat\" received=512 total=1024"
            )
            .unwrap();
        }
        assert_eq!(
            scan_core_log_geodata(&log, &mut offset),
            (
                Some(Some(GeodataDownload {
                    name: "geoip.dat".to_string(),
                    received: 512,
                    total: 1024,
                })),
                true
            )
        );

        {
            let mut f = std::fs::OpenOptions::new().append(true).open(&log).unwrap();
            writeln!(
                f,
                "2026-12-28T00:00:03Z INFO calibox::upgrade: database installed file=\"geoip.dat\""
            )
            .unwrap();
        }
        assert_eq!(scan_core_log_geodata(&log, &mut offset), (Some(None), true));
        let _ = std::fs::remove_file(&log);
    }

    #[test]
    fn check_error_leaves_out_warnings() {
        let stderr = "2026-12-26T03:56:20Z  WARN calibox: proxy.tun disabled\nWarnings (1 privilege degradation(s)):\n  [WARN priv.tun.disable] proxy.tun: proxy.tun disabled\nError: rule 277\n\nCaused by:\n    missing geosite.dat in /work\n";
        assert_eq!(
            check_error_detail(stderr, ""),
            "rule 277: missing geosite.dat in /work"
        );
        assert_eq!(
            check_error_detail(
                "Error: dns\n\nCaused by:\n    0: ns\n    1: bad address\n",
                ""
            ),
            "dns: ns: bad address"
        );
    }

    #[test]
    fn listen_addresses_collects_api_inbounds_and_dns_fallback() {
        let addrs = super::listen_addresses(
            "api:\n  listen: 127.0.0.1:9090\ninbounds:\n  - listen: 127.0.0.1:7890\n",
        );
        assert_eq!(
            addrs,
            vec![
                "127.0.0.1:9090".to_string(),
                "127.0.0.1:7890".to_string(),
                "127.0.0.1:1053".to_string()
            ]
        );

        let custom_dns = super::listen_addresses("dns:\n  listen: 127.0.0.1:5353\n");
        assert_eq!(custom_dns, vec!["127.0.0.1:5353".to_string()]);
    }

    #[tokio::test]
    async fn rotates_oversized_core_log_in_place_while_open_and_stitches_tail() {
        let root = std::env::temp_dir().join(format!("calibox-log-rot-{}", uuid::Uuid::new_v4()));
        let paths = crate::state::AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();
        let state = crate::state::AppState::new(paths, crate::state::AppSettings::default());
        state.core_status.lock().await.controller.secret = "s3cr3t-token".to_string();
        let log_path = state.paths.core_log_file();
        let backup_path = log_path.with_extension("log.old");

        std::fs::write(&log_path, b"small log\n").unwrap();
        super::rotate_log_if_needed(&log_path);
        assert!(log_path.is_file());
        assert!(!backup_path.exists());
        std::fs::remove_file(&log_path).unwrap();

        // Keep an active append handle open across rotation (simulates running calibox-core on Linux & Windows)
        let mut writer = super::open_core_log_for_append(&log_path).unwrap();
        for i in 1..=80 {
            writeln!(
                writer,
                "2026-12-28T00:00:00Z INFO line-{i:04} auth=s3cr3t-token payload-padding-0123456789"
            )
            .unwrap();
        }
        writer.flush().unwrap();
        let size_before = std::fs::metadata(&log_path).unwrap().len();
        assert!(size_before > 4096);

        super::rotate_log_with_limits(&log_path, 4096, 900);
        assert!(log_path.is_file(), "active log file must remain in place");
        assert!(backup_path.is_file(), "older log window must be archived");
        let size_after = std::fs::metadata(&log_path).unwrap().len();
        assert!(
            size_after > 0 && size_after <= 900,
            "size_after={size_after}"
        );

        // Continue writing through the same open handle without reopening
        writeln!(writer, "2026-12-28T00:00:01Z INFO line-0081 post-rotate").unwrap();
        writeln!(
            writer,
            "2026-12-28T00:00:02Z INFO line-0082 auth=s3cr3t-token"
        )
        .unwrap();
        writer.flush().unwrap();

        let raw_active = std::fs::read(&log_path).unwrap();
        assert!(
            !raw_active.contains(&0),
            "append handle must write at truncated EOF without sparse NUL hole"
        );

        let stitched = super::read_core_log_tail(&state, 30).await.unwrap();
        assert_eq!(stitched.lines.len(), 30);
        assert!(stitched.lines[0].contains("line-0053"));
        assert!(stitched.lines[27].contains("line-0080"));
        assert!(stitched.lines[28].contains("line-0081 post-rotate"));
        assert!(stitched.lines[29].contains("line-0082 auth=<redacted>"));
        assert!(stitched.lines.iter().all(|l| !l.contains("s3cr3t-token")));

        drop(writer);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn read_core_log_tail_slices_last_lines_and_redacts_secret() {
        let root = std::env::temp_dir().join(format!("calibox-log-tail-{}", uuid::Uuid::new_v4()));
        let paths = crate::state::AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();
        let state = crate::state::AppState::new(paths, crate::state::AppSettings::default());
        state.core_status.lock().await.controller.secret = "s3cr3t-token".to_string();

        // Missing file -> empty lines
        let empty = super::read_core_log_tail(&state, 10).await.unwrap();
        assert!(empty.lines.is_empty());

        std::fs::write(
            state.paths.core_log_file(),
            "line-1\nline-2 token=s3cr3t-token\nline-3 ok\nline-4 s3cr3t-token end\n",
        )
        .unwrap();
        let tail = super::read_core_log_tail(&state, 3).await.unwrap();
        assert_eq!(
            tail.lines,
            vec![
                "line-2 token=<redacted>".to_string(),
                "line-3 ok".to_string(),
                "line-4 <redacted> end".to_string(),
            ]
        );

        // Multi-chunk backward scan across UTF-8 multibyte, CRLF, and no-trailing-newline edges
        let chunked_path = root.join("chunked.log");
        let payload = "第一行 αβγ\r\n第二行 节点连接正常\n第三行 流量统计\r\n第四行 尾部无换行";
        std::fs::write(&chunked_path, payload.as_bytes()).unwrap();
        for step in [1usize, 5, 7, 17, 64, 4096] {
            assert_eq!(
                super::read_last_lines_with_chunk(&chunked_path, 2, step),
                vec![
                    "第三行 流量统计".to_string(),
                    "第四行 尾部无换行".to_string()
                ]
            );
            assert_eq!(
                super::read_last_lines_with_chunk(&chunked_path, 10, step),
                vec![
                    "第一行 αβγ".to_string(),
                    "第二行 节点连接正常".to_string(),
                    "第三行 流量统计".to_string(),
                    "第四行 尾部无换行".to_string(),
                ]
            );
        }

        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn check_config_with_cache_skips_repeat_runs_and_rechecks_on_changes() {
        let root =
            std::env::temp_dir().join(format!("calibox-check-cache-{}", uuid::Uuid::new_v4()));
        let paths = crate::state::AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();
        let mut settings = crate::state::AppSettings::default();
        settings.language = "en-US".to_string();
        let state = crate::state::AppState::new(paths, settings);

        let bin_dir = root.join("bin");
        std::fs::create_dir_all(&bin_dir).unwrap();
        let count_file = root.join("check-count.log");

        #[cfg(unix)]
        let fake_core = {
            use std::os::unix::fs::PermissionsExt;
            let script_path = bin_dir.join("fake-calibox-core.sh");
            let script = format!(
                "#!/bin/sh\necho x >> \"{}\"\nwork=\"$2\"\ncfg=\"$4\"\nif [ ! -f \"$work/geosite.dat\" ]; then\n  echo '2026-12-28T00:00:00Z INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=512 total=512' >&2\n  printf 'geodata-v1' > \"$work/geosite.dat\"\nfi\nif grep -q 'INVALID_OUTBOUND' \"$cfg\"; then\n  echo 'WARN ignored warning' >&2\n  echo 'Error: unknown outbound type INVALID_OUTBOUND' >&2\n  exit 1\nfi\nexit 0\n",
                count_file.display()
            );
            std::fs::write(&script_path, script).unwrap();
            std::fs::set_permissions(&script_path, std::fs::Permissions::from_mode(0o755)).unwrap();
            script_path
        };

        #[cfg(windows)]
        let fake_core = {
            let script_path = bin_dir.join("fake-calibox-core.cmd");
            let script = format!(
                "@echo off\r\necho x>>\"{}\"\r\nset \"WORK=%~2\"\r\nset \"CFG=%~4\"\r\nif not exist \"%WORK%\\geosite.dat\" (\r\n  echo 2026-12-28T00:00:00Z INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=512 total=512>&2\r\n  <nul set /p =geodata-v1>\"%WORK%\\geosite.dat\"\r\n)\r\nfindstr /C:\"INVALID_OUTBOUND\" \"%CFG%\" >NUL\r\nif %ERRORLEVEL% EQU 0 (\r\n  echo Error: unknown outbound type INVALID_OUTBOUND>&2\r\n  exit /b 1\r\n)\r\nexit /b 0\r\n",
                count_file.display()
            );
            std::fs::write(&script_path, script).unwrap();
            script_path
        };

        let invocations = || -> usize {
            std::fs::read_to_string(&count_file)
                .map(|s| s.lines().count())
                .unwrap_or(0)
        };

        let valid_yaml = "config:\n  mode: rule\noutbounds:\n  - name: DIRECT\n    type: direct\n";
        let saw_geo = Arc::new(AtomicUsize::new(0));
        let saw_geo_cb = Arc::clone(&saw_geo);

        // 1. First check runs subprocess, downloads geosite.dat, and caches post-check stamp
        let ran1 =
            super::check_config_with_cache(&state, &fake_core, None, valid_yaml, None, move |p| {
                if p.is_some() {
                    saw_geo_cb.fetch_add(1, Ordering::SeqCst);
                }
            })
            .await
            .unwrap();
        assert!(ran1);
        assert_eq!(invocations(), 1);
        assert_eq!(saw_geo.load(Ordering::SeqCst), 1);
        assert!(state.paths.work_dir.join("geosite.dat").is_file());

        // 2. Identical config + binary + GEO data skips --check
        let ran2 =
            super::check_config_with_cache(&state, &fake_core, None, valid_yaml, None, |_| {})
                .await
                .unwrap();
        assert!(!ran2);
        assert_eq!(invocations(), 1);

        // 3. Changing GEO file content invalidates stamp and re-runs --check
        std::fs::write(state.paths.work_dir.join("geosite.dat"), b"geodata-v2-new").unwrap();
        let ran3 =
            super::check_config_with_cache(&state, &fake_core, None, valid_yaml, None, |_| {})
                .await
                .unwrap();
        assert!(ran3);
        assert_eq!(invocations(), 2);

        // 4. Changing core binary bytes invalidates stamp and re-runs --check
        {
            let mut bin_append = std::fs::OpenOptions::new()
                .append(true)
                .open(&fake_core)
                .unwrap();
            writeln!(bin_append).unwrap();
        }
        let ran4 =
            super::check_config_with_cache(&state, &fake_core, None, valid_yaml, None, |_| {})
                .await
                .unwrap();
        assert!(ran4);
        assert_eq!(invocations(), 3);

        // 5. Bad config fails with exact user-facing error and is never cached
        let bad_yaml =
            "config:\n  mode: rule\noutbounds:\n  - name: bad\n    type: INVALID_OUTBOUND\n";
        let err1 = super::check_config_with_cache(&state, &fake_core, None, bad_yaml, None, |_| {})
            .await
            .unwrap_err()
            .to_string();
        assert!(
            err1.contains("Configuration check failed: unknown outbound type INVALID_OUTBOUND"),
            "err1={err1}"
        );
        assert_eq!(invocations(), 4);

        let err2 = super::check_config_with_cache(&state, &fake_core, None, bad_yaml, None, |_| {})
            .await
            .unwrap_err()
            .to_string();
        assert_eq!(err1, err2);
        assert_eq!(invocations(), 5);

        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn handle_unexpected_core_exit_enforces_backoff_cap_proxy_withdrawal_stop_and_maintenance(
    ) {
        let root =
            std::env::temp_dir().join(format!("calibox-autorestart-{}", uuid::Uuid::new_v4()));
        let paths = crate::state::AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();
        let mut settings = crate::state::AppSettings::default();
        settings.language = "en-US".to_string();
        settings.system_proxy_enabled = true;
        let state = crate::state::AppState::new(paths, settings);

        let backoffs = [
            Duration::from_millis(5),
            Duration::from_millis(10),
            Duration::from_millis(15),
        ];

        // Case 1: 3 consecutive failures -> immediate proxy withdrawal before attempts, capped at 3 retries, clear error
        let gen1 = state.bump_core_lifecycle();
        state.core_status.lock().await.state = crate::state::CoreRunState::Running;
        let events = Arc::new(std::sync::Mutex::new(Vec::<String>::new()));
        let attempts = Arc::new(AtomicUsize::new(0));
        let exhausted_msg = Arc::new(std::sync::Mutex::new(None::<String>));

        super::handle_unexpected_core_exit(
            &state,
            gen1,
            "exit status 1".to_string(),
            &backoffs,
            {
                let events = Arc::clone(&events);
                move |snap| {
                    let events = Arc::clone(&events);
                    async move {
                        assert_eq!(snap.state, crate::state::CoreRunState::Starting);
                        events.lock().unwrap().push("withdraw_proxy".to_string());
                    }
                }
            },
            {
                let events = Arc::clone(&events);
                let attempts = Arc::clone(&attempts);
                move || {
                    let n = attempts.fetch_add(1, Ordering::SeqCst) + 1;
                    events.lock().unwrap().push(format!("attempt_{n}"));
                    async move {
                        Err(crate::error::AppError::Core(
                            "bind 127.0.0.1:7890 failed".to_string(),
                        ))
                    }
                }
            },
            {
                let events = Arc::clone(&events);
                let exhausted_msg = Arc::clone(&exhausted_msg);
                move |msg| {
                    events.lock().unwrap().push("exhausted".to_string());
                    *exhausted_msg.lock().unwrap() = Some(msg);
                    async {}
                }
            },
        )
        .await;

        assert_eq!(attempts.load(Ordering::SeqCst), 3);
        assert_eq!(
            *events.lock().unwrap(),
            vec![
                "withdraw_proxy",
                "attempt_1",
                "attempt_2",
                "attempt_3",
                "exhausted"
            ]
        );
        let msg = exhausted_msg.lock().unwrap().clone().unwrap();
        assert!(msg.contains("3 attempts"), "msg={msg}");
        assert!(msg.contains("bind 127.0.0.1:7890 failed"), "msg={msg}");
        assert!(msg.contains("System proxy was turned off"), "msg={msg}");

        // Case 2: Succeeds on 2nd attempt -> stops retrying and never fires exhausted
        state.auto_restart_failures.store(0, Ordering::SeqCst);
        let gen2 = state.bump_core_lifecycle();
        let attempts2 = Arc::new(AtomicUsize::new(0));
        let exhausted2 = Arc::new(AtomicUsize::new(0));
        super::handle_unexpected_core_exit(
            &state,
            gen2,
            "crash".to_string(),
            &backoffs,
            |_| async {},
            {
                let attempts2 = Arc::clone(&attempts2);
                move || {
                    let n = attempts2.fetch_add(1, Ordering::SeqCst) + 1;
                    async move {
                        if n < 2 {
                            Err(crate::error::AppError::Core("transient".to_string()))
                        } else {
                            Ok(crate::state::CoreStatus::default())
                        }
                    }
                }
            },
            {
                let exhausted2 = Arc::clone(&exhausted2);
                move |_| {
                    exhausted2.fetch_add(1, Ordering::SeqCst);
                    async {}
                }
            },
        )
        .await;
        assert_eq!(attempts2.load(Ordering::SeqCst), 2);
        assert_eq!(exhausted2.load(Ordering::SeqCst), 0);

        // Case 3: Intentional user stop during backoff wakes and aborts immediately
        state.auto_restart_failures.store(0, Ordering::SeqCst);
        let gen3 = state.bump_core_lifecycle();
        let attempts3 = Arc::new(AtomicUsize::new(0));
        let exhausted3 = Arc::new(AtomicUsize::new(0));
        let long_backoffs = [
            Duration::from_secs(10),
            Duration::from_secs(10),
            Duration::from_secs(10),
        ];
        let started = tokio::time::Instant::now();
        tokio::join!(
            super::handle_unexpected_core_exit(
                &state,
                gen3,
                "crash".to_string(),
                &long_backoffs,
                |_| async {},
                {
                    let attempts3 = Arc::clone(&attempts3);
                    move || {
                        attempts3.fetch_add(1, Ordering::SeqCst);
                        async { Ok(crate::state::CoreStatus::default()) }
                    }
                },
                {
                    let exhausted3 = Arc::clone(&exhausted3);
                    move |_| {
                        exhausted3.fetch_add(1, Ordering::SeqCst);
                        async {}
                    }
                },
            ),
            async {
                tokio::time::sleep(Duration::from_millis(20)).await;
                state.bump_core_lifecycle();
            }
        );
        assert!(started.elapsed() < Duration::from_secs(2));
        assert_eq!(attempts3.load(Ordering::SeqCst), 0);
        assert_eq!(exhausted3.load(Ordering::SeqCst), 0);

        // Case 4: during an upgrade nothing happens, afterwards the core is started again
        state.auto_restart_failures.store(0, Ordering::SeqCst);
        let gen4 = state.bump_core_lifecycle();
        let maintenance = state.enter_core_maintenance();
        let prepared4 = AtomicUsize::new(0);
        let attempts4 = AtomicUsize::new(0);
        tokio::join!(
            super::handle_unexpected_core_exit(
                &state,
                gen4,
                "crash".to_string(),
                &backoffs,
                |_| {
                    prepared4.fetch_add(1, Ordering::SeqCst);
                    async {}
                },
                || {
                    attempts4.fetch_add(1, Ordering::SeqCst);
                    async { Ok(crate::state::CoreStatus::default()) }
                },
                |_| async {},
            ),
            async {
                tokio::time::sleep(Duration::from_millis(50)).await;
                assert_eq!(prepared4.load(Ordering::SeqCst), 0);
                assert_eq!(attempts4.load(Ordering::SeqCst), 0);
                drop(maintenance);
            }
        );
        assert_eq!(prepared4.load(Ordering::SeqCst), 1);
        assert_eq!(attempts4.load(Ordering::SeqCst), 1);

        let _ = std::fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn adds_nodes_with_the_core_and_leaves_no_files() {
        use super::*;
        use crate::state::{AppPaths, AppSettings};
        use std::os::unix::fs::PermissionsExt;
        let root = std::env::temp_dir().join(format!("calibox-nodes-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        std::fs::create_dir_all(&root).unwrap();
        let core = root.join("calibox-core");
        std::fs::write(
            &core,
            "#!/bin/sh\n\
             case \"$(cat \"$6\")\" in bad*) echo 'Error: no share links found' >&2; exit 1;; esac\n\
             cat \"$5\" \"$6\" > \"$4\"\n\
             echo 'INFO a log line'\n\
             echo '{\"group\":\"Main\",\"nodes\":[\"a\"],\"warnings\":[]}'\n",
        )
        .unwrap();
        std::fs::set_permissions(&core, std::fs::Permissions::from_mode(0o755)).unwrap();
        let settings = AppSettings {
            core_binary_path: Some(core.to_string_lossy().into_owned()),
            ..AppSettings::default()
        };
        let state = AppState::new(paths, settings);
        let (yaml, added) = add_nodes_to_yaml(&state, "a: 1\n", "vless://x\n")
            .await
            .unwrap();
        assert_eq!(yaml, "a: 1\nvless://x\n");
        assert_eq!(added.nodes, ["a"]);
        assert_eq!(added.group.as_deref(), Some("Main"));
        let error = add_nodes_to_yaml(&state, "a: 1\n", "bad")
            .await
            .unwrap_err();
        assert!(error.to_string().contains("no share links found"));
        let left = std::fs::read_dir(state.paths.work_dir.join("tmp")).unwrap();
        assert_eq!(left.count(), 0);
        std::fs::remove_dir_all(root).unwrap();
    }
}
