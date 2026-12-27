use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::oneshot;

use crate::error::{AppError, AppResult};

pub fn default_pac_script(port: u16) -> String {
    format!(
        r#"function FindProxyForURL(url, host) {{
  if (isPlainHostName(host) ||
      shExpMatch(host, "*.local") ||
      isInNet(dnsResolve(host), "10.0.0.0", "255.0.0.0") ||
      isInNet(dnsResolve(host), "172.16.0.0", "255.240.0.0") ||
      isInNet(dnsResolve(host), "192.168.0.0", "255.255.0.0") ||
      isInNet(dnsResolve(host), "127.0.0.0", "255.0.0.0")) {{
    return "DIRECT";
  }}
  return "PROXY 127.0.0.1:{port}; SOCKS5 127.0.0.1:{port}; DIRECT";
}}"#
    )
}

pub async fn start_pac_server(script: String) -> AppResult<(String, oneshot::Sender<()>)> {
    let listener = TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| AppError::SysProxy(format!("Failed to bind PAC server: {e}")))?;
    let port = listener
        .local_addr()
        .map_err(|e| AppError::SysProxy(format!("Failed to get PAC server addr: {e}")))?
        .port();
    let pac_url = format!("http://127.0.0.1:{port}/proxy.pac");
    let (tx, mut rx) = oneshot::channel::<()>();
    let body = Arc::new(script);

    tokio::spawn(async move {
        loop {
            tokio::select! {
                _ = &mut rx => break,
                accepted = listener.accept() => {
                    if let Ok((mut socket, _)) = accepted {
                        let content = body.clone();
                        tokio::spawn(async move {
                            let mut buf = [0u8; 1024];
                            let _ = socket.read(&mut buf).await;
                            let resp = format!(
                                "HTTP/1.1 200 OK\r\nContent-Type: application/x-ns-proxy-autoconfig; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{}",
                                content.len(),
                                content
                            );
                            let _ = socket.write_all(resp.as_bytes()).await;
                            let _ = socket.shutdown().await;
                        });
                    }
                }
            }
        }
    });

    Ok((pac_url, tx))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_pac_script_embeds_proxy_port_and_private_lan_bypasses() {
        let script = default_pac_script(17890);
        assert!(script.contains("FindProxyForURL(url, host)"));
        assert!(script.contains("PROXY 127.0.0.1:17890; SOCKS5 127.0.0.1:17890; DIRECT"));
        for net in [
            "10.0.0.0",
            "172.16.0.0",
            "192.168.0.0",
            "127.0.0.0",
            "*.local",
        ] {
            assert!(script.contains(net), "missing bypass rule {net}");
        }
    }

    #[tokio::test]
    async fn pac_server_serves_autoconfig_mime_and_stops_on_shutdown_signal() {
        let custom = default_pac_script(7899);
        let (pac_url, shutdown_tx) = start_pac_server(custom.clone()).await.expect("bind pac");
        assert!(pac_url.starts_with("http://127.0.0.1:") && pac_url.ends_with("/proxy.pac"));

        let client = reqwest::Client::builder().no_proxy().build().unwrap();
        let resp = client.get(&pac_url).send().await.expect("fetch pac");
        assert_eq!(resp.status().as_u16(), 200);
        assert_eq!(
            resp.headers()
                .get("content-type")
                .and_then(|v| v.to_str().ok()),
            Some("application/x-ns-proxy-autoconfig; charset=utf-8")
        );
        assert_eq!(
            resp.headers()
                .get("cache-control")
                .and_then(|v| v.to_str().ok()),
            Some("no-store")
        );
        assert_eq!(resp.text().await.unwrap(), custom);

        let _ = shutdown_tx.send(());
        tokio::time::sleep(std::time::Duration::from_millis(30)).await;
        assert!(client.get(&pac_url).send().await.is_err());
    }
}
