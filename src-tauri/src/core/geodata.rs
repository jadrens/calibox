use std::path::Path;
use std::time::Duration;

use serde_yaml_ng::Value;
use tauri::{AppHandle, Emitter};
use tokio::io::AsyncWriteExt;
use uuid::Uuid;

use crate::error::{AppError, AppResult};

pub const MAX_BYTES: u64 = 256 * 1024 * 1024;

pub struct GeoFile {
    pub name: &'static str,
    source: &'static str,
    default_url: &'static str,
    error_marker: &'static str,
}

static GEO_FILES: [GeoFile; 3] = [
    GeoFile {
        name: "geoip.dat",
        source: "geoip",
        default_url:
            "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
        error_marker: "missing from geoip.dat and no MMDB available",
    },
    GeoFile {
        name: "geosite.dat",
        source: "geosite",
        default_url:
            "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
        error_marker: "missing geosite.dat in ",
    },
    GeoFile {
        name: "ASN.mmdb",
        source: "asn",
        default_url:
            "https://raw.githubusercontent.com/Loyalsoldier/geoip/release/GeoLite2-ASN.mmdb",
        error_marker: "no ASN.mmdb in ",
    },
];

#[cfg(target_os = "windows")]
pub fn file_names() -> impl Iterator<Item = &'static str> {
    GEO_FILES.iter().map(|file| file.name)
}

pub fn missing_file(detail: &str, work_dir: &Path) -> Option<&'static GeoFile> {
    GEO_FILES
        .iter()
        .find(|file| detail.contains(file.error_marker) && !work_dir.join(file.name).exists())
}

fn source_url(config: &str, file: &GeoFile) -> String {
    serde_yaml_ng::from_str::<Value>(config)
        .ok()
        .and_then(|root| {
            root.get("config")?
                .get("updates")?
                .get(file.source)?
                .get("url")?
                .as_str()
                .map(|url| url.trim().to_string())
        })
        .filter(|url| !url.is_empty())
        .unwrap_or_else(|| file.default_url.to_string())
}

pub async fn download(
    app: &AppHandle,
    work_dir: &Path,
    config: &str,
    file: &GeoFile,
    is_zh: bool,
) -> AppResult<()> {
    let _ = app.emit("geodata-download", file.name);
    fetch(work_dir, &source_url(config, file), file.name)
        .await
        .map_err(|err| {
            AppError::Core(if is_zh {
                format!(
                    "配置需要 {}，但自动下载失败：{err}。请检查网络，或在设置中更换下载地址",
                    file.name
                )
            } else {
                format!(
                    "The profile needs {}, but downloading it failed: {err}. Check the network or change its URL in Settings",
                    file.name
                )
            })
        })
}

async fn fetch(work_dir: &Path, url: &str, name: &str) -> Result<(), String> {
    if !url.starts_with("https://") {
        return Err("the URL must start with https://".to_string());
    }
    let client = reqwest::Client::builder()
        .https_only(true)
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(Duration::from_secs(30))
        .user_agent(concat!("calibox-desktop/", env!("CALIBOX_DESKTOP_VERSION")))
        .build()
        .map_err(|e| e.without_url().to_string())?;
    let mut resp = client
        .get(url)
        .send()
        .await
        .and_then(reqwest::Response::error_for_status)
        .map_err(|e| e.without_url().to_string())?;

    let part = work_dir.join(format!("{name}.{}.part", Uuid::new_v4()));
    let result = async {
        let mut out = tokio::fs::File::create(&part)
            .await
            .map_err(|e| e.to_string())?;
        let mut size = 0u64;
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| e.without_url().to_string())?
        {
            size += chunk.len() as u64;
            if size > MAX_BYTES {
                return Err("the file is too large".to_string());
            }
            out.write_all(&chunk).await.map_err(|e| e.to_string())?;
        }
        if size == 0 {
            return Err("the file is empty".to_string());
        }
        out.sync_all().await.map_err(|e| e.to_string())?;
        drop(out);
        tokio::fs::rename(&part, work_dir.join(name))
            .await
            .map_err(|e| e.to_string())
    }
    .await;
    if result.is_err() {
        let _ = tokio::fs::remove_file(&part).await;
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_missing_file_only_when_it_is_absent() {
        let dir = std::env::temp_dir().join(format!("calibox-geo-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let detail = "rule 277: missing geosite.dat in /work";
        assert_eq!(missing_file(detail, &dir).unwrap().name, "geosite.dat");
        assert!(missing_file("rule 3: unknown outbound", &dir).is_none());
        std::fs::write(dir.join("geosite.dat"), b"x").unwrap();
        assert!(missing_file(detail, &dir).is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn takes_the_url_of_the_profile_before_the_default() {
        let yaml = "config:\n  updates:\n    geosite:\n      url: https://example.com/site.dat\n";
        assert_eq!(
            source_url(yaml, &GEO_FILES[1]),
            "https://example.com/site.dat"
        );
        assert_eq!(source_url(yaml, &GEO_FILES[0]), GEO_FILES[0].default_url);
    }
}
