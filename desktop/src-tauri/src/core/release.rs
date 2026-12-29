//! Cores that were released after the one that comes with the app.
use std::cmp::Ordering;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::core::manager::probe_core_version;
use crate::error::{AppError, AppResult};
use crate::platform::{self, CORE_BINARY_NAME};
use crate::state::{AppPaths, AppState, CoreRelease, CoreRunState};

const RELEASES: &str = "https://api.github.com/repos/jadrens/calibox-core/releases?per_page=20";
const DOWNLOADS: &str = "https://github.com/jadrens/calibox-core/releases/download/";
const MAX_SIZE: u64 = 200 << 20;
/// The version that comes with the app, from `core.sha256`.
pub const BUNDLED: &str = env!("CALIBOX_CORE_VERSION");
/// `-noncommercial` if the app comes with the core that contains tsubasa, otherwise empty.
pub const EDITION: &str = env!("CALIBOX_EDITION");

/// `alpha-v0.1.0`, `beta-v0.2.0` or `v1.0.0`.
#[derive(Debug, PartialEq, Eq, PartialOrd, Ord)]
struct Version([u32; 3], Stage);

#[derive(Debug, PartialEq, Eq, PartialOrd, Ord)]
enum Stage {
    Alpha,
    Beta,
    Final,
}

impl Version {
    fn parse(tag: &str) -> Option<Self> {
        let (stage, numbers) = match tag.split_once("-v") {
            Some(("alpha", rest)) => (Stage::Alpha, rest),
            Some(("beta", rest)) => (Stage::Beta, rest),
            Some(_) => return None,
            None => (Stage::Final, tag.strip_prefix('v')?),
        };
        let mut parts = numbers.split('.').map(|part| part.parse().ok());
        let numbers = [parts.next()??, parts.next()??, parts.next()??];
        parts.next().is_none().then_some(Self(numbers, stage))
    }
}

fn is_newer(tag: &str, than: &str) -> bool {
    match (Version::parse(tag), Version::parse(than)) {
        (Some(a), Some(b)) => a.cmp(&b) == Ordering::Greater,
        _ => false,
    }
}

/// The downloaded core in use.
#[derive(Debug, Clone, Serialize, Deserialize)]
struct Installed {
    version: String,
    /// Of the program, not of the archive.
    sha256: String,
}

fn directory(paths: &AppPaths) -> PathBuf {
    paths.data_dir.join(format!("cores{EDITION}"))
}

fn installed(dir: &Path) -> Option<Installed> {
    let text = std::fs::read(dir.join("current.json")).ok()?;
    let installed: Installed = serde_json::from_slice(&text).ok()?;
    is_newer(&installed.version, BUNDLED).then_some(installed)
}

fn checked_binary(dir: &Path) -> Option<PathBuf> {
    let installed = installed(dir)?;
    let binary = dir.join(&installed.version).join(CORE_BINARY_NAME);
    let sha256 = platform::sha256_file_cached(&binary).ok()?;
    if sha256 != installed.sha256 {
        tracing::warn!("the downloaded core was changed, using the bundled one");
        return None;
    }
    Some(binary)
}

/// The downloaded core, unless the app comes with a newer one or the file has changed.
pub fn downloaded_core() -> Option<PathBuf> {
    checked_binary(&directory(&AppPaths::resolve()))
}

/// The newest version on this computer.
pub fn version() -> String {
    let dir = directory(&AppPaths::resolve());
    checked_binary(&dir)
        .and_then(|_| installed(&dir))
        .map_or_else(|| BUNDLED.to_string(), |installed| installed.version)
}

#[derive(Deserialize)]
struct Release {
    tag_name: String,
    draft: bool,
    assets: Vec<Asset>,
}

#[derive(Deserialize)]
struct Asset {
    name: String,
    size: u64,
    digest: Option<String>,
    browser_download_url: String,
}

fn archive_name(version: &str) -> String {
    let arch = match std::env::consts::ARCH {
        "aarch64" => "arm64",
        arch => arch,
    };
    let kind = if cfg!(windows) { "zip" } else { "tar.gz" };
    format!(
        "calibox-core-{version}-{}-{arch}{EDITION}.{kind}",
        std::env::consts::OS
    )
}

struct Download {
    version: String,
    url: String,
    sha256: String,
    size: u64,
}

/// Releases without a hash or with files from elsewhere are left out.
fn newest(releases: Vec<Release>, than: &str) -> Option<Download> {
    releases
        .into_iter()
        .filter(|release| !release.draft && is_newer(&release.tag_name, than))
        .filter_map(|release| {
            let name = archive_name(&release.tag_name);
            let asset = release
                .assets
                .into_iter()
                .find(|asset| asset.name == name)?;
            let sha256 = asset.digest?.strip_prefix("sha256:")?.to_ascii_lowercase();
            let valid = sha256.len() == 64
                && sha256.bytes().all(|b| b.is_ascii_hexdigit())
                && asset.size <= MAX_SIZE
                && asset.browser_download_url == format!("{DOWNLOADS}{}/{name}", release.tag_name);
            valid.then_some(Download {
                version: release.tag_name,
                url: asset.browser_download_url,
                sha256,
                size: asset.size,
            })
        })
        .max_by_key(|download| Version::parse(&download.version))
}

/// Through the core if it runs, because GitHub may not be reachable without it.
async fn client(state: &AppState) -> AppResult<reqwest::Client> {
    let mut builder = reqwest::Client::builder()
        .https_only(true)
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(Duration::from_secs(30))
        .user_agent(concat!("calibox-desktop/", env!("CALIBOX_DESKTOP_VERSION")));
    if state.core_status.lock().await.state == CoreRunState::Running {
        let port = *state.active_proxy_port.lock().await;
        builder = builder.proxy(reqwest::Proxy::all(format!("http://127.0.0.1:{port}"))?);
    }
    Ok(builder.build()?)
}

async fn find(client: &reqwest::Client) -> AppResult<Option<Download>> {
    let releases = client.get(RELEASES).send().await?.error_for_status()?;
    Ok(newest(releases.json().await?, &version()))
}

pub async fn check(state: &AppState) -> AppResult<Option<CoreRelease>> {
    let found = find(&client(state).await?).await?;
    Ok(found.map(|download| CoreRelease {
        current: version(),
        version: download.version,
        size: download.size,
    }))
}

/// Downloads the newest release and makes it the core that the app uses from now on.
pub async fn install(state: &AppState, mut progress: impl FnMut(u64, u64)) -> AppResult<()> {
    let client = client(state).await?;
    let Some(download) = find(&client).await? else {
        return Err(AppError::Core("The core is up to date".to_string()));
    };
    let mut response = client.get(&download.url).send().await?.error_for_status()?;
    let mut archive = Vec::new();
    while let Some(chunk) = response.chunk().await? {
        archive.extend_from_slice(&chunk);
        if archive.len() as u64 > download.size {
            break;
        }
        progress(archive.len() as u64, download.size);
    }
    if platform::sha256_bytes(&archive) != download.sha256 {
        return Err(AppError::Core(
            "The downloaded core does not match its SHA-256, so it was not installed".to_string(),
        ));
    }

    let dir = directory(&state.paths);
    let stage = dir.join(format!("new-{}", Uuid::new_v4()));
    let result = async {
        let sha256 = unpack(&stage, archive).await?;
        if probe_core_version(&stage.join(CORE_BINARY_NAME))
            .await
            .is_none()
        {
            return Err(AppError::Core(
                "The downloaded core does not run on this system".to_string(),
            ));
        }
        let target = dir.join(&download.version);
        if target.exists() {
            std::fs::remove_dir_all(&target)?;
        }
        std::fs::rename(&stage, &target)?;
        let installed = Installed {
            version: download.version.clone(),
            sha256,
        };
        let fresh = dir.join("current.new");
        std::fs::write(&fresh, serde_json::to_vec(&installed)?)?;
        std::fs::rename(&fresh, dir.join("current.json"))?;
        Ok(())
    }
    .await;
    let _ = std::fs::remove_dir_all(&stage);
    result
}

/// Returns the SHA-256 of the program.
async fn unpack(stage: &Path, archive: Vec<u8>) -> AppResult<String> {
    let stage = stage.to_path_buf();
    tokio::task::spawn_blocking(move || {
        std::fs::create_dir_all(&stage)?;
        let file = stage.join("archive");
        std::fs::write(&file, archive)?;
        let mut tar = Command::new(platform::tar_program().map_err(AppError::Core)?);
        tar.arg("-xf").arg(&file).arg("-C").arg(&stage);
        tar.args(["--strip-components", "1"]);
        platform::configure_std_command(&mut tar);
        let output = tar.output()?;
        if !output.status.success() {
            return Err(AppError::Core(format!(
                "Unpacking the core failed: {}",
                String::from_utf8_lossy(&output.stderr).trim()
            )));
        }
        std::fs::remove_file(&file)?;
        platform::sha256_file(&stage.join(CORE_BINARY_NAME)).map_err(AppError::Core)
    })
    .await
    .map_err(|e| AppError::Core(e.to_string()))?
}

/// Removes downloads that are not in use. One that still runs stays until the next time.
pub fn clean(paths: &AppPaths) {
    let dir = directory(paths);
    let current = installed(&dir).map(|installed| installed.version);
    for entry in std::fs::read_dir(&dir).into_iter().flatten().flatten() {
        let path = entry.path();
        if path.is_dir() && Some(entry.file_name()) != current.as_ref().map(Into::into) {
            let _ = std::fs::remove_dir_all(path);
        }
    }
}

/// Goes back to the core that comes with the app.
pub fn forget(paths: &AppPaths) -> AppResult<()> {
    match std::fs::remove_file(directory(paths).join("current.json")) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => Err(error.into()),
        _ => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(tag: &str, digest: Option<&str>) -> Release {
        let name = archive_name(tag);
        Release {
            tag_name: tag.to_string(),
            draft: false,
            assets: vec![Asset {
                size: 1,
                digest: digest.map(str::to_string),
                browser_download_url: format!("{DOWNLOADS}{tag}/{name}"),
                name,
            }],
        }
    }

    #[test]
    fn orders_versions() {
        let order = [
            "alpha-v0.1.0",
            "beta-v0.1.0",
            "v0.1.0",
            "alpha-v0.1.10",
            "v1.0.0",
        ];
        for pair in order.windows(2) {
            assert!(is_newer(pair[1], pair[0]), "{pair:?}");
            assert!(!is_newer(pair[0], pair[1]) && !is_newer(pair[0], pair[0]));
        }
        for tag in [
            "",
            "v1",
            "v1.2.3.4",
            "0.1.0",
            "dev-v9.0.0",
            "v9.0.x",
            "../v9.0.0",
        ] {
            assert!(!is_newer(tag, "alpha-v0.1.0"), "{tag}");
        }
        assert!(Version::parse(BUNDLED).is_some());
    }

    #[test]
    fn picks_the_newest_release_with_a_hash() {
        let hash = format!("sha256:{}", "Ab".repeat(32));
        let hash = Some(hash.as_str());
        let mut elsewhere = release("v5.0.0", hash);
        elsewhere.assets[0].browser_download_url = "https://example.org/core".to_string();
        let mut draft = release("v6.0.0", hash);
        draft.draft = true;
        let mut large = release("v7.0.0", hash);
        large.assets[0].size = MAX_SIZE + 1;
        let found = newest(
            vec![
                release("alpha-v0.2.0", hash),
                release("alpha-v0.10.0", hash),
                release("v2.0.0", None),
                release("v3.0.0", Some("sha256:12")),
                release("v4.0.0", Some("md5:12")),
                elsewhere,
                draft,
                large,
            ],
            "alpha-v0.1.0",
        )
        .unwrap();
        assert_eq!(found.version, "alpha-v0.10.0");
        assert_eq!(found.sha256, "ab".repeat(32));
        assert!(newest(vec![release("alpha-v0.1.0", hash)], "alpha-v0.1.0").is_none());
    }

    #[test]
    fn ignores_a_changed_or_older_core() {
        let dir = std::env::temp_dir().join(format!("calibox-cores-{}", Uuid::new_v4()));
        let set = |version: &str, sha256: &str| {
            let binary = dir.join(version).join(CORE_BINARY_NAME);
            std::fs::create_dir_all(binary.parent().unwrap()).unwrap();
            std::fs::write(&binary, "core").unwrap();
            let installed = Installed {
                version: version.to_string(),
                sha256: sha256.to_string(),
            };
            let text = serde_json::to_vec(&installed).unwrap();
            std::fs::write(dir.join("current.json"), text).unwrap();
            binary
        };
        let hash = platform::sha256_bytes(b"core");
        assert!(checked_binary(&dir).is_none());
        let binary = set("v999.0.0", &hash);
        assert_eq!(checked_binary(&dir), Some(binary.clone()));
        std::fs::write(&binary, "changed").unwrap();
        assert!(checked_binary(&dir).is_none());
        set(BUNDLED, &hash);
        assert!(checked_binary(&dir).is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
