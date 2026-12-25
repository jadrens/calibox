use serde::Serialize;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum AppError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),

    #[error("YAML error: {0}")]
    Yaml(#[from] serde_yaml_ng::Error),

    #[error("JSON error: {0}")]
    Json(#[from] serde_json::Error),

    #[error("HTTP error: {0}")]
    Http(reqwest::Error),

    #[error("Core error: {0}")]
    Core(String),

    #[error("Profile error: {0}")]
    Profile(String),

    #[error("Platform error: {0}")]
    Platform(String),

    #[error("Invalid input: {0}")]
    InvalidInput(String),

    #[error("System proxy error: {0}")]
    SysProxy(String),
}

impl From<reqwest::Error> for AppError {
    fn from(err: reqwest::Error) -> Self {
        Self::Http(err.without_url())
    }
}

impl Serialize for AppError {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        serializer.serialize_str(&self.to_string())
    }
}

pub type AppResult<T> = Result<T, AppError>;

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn strips_sensitive_urls_from_http_errors() {
        let client = reqwest::Client::builder()
            .timeout(std::time::Duration::from_millis(50))
            .no_proxy()
            .build()
            .unwrap();
        let err = client
            .get("http://127.0.0.1:1/subscribe?token=super-secret-sub-token")
            .send()
            .await
            .expect_err("port 1 should refuse connection");
        let app_err = AppError::from(err);
        let msg = app_err.to_string();
        assert!(
            !msg.contains("super-secret-sub-token"),
            "leaked token in error: {msg}"
        );
        assert!(!msg.contains("/subscribe"), "leaked path in error: {msg}");
    }
}
