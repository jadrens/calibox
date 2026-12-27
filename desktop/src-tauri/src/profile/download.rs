use std::collections::HashMap;
use std::time::Duration;
use tauri::{AppHandle, Emitter};

use crate::error::{AppError, AppResult};
use crate::state::{
    DownloadProxyConfig, DownloadProxyMode, ProfileProgressEvent, SubscriptionInfo,
};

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
                        found = true;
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

fn percent_decode_utf8(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16)?;
            let lo = (bytes[i + 2] as char).to_digit(16)?;
            out.push(((hi << 4) | lo) as u8);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

fn parse_content_disposition_filename(header: &str) -> Option<String> {
    let mut ext_name: Option<String> = None;
    let mut plain_name: Option<String> = None;

    for part in header.split(';') {
        let trimmed = part.trim();
        let Some((raw_key, raw_val)) = trimmed.split_once('=') else {
            continue;
        };
        let key = raw_key.trim().to_ascii_lowercase();
        let rest = raw_val.trim();
        if key == "filename*" {
            let val = rest
                .trim_matches('"')
                .split_once("''")
                .map(|(_, enc)| enc)
                .unwrap_or(rest.trim_matches('"'));
            if let Some(decoded) = percent_decode_utf8(val) {
                let clean = decoded.trim();
                if !clean.is_empty() {
                    ext_name = Some(clean.to_string());
                }
            }
        } else if key == "filename" && plain_name.is_none() {
            let val = rest.trim_matches('"').trim().to_string();
            if !val.is_empty() {
                plain_name = Some(val);
            }
        }
    }
    ext_name.or(plain_name)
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
        .user_agent(concat!("calibox-desktop/", env!("CALIBOX_DESKTOP_VERSION")));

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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_subscription_userinfo_variants_and_expire_only() {
        let full = parse_subscription_userinfo(
            "upload=1024; download=2048; total=10737418240; expire=1798761600",
        )
        .expect("full userinfo");
        assert_eq!(full.upload, 1024);
        assert_eq!(full.download, 2048);
        assert_eq!(full.total, 10_737_418_240);
        assert_eq!(full.expire, Some(1_798_761_600));

        let case_mixed =
            parse_subscription_userinfo("  UPLOAD = 10 ; Download=20 ; TOTAL=100 ; extra=ignored ")
                .expect("case-insensitive userinfo");
        assert_eq!(case_mixed.upload, 10);
        assert_eq!(case_mixed.download, 20);
        assert_eq!(case_mixed.total, 100);
        assert_eq!(case_mixed.expire, None);

        let expire_only =
            parse_subscription_userinfo("expire=1893456000").expect("expire-only userinfo");
        assert_eq!(expire_only.upload, 0);
        assert_eq!(expire_only.expire, Some(1_893_456_000));

        assert!(parse_subscription_userinfo("").is_none());
        assert!(parse_subscription_userinfo("upload=notanumber; foo=bar").is_none());
    }

    #[test]
    fn parses_rfc5987_and_fallback_content_disposition_filenames() {
        // RFC 6266: filename*= takes precedence even when filename= comes first,
        // and literal '+' / '&' in RFC 5987 values must not be mangled or truncated.
        let rfc6266 = r#"attachment; filename="fallback.yaml"; filename*=UTF-8''%E8%AE%A2%E9%98%85+A%26B%201.yaml"#;
        assert_eq!(
            parse_content_disposition_filename(rfc6266).as_deref(),
            Some("订阅+A&B 1.yaml")
        );

        let upper_param = "attachment; FILENAME*=utf-8''My%2BNode.yaml";
        assert_eq!(
            parse_content_disposition_filename(upper_param).as_deref(),
            Some("My+Node.yaml")
        );

        let plain_quoted = r#"attachment; filename="calibox-sub.yaml""#;
        assert_eq!(
            parse_content_disposition_filename(plain_quoted).as_deref(),
            Some("calibox-sub.yaml")
        );

        assert!(parse_content_disposition_filename("inline").is_none());
        assert!(parse_content_disposition_filename(r#"attachment; filename="""#).is_none());
    }
}
