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
