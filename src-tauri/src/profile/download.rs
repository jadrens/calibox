use std::collections::HashMap;
use std::time::Duration;
use tauri::{AppHandle, Emitter};

use crate::error::{AppError, AppResult};
use crate::state::{DownloadProxyConfig, DownloadProxyMode, ProfileProgressEvent, SubscriptionInfo};

pub struct DownloadedSubscription {
    pub yaml: String,
    pub filename: Option<String>,
    pub subscription_info: Option<SubscriptionInfo>,
    pub update_interval_hours: Option<u64>,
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
            profile_id: profile_id.map(str::to_string),
            stage: stage.to_string(),
            downloaded_bytes,
            total_bytes,
            message,
        },
    );
}

fn parse_subscription_userinfo(header: &str) -> Option<SubscriptionInfo> {
    let mut upload = 0u64;
    let mut download = 0u64;
    let mut total = 0u64;
    let mut expire = None;
    let mut found = false;

    for part in header.split(';') {
        if let Some((k, v)) = part.trim().split_once('=') {
            let val = v.trim();
            match k.trim().to_ascii_lowercase().as_str() {
                "upload" => {
                    if let Ok(n) = val.parse::<u64>() {
                        upload = n;
                        found = true;
                    }
                }
                "download" => {
                    if let Ok(n) = val.parse::<u64>() {
                        download = n;
                        found = true;
                    }
                }
                "total" => {
                    if let Ok(n) = val.parse::<u64>() {
                        total = n;
                        found = true;
                    }
                }
                "expire" => {
                    if let Ok(n) = val.parse::<i64>() {
                        expire = Some(n);
                    }
                }
                _ => {}
            }
        }
    }

    if found {
        Some(SubscriptionInfo {
            upload,
            download,
            total,
            expire,
        })
    } else {
        None
    }
}

fn parse_content_disposition_filename(header: &str) -> Option<String> {
    for part in header.split(';') {
        let trimmed = part.trim();
        if let Some(rest) = trimmed.strip_prefix("filename*=") {
            let val = rest
                .split_once("''")
                .map(|(_, enc)| enc)
                .unwrap_or(rest)
                .trim_matches('"');
            if let Ok(decoded) = url::form_urlencoded::parse(format!("v={val}").as_bytes())
                .find_map(|(_, v)| Some(v.into_owned()))
                .ok_or(())
            {
                if !decoded.is_empty() {
                    return Some(decoded);
                }
            }
        } else if let Some(rest) = trimmed.strip_prefix("filename=") {
            let val = rest.trim().trim_matches('"').to_string();
            if !val.is_empty() {
                return Some(val);
            }
        }
    }
    None
}

pub async fn download_subscription(
    app: &AppHandle,
    profile_id: Option<&str>,
    url: &str,
    headers: &HashMap<String, String>,
    download_proxy: &DownloadProxyConfig,
    active_proxy_port: u16,
) -> AppResult<DownloadedSubscription> {
    let trimmed = url.trim();
    if !(trimmed.starts_with("http://") || trimmed.starts_with("https://")) {
        return Err(AppError::InvalidInput(
            "Subscription URL must start with http:// or https://".to_string(),
        ));
    }

    emit_progress(app, profile_id, "downloading", 0, None, None);

    let mut builder = reqwest::Client::builder()
        .timeout(Duration::from_secs(30))
        .user_agent(concat!(
            "calibox-desktop/",
            env!("CALIBOX_DESKTOP_VERSION")
        ));

    match download_proxy.mode {
        DownloadProxyMode::Direct => {
            builder = builder.no_proxy();
        }
        DownloadProxyMode::Core => {
            let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{active_proxy_port}"))
                .map_err(|e| AppError::Profile(format!("Invalid core proxy URL: {e}")))?;
            builder = builder.proxy(proxy);
        }
        DownloadProxyMode::Custom => {
            if let Some(ref custom) = download_proxy.custom_url {
                let c = custom.trim();
                if !c.is_empty() {
                    let proxy = reqwest::Proxy::all(c)
                        .map_err(|e| AppError::Profile(format!("Invalid custom proxy URL: {e}")))?;
                    builder = builder.proxy(proxy);
                }
            }
        }
    }

    let client = builder.build()?;
    let mut req = client.get(trimmed);
    for (k, v) in headers {
        let hk = k.trim();
        if !hk.is_empty() {
            req = req.header(hk, v.trim());
        }
    }

    let resp = req.send().await.map_err(|e| {
        let safe = e.without_url();
        emit_progress(app, profile_id, "error", 0, None, Some(safe.to_string()));
        AppError::Http(safe)
    })?;

    if !resp.status().is_success() {
        let msg = format!("Subscription download failed with HTTP {}", resp.status());
        emit_progress(app, profile_id, "error", 0, None, Some(msg.clone()));
        return Err(AppError::Profile(msg));
    }

    let total_bytes = resp.content_length();
    let subscription_info = resp
        .headers()
        .get("subscription-userinfo")
        .and_then(|v| v.to_str().ok())
        .and_then(parse_subscription_userinfo);
    let filename = resp
        .headers()
        .get("content-disposition")
        .and_then(|v| v.to_str().ok())
        .and_then(parse_content_disposition_filename);
    let update_interval_hours = resp
        .headers()
        .get("profile-update-interval")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<u64>().ok())
        .filter(|&n| n > 0);

    let bytes = resp.bytes().await?;
    let yaml = String::from_utf8(bytes.to_vec())
        .map_err(|_| AppError::Profile("Subscription response is not valid UTF-8".to_string()))?;

    emit_progress(
        app,
        profile_id,
        "downloaded",
        yaml.len() as u64,
        total_bytes,
        None,
    );

    Ok(DownloadedSubscription {
        yaml,
        filename,
        subscription_info,
        update_interval_hours,
    })
}
