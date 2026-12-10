use std::collections::HashMap;
use std::time::{Duration, Instant};
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, USER_AGENT};
use tauri::{AppHandle, Emitter};

use crate::error::{AppError, AppResult};
use crate::state::{
    DownloadProxyConfig, DownloadProxyMode, ProfileProgressEvent, ProfileSubscriptionInfo,
};

const MAX_SUBSCRIPTION_BYTES: u64 = 16 * 1024 * 1024;
const DOWNLOAD_PROGRESS_THROTTLE: Duration = Duration::from_millis(100);

#[derive(Debug, Clone)]
pub struct DownloadedSubscription {
    pub yaml: String,
    pub subscription_info: Option<ProfileSubscriptionInfo>,
    pub update_interval_hours: Option<u64>,
    pub filename: Option<String>,
}

pub fn parse_subscription_userinfo(header: &str) -> Option<ProfileSubscriptionInfo> {
    let mut info = ProfileSubscriptionInfo::default();
    let mut matched = false;

    for part in header.split(';') {
        let Some((raw_k, raw_v)) = part.split_once('=') else {
            continue;
        };
        let key = raw_k.trim().to_ascii_lowercase();
        let val = raw_v.trim();
        match key.as_str() {
            "upload" => {
                if let Ok(n) = val.parse::<u64>() {
                    info.upload = Some(n);
                    matched = true;
                }
            }
            "download" => {
                if let Ok(n) = val.parse::<u64>() {
                    info.download = Some(n);
                    matched = true;
                }
            }
            "total" => {
                if let Ok(n) = val.parse::<u64>() {
                    info.total = Some(n);
                    matched = true;
                }
            }
            "expire" => {
                if let Ok(n) = val.parse::<i64>() {
                    info.expire = Some(n);
                    matched = true;
                }
            }
            _ => {}
        }
    }

    if matched {
        Some(info)
    } else {
        None
    }
}

pub fn parse_update_interval(header: &str) -> Option<u64> {
    header.trim().parse::<u64>().ok().filter(|&h| h > 0)
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (
                (bytes[i + 1] as char).to_digit(16),
                (bytes[i + 2] as char).to_digit(16),
            ) {
                out.push(((hi << 4) | lo) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn parse_content_disposition_filename(header: &str) -> Option<String> {
    let mut ext_name: Option<String> = None;
    let mut basic_name: Option<String> = None;

    for part in header.split(';') {
        let trimmed = part.trim();
        let Some((raw_k, raw_v)) = trimmed.split_once('=') else {
            continue;
        };
        let key = raw_k.trim().to_ascii_lowercase();
        let val = raw_v.trim().trim_matches('"').trim_matches('\'');

        if key == "filename*" {
            let encoded = val.split_once("''").map(|(_, rest)| rest).unwrap_or(val);
            let decoded = percent_decode(encoded).trim().to_string();
            if !decoded.is_empty() {
                ext_name = Some(decoded);
            }
        } else if key == "filename" {
            let decoded = percent_decode(val).trim().to_string();
            if !decoded.is_empty() {
                basic_name = Some(decoded);
            }
        }
    }

    ext_name.or(basic_name)
}

pub fn emit_progress(
    app: &AppHandle,
    profile_id: Option<&str>,
    stage: &str,
    downloaded_bytes: u64,
    total_bytes: Option<u64>,
    message: Option<String>,
) {
    let _ = app.emit(
        "profile-progress",
        ProfileProgressEvent {
            profile_id: profile_id.map(ToOwned::to_owned),
            stage: stage.to_string(),
            downloaded_bytes,
            total_bytes,
            message,
        },
    );
}

fn build_headers(custom: &HashMap<String, String>) -> AppResult<HeaderMap> {
    let mut map = HeaderMap::new();
    let mut has_ua = false;
    for (k, v) in custom {
        let name = HeaderName::from_bytes(k.trim().as_bytes())
            .map_err(|e| AppError::InvalidInput(format!("Invalid header name '{}': {}", k, e)))?;
        let val = HeaderValue::from_str(v.trim())
            .map_err(|e| AppError::InvalidInput(format!("Invalid header value for '{}': {}", k, e)))?;
        if name == USER_AGENT {
            has_ua = true;
        }
        map.insert(name, val);
    }
    if !has_ua {
        map.insert(USER_AGENT, HeaderValue::from_static("clash.meta"));
    }
    Ok(map)
}

fn normalize_proxy_url(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains("://") {
        trimmed.to_string()
    } else {
        format!("http://{}", trimmed)
    }
}

pub async fn download_subscription(
    app: &AppHandle,
    profile_id: Option<&str>,
    url: &str,
    headers: &HashMap<String, String>,
    download_proxy: &DownloadProxyConfig,
    mihomo_proxy_port: u16,
) -> AppResult<DownloadedSubscription> {
    match download_subscription_inner(
        app,
        profile_id,
        url,
        headers,
        download_proxy,
        mihomo_proxy_port,
    )
    .await
    {
        Ok(res) => Ok(res),
        Err(err) => {
            emit_progress(app, profile_id, "error", 0, None, Some(err.to_string()));
            Err(err)
        }
    }
}

async fn download_subscription_inner(
    app: &AppHandle,
    profile_id: Option<&str>,
    url: &str,
    headers: &HashMap<String, String>,
    download_proxy: &DownloadProxyConfig,
    mihomo_proxy_port: u16,
) -> AppResult<DownloadedSubscription> {
    let trimmed_url = url.trim();
    if trimmed_url.is_empty() {
        return Err(AppError::InvalidInput(
            "Subscription URL cannot be empty".to_string(),
        ));
    }

    emit_progress(app, profile_id, "connecting", 0, None, None);

    let header_map = build_headers(headers)?;
    let mut builder = reqwest::Client::builder()
        .default_headers(header_map)
        .timeout(Duration::from_secs(60));

    match download_proxy.mode {
        DownloadProxyMode::Direct => {
            builder = builder.no_proxy();
        }
        DownloadProxyMode::Mihomo => {
            let proxy_url = format!("http://127.0.0.1:{}", mihomo_proxy_port);
            let proxy = reqwest::Proxy::all(&proxy_url)
                .map_err(|e| AppError::Profile(format!("Invalid Mihomo proxy URL: {}", e)))?;
            builder = builder.proxy(proxy);
        }
        DownloadProxyMode::Custom => {
            if let Some(raw) = download_proxy
                .custom_url
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
            {
                let normalized = normalize_proxy_url(raw);
                let proxy = reqwest::Proxy::all(&normalized)
                    .map_err(|e| AppError::InvalidInput(format!("Invalid custom proxy URL: {}", e)))?;
                builder = builder.proxy(proxy);
            }
        }
    }

    let client = builder.build()?;
    let mut resp = client.get(trimmed_url).send().await?;

    if !resp.status().is_success() {
        let status = resp.status();
        return Err(AppError::Profile(format!(
            "Subscription download failed with HTTP {}",
            status
        )));
    }

    let total_bytes = resp.content_length();
    if let Some(len) = total_bytes {
        if len > MAX_SUBSCRIPTION_BYTES {
            return Err(AppError::Profile(format!(
                "Subscription exceeds maximum size of {} bytes",
                MAX_SUBSCRIPTION_BYTES
            )));
        }
    }

    let subscription_info = resp
        .headers()
        .get("subscription-userinfo")
        .and_then(|v| v.to_str().ok())
        .and_then(parse_subscription_userinfo);
    let update_interval_hours = resp
        .headers()
        .get("profile-update-interval")
        .and_then(|v| v.to_str().ok())
        .and_then(parse_update_interval);
    let filename = resp
        .headers()
        .get("content-disposition")
        .and_then(|v| v.to_str().ok())
        .and_then(parse_content_disposition_filename);

    let mut downloaded: u64 = 0;
    let mut buf = Vec::new();
    let mut last_emit: Option<Instant> = None;

    while let Some(chunk) = resp.chunk().await? {
        downloaded += chunk.len() as u64;
        if downloaded > MAX_SUBSCRIPTION_BYTES {
            return Err(AppError::Profile(format!(
                "Subscription exceeds maximum size of {} bytes",
                MAX_SUBSCRIPTION_BYTES
            )));
        }
        buf.extend_from_slice(&chunk);
        let now = Instant::now();
        if last_emit.is_none_or(|t| now.duration_since(t) >= DOWNLOAD_PROGRESS_THROTTLE) {
            emit_progress(app, profile_id, "downloading", downloaded, total_bytes, None);
            last_emit = Some(now);
        }
    }

    let yaml = String::from_utf8(buf)
        .map_err(|_| AppError::Profile("Downloaded subscription is not valid UTF-8".to_string()))?;

    Ok(DownloadedSubscription {
        yaml,
        subscription_info,
        update_interval_hours,
        filename,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_subscription_userinfo_header() {
        let parsed = parse_subscription_userinfo(
            "upload=1024; download=2048; total=10737418240; expire=1735689600",
        )
        .expect("should parse");
        assert_eq!(parsed.upload, Some(1024));
        assert_eq!(parsed.download, Some(2048));
        assert_eq!(parsed.total, Some(10737418240));
        assert_eq!(parsed.expire, Some(1735689600));

        let partial = parse_subscription_userinfo("UPLOAD=500; extra=ignored").expect("partial");
        assert_eq!(partial.upload, Some(500));
        assert_eq!(partial.download, None);
        assert_eq!(partial.total, None);
        assert_eq!(partial.expire, None);

        assert_eq!(parse_subscription_userinfo("invalid"), None);
        assert_eq!(parse_subscription_userinfo(""), None);
    }

    #[test]
    fn parses_update_interval_header() {
        assert_eq!(parse_update_interval("24"), Some(24));
        assert_eq!(parse_update_interval("  12  "), Some(12));
        assert_eq!(parse_update_interval("0"), None);
        assert_eq!(parse_update_interval("-5"), None);
        assert_eq!(parse_update_interval("abc"), None);
        assert_eq!(parse_update_interval(""), None);
    }

    #[test]
    fn parses_content_disposition_filename_header() {
        assert_eq!(
            parse_content_disposition_filename("attachment; filename=\"my-sub.yaml\""),
            Some("my-sub.yaml".to_string())
        );
        assert_eq!(
            parse_content_disposition_filename("attachment; filename=plain.yaml"),
            Some("plain.yaml".to_string())
        );
        assert_eq!(
            parse_content_disposition_filename(
                "attachment; filename=\"fallback.yaml\"; filename*=UTF-8''%E4%B8%AD%E6%96%87%20sub.yaml"
            ),
            Some("中文 sub.yaml".to_string())
        );
        assert_eq!(parse_content_disposition_filename("inline"), None);
    }
}
