use std::io::{Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{OnceLock, RwLock};
use std::time::Duration;

pub const DEFAULT_PAC_SCRIPT: &str = r#"function FindProxyForURL(url, host) {
  if (
    isPlainHostName(host) ||
    shExpMatch(host, "*.local") ||
    host === "localhost" ||
    host === "::1" ||
    isInNet(host, "127.0.0.0", "255.0.0.0") ||
    isInNet(host, "10.0.0.0", "255.0.0.0") ||
    isInNet(host, "172.16.0.0", "255.240.0.0") ||
    isInNet(host, "192.168.0.0", "255.255.0.0") ||
    isInNet(host, "169.254.0.0", "255.255.0.0")
  ) {
    return "DIRECT";
  }
  return "PROXY 127.0.0.1:%mixed-port%; SOCKS5 127.0.0.1:%mixed-port%; DIRECT;";
}
"#;

static PAC_ADDR: OnceLock<Option<SocketAddr>> = OnceLock::new();
static PAC_BODY: OnceLock<RwLock<String>> = OnceLock::new();
static PAC_REV: AtomicU64 = AtomicU64::new(0);

fn pac_body_lock() -> &'static RwLock<String> {
    PAC_BODY.get_or_init(|| RwLock::new(DEFAULT_PAC_SCRIPT.to_string()))
}

fn handle_client(mut stream: TcpStream) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));

    let mut buf = [0u8; 4096];
    let n = match stream.read(&mut buf) {
        Ok(n) if n > 0 => n,
        _ => return,
    };

    let req = String::from_utf8_lossy(&buf[..n]);
    let first_line = req.lines().next().unwrap_or("");
    let mut parts = first_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let raw_target = parts.next().unwrap_or("");
    let path = raw_target.split('?').next().unwrap_or("");

    if path == "/calibox.pac" {
        if method == "GET" || method == "HEAD" {
            let body = pac_body_lock()
                .read()
                .map(|g| g.clone())
                .unwrap_or_else(|_| DEFAULT_PAC_SCRIPT.to_string());
            let headers = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/x-ns-proxy-autoconfig; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            let _ = stream.write_all(headers.as_bytes());
            if method == "GET" {
                let _ = stream.write_all(body.as_bytes());
            }
        } else {
            let resp = "HTTP/1.1 405 Method Not Allowed\r\nAllow: GET, HEAD\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            let _ = stream.write_all(resp.as_bytes());
        }
    } else {
        let resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        let _ = stream.write_all(resp.as_bytes());
    }
    let _ = stream.flush();
}

fn ensure_server_started() -> Option<SocketAddr> {
    *PAC_ADDR.get_or_init(|| {
        let listener = match TcpListener::bind((Ipv4Addr::LOCALHOST, 0)) {
            Ok(l) => l,
            Err(e) => {
                tracing::error!("Failed to bind PAC server: {}", e);
                return None;
            }
        };
        let addr = match listener.local_addr() {
            Ok(a) => a,
            Err(e) => {
                tracing::error!("Failed to get PAC server addr: {}", e);
                return None;
            }
        };

        if let Err(e) = std::thread::Builder::new()
            .name("calibox-pac".to_string())
            .spawn(move || {
                for conn in listener.incoming() {
                    if let Ok(stream) = conn {
                        handle_client(stream);
                    }
                }
            })
        {
            tracing::error!("Failed to spawn PAC server thread: {}", e);
            return None;
        }

        Some(addr)
    })
}

pub(crate) fn serve_script(script: String) -> Option<String> {
    if let Ok(mut guard) = pac_body_lock().write() {
        *guard = script;
    }
    let addr = ensure_server_started()?;
    let rev = PAC_REV.fetch_add(1, Ordering::SeqCst) + 1;
    Some(format!("http://127.0.0.1:{}/calibox.pac?v={}", addr.port(), rev))
}

pub fn serve(script: Option<&str>, port: u16) -> Option<String> {
    let template = script
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(DEFAULT_PAC_SCRIPT);
    let rendered = template.replace("%mixed-port%", &port.to_string());
    serve_script(rendered)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    static PAC_TEST_LOCK: Mutex<()> = Mutex::new(());

    fn send_http_request(addr: &str, req: &str) -> String {
        let mut stream = TcpStream::connect(addr).expect("should connect to PAC server");
        stream.write_all(req.as_bytes()).unwrap();
        let mut resp = String::new();
        stream.read_to_string(&mut resp).unwrap();
        resp
    }

    fn extract_addr(url: &str) -> &str {
        url.strip_prefix("http://")
            .unwrap()
            .split('/')
            .next()
            .unwrap()
    }

    #[test]
    fn pac_server_serves_rendered_script_and_bumps_revision() {
        let _guard = PAC_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());

        let url1 = serve(None, 7895).expect("PAC server should start");
        assert!(url1.starts_with("http://127.0.0.1:"));
        assert!(url1.contains("/calibox.pac?v="));

        let addr_part = extract_addr(&url1);
        let resp = send_http_request(
            addr_part,
            "GET /calibox.pac?v=1 HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        );

        assert!(resp.starts_with("HTTP/1.1 200 OK"));
        assert!(resp.contains("Content-Type: application/x-ns-proxy-autoconfig"));
        assert!(resp.contains("Cache-Control: no-store"));
        assert!(resp.contains("PROXY 127.0.0.1:7895; SOCKS5 127.0.0.1:7895; DIRECT;"));

        let url2 = serve_script("function FindProxyForURL(u,h){return \"DIRECT\";}".to_string())
            .expect("second serve should succeed");
        assert_ne!(url1, url2);
    }

    #[test]
    fn pac_server_replaces_mixed_port_7899_with_headers() {
        let _guard = PAC_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());

        let url = serve(None, 7899).expect("PAC server should bind and serve");
        let resp = send_http_request(
            extract_addr(&url),
            "GET /calibox.pac HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        );

        assert!(resp.starts_with("HTTP/1.1 200 OK"));
        assert!(resp.contains("Content-Type: application/x-ns-proxy-autoconfig"));
        assert!(resp.contains("Cache-Control: no-store"));
        assert!(resp.contains("PROXY 127.0.0.1:7899; SOCKS5 127.0.0.1:7899; DIRECT;"));
        assert!(!resp.contains("%mixed-port%"));
    }

    #[test]
    fn pac_server_head_returns_headers_without_body() {
        let _guard = PAC_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());

        let url = serve(None, 7899).expect("PAC server should start");
        let resp = send_http_request(
            extract_addr(&url),
            "HEAD /calibox.pac HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        );

        let (headers, body) = resp.split_once("\r\n\r\n").expect("HTTP response should have headers");
        assert!(headers.starts_with("HTTP/1.1 200 OK"));
        assert!(headers.contains("Content-Type: application/x-ns-proxy-autoconfig"));
        assert!(headers.contains("Cache-Control: no-store"));
        assert!(headers.contains("Content-Length:"));
        assert!(body.is_empty());
    }

    #[test]
    fn pac_server_unknown_path_returns_404() {
        let _guard = PAC_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());

        let url = serve(None, 7899).expect("PAC server should start");
        let resp = send_http_request(
            extract_addr(&url),
            "GET /unknown HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        );

        assert!(resp.starts_with("HTTP/1.1 404 Not Found"));
    }

    #[test]
    fn pac_server_post_returns_405_method_not_allowed() {
        let _guard = PAC_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());

        let url = serve(None, 7899).expect("PAC server should start");
        let resp = send_http_request(
            extract_addr(&url),
            "POST /calibox.pac HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
        );

        assert!(resp.starts_with("HTTP/1.1 405 Method Not Allowed"));
        assert!(resp.contains("Allow: GET, HEAD"));
    }
}
