use serde_yaml_ng::{Mapping, Value};
use std::path::Path;

use crate::error::{AppError, AppResult};
use crate::state::{AppSettings, ControllerConfig, ControllerSource};

#[derive(Debug, Clone)]
pub struct CompiledProfile {
    pub yaml: String,
    pub controller: ControllerConfig,
    pub proxy_port: u16,
    pub tun_enabled: bool,
    #[allow(dead_code)]
    pub tun_stack: String,
    #[allow(dead_code)]
    pub tun_device: String,
    pub rules_count: usize,
    pub outbounds_count: usize,
    pub groups_count: usize,
}

pub fn controller_http_client() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .no_proxy()
            .pool_idle_timeout(std::time::Duration::from_secs(30))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn key(s: &str) -> Value {
    Value::String(s.to_string())
}

fn ensure_mapping<'a>(root: &'a mut Mapping, field: &str) -> &'a mut Mapping {
    let k = key(field);
    if !root.get(&k).is_some_and(Value::is_mapping) {
        root.insert(k.clone(), Value::Mapping(Mapping::new()));
    }
    root.get_mut(&k).and_then(Value::as_mapping_mut).unwrap()
}

/// A source that only the app sets is not updated by itself.
fn set_update_url(source: &mut Mapping, url: &str) {
    if source
        .insert(key("url"), Value::String(url.to_string()))
        .is_none()
        && !source.contains_key(&key("interval"))
    {
        source.insert(key("interval"), Value::from(0));
    }
}

pub fn default_tun_stack_for_os(is_windows: bool) -> &'static str {
    if is_windows {
        "smoltcp"
    } else {
        "mixed"
    }
}

/// Whether the first line is a share link such as `vless://`.
fn holds_share_links(raw_content: &str) -> bool {
    raw_content
        .trim_start_matches('\u{feff}')
        .lines()
        .map(str::trim)
        .find(|line| !line.is_empty() && !line.starts_with('#'))
        .and_then(|line| line.split_once("://"))
        .is_some_and(|(scheme, _)| {
            !scheme.is_empty()
                && scheme
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'+')
        })
}

pub fn needs_profile_conversion(raw_content: &str) -> bool {
    if holds_share_links(raw_content) {
        return true;
    }
    let Ok(Value::Mapping(map)) = serde_yaml_ng::from_str::<Value>(raw_content) else {
        return false;
    };
    // Clash / Mihomo schema
    if !map.contains_key(&key("outbounds"))
        && (map.contains_key(&key("proxies"))
            || map.contains_key(&key("proxy-groups"))
            || map.contains_key(&key("rules")))
    {
        return true;
    }
    // Xray schema (`routing` top-level block or `protocol` inside `outbounds`)
    if map.contains_key(&key("routing")) {
        return true;
    }
    // sing-box schema (`route` is a mapping `{ rules: [...] }` instead of calibox's sequence)
    if map.get(&key("route")).is_some_and(Value::is_mapping) {
        return true;
    }
    if let Some(outbounds) = map.get(&key("outbounds")).and_then(Value::as_sequence) {
        for item in outbounds {
            if let Some(ob) = item.as_mapping() {
                if ob.contains_key(&key("protocol")) {
                    return true;
                }
                if ob.contains_key(&key("tag")) && !ob.contains_key(&key("name")) {
                    return true;
                }
            }
        }
    }
    false
}

pub fn redact_compiled_yaml_secret(yaml: &str, secret: &str) -> String {
    let trimmed = secret.trim();
    if trimmed.is_empty() {
        return yaml.to_string();
    }
    yaml.replace(trimmed, "<redacted>")
}

pub fn normalize_connect_host(raw: &str) -> String {
    let trimmed = raw.trim().trim_matches(|c| c == '[' || c == ']');
    match trimmed {
        "" | "0.0.0.0" | "::" | "*" => "127.0.0.1".to_string(),
        other => other.to_string(),
    }
}

pub fn normalize_loopback_host(raw: &str) -> String {
    let trimmed = raw.trim().trim_matches(|c| c == '[' || c == ']');
    if let Ok(ip) = trimmed.parse::<std::net::IpAddr>() {
        if ip.is_loopback() {
            return ip.to_string();
        }
    }
    "127.0.0.1".to_string()
}

fn format_host_port(host: &str, port: u16) -> String {
    if host.contains(':') && !host.starts_with('[') {
        format!("[{host}]:{port}")
    } else {
        format!("{host}:{port}")
    }
}

/// Moves an address such as `0.0.0.0:7890/8000-8010` to the loopback or any address.
fn rewrite_listen(listen: &str, allow_lan: bool) -> AppResult<String> {
    let invalid = || AppError::InvalidInput(format!("Invalid inbound listen address: {listen}"));
    let (host, ports) = listen.trim().rsplit_once(':').ok_or_else(invalid)?;
    let host = host
        .trim()
        .trim_matches(|c| c == '[' || c == ']')
        .parse::<std::net::IpAddr>()
        .map_err(|_| invalid())?;
    let target = match (allow_lan, host) {
        (true, std::net::IpAddr::V4(_)) => "0.0.0.0".to_string(),
        (true, std::net::IpAddr::V6(_)) => "[::]".to_string(),
        (false, std::net::IpAddr::V4(ip)) if ip.is_loopback() => ip.to_string(),
        (false, std::net::IpAddr::V4(_)) => "127.0.0.1".to_string(),
        (false, std::net::IpAddr::V6(_)) => "[::1]".to_string(),
    };
    Ok(format!("{target}:{}", ports.trim()))
}

fn apply_inbound_listen_policy(root: &mut Mapping, allow_lan: bool) -> AppResult<()> {
    root.remove(&key("allow-lan"));
    root.remove(&key("bind-address"));
    let Some(inbounds) = root
        .get_mut(&key("inbounds"))
        .and_then(Value::as_sequence_mut)
    else {
        return Ok(());
    };
    for item in inbounds.iter_mut() {
        let Some(listen) = item
            .as_mapping_mut()
            .and_then(|map| map.get_mut(&key("listen")))
        else {
            continue;
        };
        *listen = match &*listen {
            Value::String(one) => Value::String(rewrite_listen(one, allow_lan)?),
            Value::Sequence(many) => {
                let mut out = Vec::new();
                for one in many {
                    let one = one.as_str().ok_or_else(|| {
                        AppError::InvalidInput("Invalid inbound listen address".to_string())
                    })?;
                    let one = Value::String(rewrite_listen(one, allow_lan)?);
                    if !out.contains(&one) {
                        out.push(one);
                    }
                }
                Value::Sequence(out)
            }
            _ => {
                return Err(AppError::InvalidInput(
                    "Invalid inbound listen address".to_string(),
                ))
            }
        };
    }
    Ok(())
}

pub fn parse_host_port(addr: &str) -> Option<(String, u16)> {
    let trimmed = addr.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Some(rest) = trimmed.strip_prefix('[') {
        let (host, port_part) = rest.split_once("]:")?;
        let port = port_part.parse::<u16>().ok()?;
        return Some((host.to_string(), port));
    }
    let (host, port_part) = trimmed.rsplit_once(':')?;
    let port = port_part.parse::<u16>().ok()?;
    Some((host.to_string(), port))
}

pub fn controller_base_url(controller: &ControllerConfig) -> String {
    let scheme = if controller.use_tls { "https" } else { "http" };
    let host = if controller.host.contains(':') && !controller.host.starts_with('[') {
        format!("[{}]", controller.host)
    } else {
        controller.host.clone()
    };
    format!("{scheme}://{host}:{}", controller.port)
}

fn find_local_inbound(root: &Mapping) -> Option<(String, u16)> {
    let inbounds = root.get(&key("inbounds"))?.as_sequence()?;
    let mut best: Option<(u8, String, u16)> = None;
    for item in inbounds {
        let Some(map) = item.as_mapping() else {
            continue;
        };
        let Some(name) = map.get(&key("name")).and_then(Value::as_str) else {
            continue;
        };
        let inbound_type = map
            .get(&key("type"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_ascii_lowercase();
        let rank = match inbound_type.as_str() {
            "mixed" => 0,
            "http" => 1,
            "socks5" | "socks" => 2,
            _ => continue,
        };
        let Some(listen) = map.get(&key("listen")).and_then(Value::as_str) else {
            continue;
        };
        let Some((_host, port)) = parse_host_port(listen) else {
            continue;
        };
        if best.as_ref().map(|b| rank < b.0).unwrap_or(true) {
            best = Some((rank, name.to_string(), port));
        }
    }
    best.map(|(_, name, port)| (name, port))
}

fn deep_merge(dst: &mut Value, src: Value) {
    match (dst, src) {
        (Value::Mapping(dst_map), Value::Mapping(src_map)) => {
            for (k, v) in src_map {
                if let Some(existing) = dst_map.get_mut(&k) {
                    deep_merge(existing, v);
                } else {
                    dst_map.insert(k, v);
                }
            }
        }
        (dst_slot, src_val) => {
            *dst_slot = src_val;
        }
    }
}

fn count_mapping_entities(map: &Mapping) -> (usize, usize, usize) {
    let rules = map
        .get(&key("route"))
        .and_then(Value::as_sequence)
        .map(|s| s.len())
        .unwrap_or(0);
    let outbounds = map
        .get(&key("outbounds"))
        .and_then(Value::as_sequence)
        .map(|s| s.len())
        .unwrap_or(0);
    let groups = map
        .get(&key("groups"))
        .and_then(Value::as_sequence)
        .map(|s| s.len())
        .unwrap_or(0);
    (rules, outbounds, groups)
}

#[cfg(test)]
pub fn count_compiled_entities(yaml: &str) -> (usize, usize, usize) {
    let Ok(Value::Mapping(map)) = serde_yaml_ng::from_str::<Value>(yaml) else {
        return (0, 0, 0);
    };
    count_mapping_entities(&map)
}

/// The configuration format of the core that comes with the app.
const FORMAT: u64 = 2;

/// Options that version 2 moved from `proxy.tun` to `proxy.tun.linux`.
const LINUX_TUN_OPTIONS: &[&str] = &[
    "route-mode",
    "auto-redirect",
    "include-interface",
    "exclude-interface",
    "exclude-uid",
    "exclude-uid-range",
    "routing-mark",
    "auto-redirect-input-mark",
];

/// Turns a version 1 profile, or one without a version, into version 2. The core does the same when
/// it reads a file, but the settings of the app are added in the current format.
fn upgrade_format(root: &mut Mapping) {
    let version = root.get(key("version")).map_or(Some(1), Value::as_u64);
    if version.is_none_or(|version| version >= FORMAT) {
        return;
    }
    if let Some(tun) = root
        .get_mut(key("proxy"))
        .and_then(|proxy| proxy.get_mut("tun"))
        .and_then(Value::as_mapping_mut)
    {
        move_linux_options(tun);
    }
    root.shift_remove(key("version"));
    // The core accepts the version only in the first line.
    let rest = std::mem::take(root);
    root.insert(key("version"), FORMAT.into());
    root.extend(rest);
}

/// Options that are in both places stay, so that the core reports them.
fn move_linux_options(tun: &mut Mapping) {
    if !LINUX_TUN_OPTIONS
        .iter()
        .any(|name| tun.contains_key(key(name)))
        || tun
            .get(key("linux"))
            .is_some_and(|linux| !linux.is_mapping())
    {
        return;
    }
    for name in LINUX_TUN_OPTIONS {
        let taken = tun
            .get(key("linux"))
            .is_some_and(|linux| linux.get(name).is_some());
        if taken {
            continue;
        }
        if let Some(value) = tun.shift_remove(key(name)) {
            ensure_mapping(tun, "linux").insert(key(name), value);
        }
    }
}

pub fn profile_wants_tun(raw_yaml: &str, settings: &AppSettings) -> AppResult<bool> {
    if let Some(enabled) = settings.tun_enabled {
        return Ok(enabled);
    }
    let doc: Value = serde_yaml_ng::from_str(raw_yaml)?;
    let root = doc
        .as_mapping()
        .ok_or_else(|| AppError::InvalidInput("Profile YAML root must be a mapping".to_string()))?;
    Ok(root
        .get(key("proxy"))
        .and_then(Value::as_mapping)
        .and_then(|p| p.get(key("tun")))
        .is_some_and(Value::is_mapping))
}

pub fn compile_profile(
    raw_yaml: &str,
    settings: &AppSettings,
    work_dir: &Path,
) -> AppResult<CompiledProfile> {
    compile_profile_for_os(
        raw_yaml,
        settings,
        work_dir,
        cfg!(target_os = "windows"),
        false,
    )
}

pub fn compile_validation_yaml(
    raw_yaml: &str,
    settings: &AppSettings,
    work_dir: &Path,
) -> AppResult<String> {
    let (mut doc, _) = compile_profile_doc(
        raw_yaml,
        settings,
        work_dir,
        cfg!(target_os = "windows"),
        false,
    )?;
    doc["config"]["on-unprivileged"] = Value::from("degrade");
    Ok(serde_yaml_ng::to_string(&doc)?)
}

pub fn compile_profile_and_check_yaml_for_os(
    raw_yaml: &str,
    settings: &AppSettings,
    work_dir: &Path,
    is_windows: bool,
    for_service: bool,
    emit_check_yaml: bool,
) -> AppResult<(CompiledProfile, Option<String>)> {
    let (mut doc, mut compiled) =
        compile_profile_doc(raw_yaml, settings, work_dir, is_windows, for_service)?;
    compiled.yaml = serde_yaml_ng::to_string(&doc)?;
    let check_yaml = if emit_check_yaml {
        doc["config"]["on-unprivileged"] = Value::from("degrade");
        Some(serde_yaml_ng::to_string(&doc)?)
    } else {
        None
    };
    Ok((compiled, check_yaml))
}

pub fn compile_profile_for_os(
    raw_yaml: &str,
    settings: &AppSettings,
    work_dir: &Path,
    is_windows: bool,
    for_service: bool,
) -> AppResult<CompiledProfile> {
    let (doc, mut compiled) =
        compile_profile_doc(raw_yaml, settings, work_dir, is_windows, for_service)?;
    compiled.yaml = serde_yaml_ng::to_string(&doc)?;
    Ok(compiled)
}

fn compile_profile_doc(
    raw_yaml: &str,
    settings: &AppSettings,
    work_dir: &Path,
    is_windows: bool,
    for_service: bool,
) -> AppResult<(Value, CompiledProfile)> {
    let mut doc: Value = serde_yaml_ng::from_str(raw_yaml)?;
    let root = doc
        .as_mapping_mut()
        .ok_or_else(|| AppError::InvalidInput("Profile YAML root must be a mapping".to_string()))?;

    upgrade_format(root);

    let ov = &settings.config_overrides;
    let default_stack = default_tun_stack_for_os(is_windows);

    // 1. Ensure `config` mapping and native data-dir; drop profile `updates`
    root.remove(&key("updates"));
    {
        let cfg = ensure_mapping(root, "config");
        let updates = cfg.remove(&key("updates"));
        // The web panel belongs to the API of the profile.
        if let Some(ui) = updates
            .filter(|_| !settings.protect_api)
            .and_then(|updates| updates.get("ui").cloned())
        {
            ensure_mapping(cfg, "updates").insert(key("ui"), ui);
        }
        cfg.insert(
            key("data-dir"),
            Value::String(work_dir.to_string_lossy().to_string()),
        );
        if let Some(ud) = ov.unified_delay {
            cfg.insert(key("test-semirtt"), Value::Bool(ud));
        }
        if let Some(ref on_unpriv) = ov.on_unprivileged {
            let trimmed = on_unpriv.trim();
            if !trimmed.is_empty() {
                cfg.insert(key("on-unprivileged"), Value::String(trimmed.to_string()));
            }
        }
        if let Some(persist_rt) = ov.persist_runtime_config {
            let persist = ensure_mapping(cfg, "persist");
            persist.insert(key("runtime-config"), Value::Bool(persist_rt));
        }
        if let Some(ref geoip_url) = settings.geoip_url {
            let trimmed = geoip_url.trim();
            if !trimmed.is_empty() {
                let updates = ensure_mapping(cfg, "updates");
                let geoip = ensure_mapping(updates, "geoip");
                set_update_url(geoip, trimmed);
            }
        }
        if let Some(ref geosite_url) = settings.geosite_url {
            let trimmed = geosite_url.trim();
            if !trimmed.is_empty() {
                let updates = ensure_mapping(cfg, "updates");
                let geosite = ensure_mapping(updates, "geosite");
                set_update_url(geosite, trimmed);
            }
        }
    }

    // 2. Set `api.listen` (loopback) and `api.secret` from app settings. Without `protect_api`,
    // this only fills in what the profile does not have.
    for legacy in [
        "external-controller",
        "secret",
        "external-ui",
        "external-ui-url",
    ] {
        root.remove(&key(legacy));
    }
    let mut controller = {
        let api = ensure_mapping(root, "api");
        api.remove(&key("external-ui"));
        api.remove(&key("external-ui-url"));
        api.insert(key("enable"), Value::Bool(true));
        if !api.contains_key(&key("redact-logs")) {
            api.insert(key("redact-logs"), Value::Bool(true));
        }

        let theirs = |name: &str| {
            api.get(key(name))
                .and_then(Value::as_str)
                .filter(|value| !settings.protect_api && !value.trim().is_empty())
        };
        let own_listen = theirs("listen")
            .and_then(|listen| listen.trim().parse::<std::net::SocketAddr>().ok())
            .filter(|listen| listen.port() != 0);

        let secret = if let Some(secret) = theirs("secret") {
            secret.to_string()
        } else if !settings.controller_secret.trim().is_empty() {
            settings.controller_secret.trim().to_string()
        } else {
            crate::settings::generate_controller_secret()
        };

        let (host, port, addr) = match own_listen {
            Some(listen) => (
                normalize_connect_host(&listen.ip().to_string()),
                listen.port(),
                listen.to_string(),
            ),
            None => {
                let host = normalize_loopback_host(&settings.controller_host);
                let port = settings.controller_port;
                let addr = format_host_port(&host, port);
                (host, port, addr)
            }
        };
        api.insert(key("listen"), Value::String(addr));
        api.insert(key("secret"), Value::String(secret.clone()));

        ControllerConfig {
            host,
            port,
            secret,
            use_tls: false,
            source: ControllerSource::Profile,
        }
    };

    // 3. Apply inbound listen policy and ensure a local inbound exists
    apply_inbound_listen_policy(root, settings.allow_lan)?;
    let (inbound_name, mut proxy_port) = match find_local_inbound(root) {
        Some(found) => found,
        None => {
            let inbounds_key = key("inbounds");
            if !root.get(&inbounds_key).is_some_and(Value::is_sequence) {
                root.insert(inbounds_key.clone(), Value::Sequence(Vec::new()));
            }
            let seq = root
                .get_mut(&inbounds_key)
                .and_then(Value::as_sequence_mut)
                .unwrap();
            let mut inbound = Mapping::new();
            let default_host = if settings.allow_lan {
                "0.0.0.0"
            } else {
                "127.0.0.1"
            };
            inbound.insert(key("name"), Value::String("mixed-in".to_string()));
            inbound.insert(key("type"), Value::String("mixed".to_string()));
            inbound.insert(
                key("listen"),
                Value::String(format_host_port(default_host, 7890)),
            );
            seq.push(Value::Mapping(inbound));
            ("mixed-in".to_string(), 7890)
        }
    };

    // 4. Native `proxy.tun` handling (strictly NO `enable` field inside proxy.tun)
    let profile_has_tun = root
        .get(&key("proxy"))
        .and_then(Value::as_mapping)
        .and_then(|p| p.get(&key("tun")))
        .is_some_and(Value::is_mapping);
    let tun_enabled = settings.tun_enabled.unwrap_or(profile_has_tun);

    let (tun_stack, tun_device) = if tun_enabled {
        let proxy = ensure_mapping(root, "proxy");
        let tun = ensure_mapping(proxy, "tun");
        tun.remove(&key("enable"));

        if !tun.contains_key(&key("inbound")) {
            tun.insert(key("inbound"), Value::String(inbound_name));
        }

        if is_windows {
            // Windows Wintun supports only `smoltcp` and a subset of routing options
            tun.insert(key("stack"), Value::String("smoltcp".to_string()));
            tun.remove(&key("file-descriptor"));
        } else if let Some(ref stack) = ov.tun_stack {
            let trimmed = stack.trim();
            if !trimmed.is_empty() {
                tun.insert(key("stack"), Value::String(trimmed.to_string()));
            }
        } else if !tun.contains_key(&key("stack")) {
            tun.insert(key("stack"), Value::String(default_stack.to_string()));
        }

        if let Some(ref dev) = ov.tun_device {
            let trimmed = dev.trim();
            if !trimmed.is_empty() {
                tun.insert(key("device"), Value::String(trimmed.to_string()));
            }
        } else if !tun.contains_key(&key("device")) {
            tun.insert(key("device"), Value::String("calibox0".to_string()));
        }

        if let Some(mtu) = ov.tun_mtu {
            tun.insert(key("mtu"), Value::from(mtu));
        } else if !tun.contains_key(&key("mtu")) {
            tun.insert(key("mtu"), Value::from(1500u16));
        }

        if is_windows {
            // Windows Wintun accepts at most one IPv4 CIDR
            if let Some(seq) = tun
                .get_mut(&key("addresses"))
                .and_then(Value::as_sequence_mut)
            {
                let mut seen_v4 = false;
                seq.retain(|item| {
                    let Some(s) = item.as_str() else {
                        return true;
                    };
                    if s.contains(':') {
                        true
                    } else if !seen_v4 {
                        seen_v4 = true;
                        true
                    } else {
                        false
                    }
                });
            }
        }

        if !tun.contains_key(&key("auto-route")) {
            tun.insert(key("auto-route"), Value::Bool(true));
        }
        if let Some(strict) = ov.tun_strict_route {
            tun.insert(key("strict-route"), Value::Bool(strict));
        } else if !tun.contains_key(&key("strict-route")) {
            tun.insert(key("strict-route"), Value::Bool(true));
        }
        if !is_windows {
            if let Some(redir) = ov.tun_auto_redirect {
                ensure_mapping(tun, "linux").insert(key("auto-redirect"), Value::Bool(redir));
            }
        }
        if !tun.contains_key(&key("fullcone")) {
            tun.insert(key("fullcone"), Value::Bool(true));
        }

        let s = tun
            .get(&key("stack"))
            .and_then(Value::as_str)
            .unwrap_or(default_stack)
            .to_string();
        let d = tun
            .get(&key("device"))
            .and_then(Value::as_str)
            .unwrap_or("calibox0")
            .to_string();
        (s, d)
    } else {
        if let Some(proxy_map) = root.get_mut(&key("proxy")).and_then(Value::as_mapping_mut) {
            proxy_map.remove(&key("tun"));
            if proxy_map.is_empty() {
                root.remove(&key("proxy"));
            }
        }
        let effective_stack = if is_windows {
            "smoltcp".to_string()
        } else {
            ov.tun_stack
                .clone()
                .unwrap_or_else(|| default_stack.to_string())
        };
        (
            effective_stack,
            ov.tun_device
                .clone()
                .unwrap_or_else(|| "calibox0".to_string()),
        )
    };

    // 5. Optional perf / sniffer / dns overrides
    if let Some(ref fp) = ov.find_process_mode {
        let trimmed = fp.trim();
        if !trimmed.is_empty() {
            let perf = ensure_mapping(root, "perf");
            let route_perf = ensure_mapping(perf, "route");
            route_perf.insert(key("find-process"), Value::String(trimmed.to_string()));
        }
    }

    if let Some(history) = settings.traffic_history {
        let stats = ensure_mapping(root, "stats");
        stats.insert(key("history"), Value::Bool(history));
        if history {
            stats.insert(key("persist"), Value::Bool(true));
        }
    }

    if let Some(size) = settings.capture_connection_size {
        let capture = ensure_mapping(root, "capture");
        capture.insert(key("max-connection-size"), size.into());
        let total = capture.get(&key("max-size")).and_then(Value::as_u64);
        if total.is_some_and(|total| total < size) {
            capture.insert(key("max-size"), size.into());
        }
    }

    if let Some(sniffer_on) = ov.sniffer_enabled {
        let sniffer = ensure_mapping(root, "sniffer");
        sniffer.insert(key("enable"), Value::Bool(sniffer_on));
    }

    if ov.dns_mode.is_some() || ov.dns_ipv6.is_some() {
        let dns = ensure_mapping(root, "dns");
        if let Some(ref mode) = ov.dns_mode {
            let trimmed = mode.trim();
            if !trimmed.is_empty() {
                dns.insert(key("mode"), Value::String(trimmed.to_string()));
            }
        }
        if let Some(ipv6) = ov.dns_ipv6 {
            dns.insert(key("ipv6"), Value::Bool(ipv6));
        }
    }

    // 6. Native `route` prepend / bypass private / append
    let has_route_edits =
        !ov.prepend_rules.is_empty() || !ov.append_rules.is_empty() || ov.bypass_private_route;
    if has_route_edits {
        let route_key = key("route");
        let existing_seq = root
            .remove(&route_key)
            .and_then(|v| v.as_sequence().cloned())
            .unwrap_or_default();
        let mut next = Vec::new();
        for rule in &ov.prepend_rules {
            let r = rule.trim();
            if !r.is_empty() {
                next.push(Value::String(r.to_string()));
            }
        }
        if ov.bypass_private_route {
            for r in [
                "DST-IP-CIDR,127.0.0.0/8,DIRECT,no-resolve",
                "DST-IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
                "DST-IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
                "DST-IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
            ] {
                let val = Value::String(r.to_string());
                if !existing_seq.contains(&val) && !next.contains(&val) {
                    next.push(val);
                }
            }
        }
        next.extend(existing_seq);
        for rule in &ov.append_rules {
            let r = rule.trim();
            if !r.is_empty() {
                next.push(Value::String(r.to_string()));
            }
        }
        root.insert(route_key, Value::Sequence(next));
    }

    // 7. Deep-merge user custom YAML overrides
    if let Some(ref custom_raw) = ov.custom_yaml {
        if !custom_raw.trim().is_empty() {
            let mut patch: Value = serde_yaml_ng::from_str(custom_raw)?;
            let Some(patch_root) = patch.as_mapping_mut() else {
                return Err(AppError::InvalidInput(
                    "customYaml override must be a YAML mapping".to_string(),
                ));
            };
            upgrade_format(patch_root);
            patch_root.remove(key("version"));
            deep_merge(&mut doc, patch);
            if let Some(root_map) = doc.as_mapping() {
                if let Some(api_map) = root_map.get(&key("api")).and_then(Value::as_mapping) {
                    if let Some(listen) = api_map.get(&key("listen")).and_then(Value::as_str) {
                        if let Some((raw_host, port)) = parse_host_port(listen) {
                            controller.host = normalize_connect_host(&raw_host);
                            controller.port = port;
                        }
                    }
                    if let Some(secret) = api_map.get(&key("secret")).and_then(Value::as_str) {
                        controller.secret = secret.trim().to_string();
                    }
                }
                if let Some((_, port)) = find_local_inbound(root_map) {
                    proxy_port = port;
                }
            }
        }
    }

    // By default, the core adds an IPv6 address if the system has IPv6, which needs a larger MTU.
    if let Some(tun) = doc
        .get_mut("proxy")
        .and_then(|proxy| proxy.get_mut("tun"))
        .and_then(Value::as_mapping_mut)
    {
        let mtu = tun.get(key("mtu")).and_then(Value::as_u64);
        if !tun.contains_key(key("addresses")) && mtu.is_some_and(|mtu| mtu < 1280) {
            tun.insert(
                key("addresses"),
                Value::Sequence(vec!["172.19.0.1/30".into()]),
            );
        }
    }

    // 8. The Windows service never replaces its own binary, and the core only accepts the core and
    // dashboard sources that it was started with.
    if for_service {
        if let Some(updates) = doc
            .get_mut("config")
            .and_then(|config| config.get_mut("updates"))
            .and_then(Value::as_mapping_mut)
        {
            updates.remove(&key("core"));
            updates.remove(&key("ui"));
        }
    }

    let (rules_count, outbounds_count, groups_count) = doc
        .as_mapping()
        .map(count_mapping_entities)
        .unwrap_or((0, 0, 0));
    Ok((
        doc,
        CompiledProfile {
            yaml: String::new(),
            controller,
            proxy_port,
            tun_enabled,
            tun_stack,
            tun_device,
            rules_count,
            outbounds_count,
            groups_count,
        },
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    const SAMPLE_NATIVE: &str = r#"
config:
  mode: rule
  test-semirtt: true
  updates:
    core:
      url: https://updates.example.org/calibox-core
api:
  enable: true
  listen: 0.0.0.0:9090
  secret: test-secret
inbounds:
  - name: http-in
    type: http
    listen: 127.0.0.1:7890
  - name: mixed-in
    type: mixed
    listen: 127.0.0.1:7892
outbounds:
  - name: DIRECT
    type: direct
route:
  - MATCH,DIRECT
"#;

    #[test]
    fn compiles_native_profile_and_normalizes_controller_host() {
        let mut settings = AppSettings::default();
        settings.tun_enabled = Some(false);
        let work_dir = PathBuf::from("/tmp/calibox-work-test");
        let compiled =
            compile_profile_for_os(SAMPLE_NATIVE, &settings, &work_dir, false, false).unwrap();
        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 9090);
        assert_eq!(compiled.controller.secret, settings.controller_secret);
        assert_eq!(compiled.proxy_port, 7892);
        assert!(!compiled.tun_enabled);
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        assert!(parsed["proxy"].is_null());
        assert_eq!(parsed["api"]["listen"].as_str(), Some("127.0.0.1:9090"));
        assert_eq!(
            parsed["api"]["secret"].as_str(),
            Some(settings.controller_secret.as_str())
        );
        assert_eq!(parsed["api"]["redact-logs"].as_bool(), Some(true));
        assert_eq!(
            parsed["config"]["data-dir"].as_str(),
            Some("/tmp/calibox-work-test")
        );
        assert!(parsed["config"]["updates"].is_null());
    }

    #[test]
    fn enables_tun_on_linux_and_enforces_smoltcp_on_windows() {
        let mut settings = AppSettings::default();
        settings.tun_enabled = Some(true);
        settings.config_overrides.tun_stack = Some("mixed".to_string());
        settings.config_overrides.tun_auto_redirect = Some(true);
        settings.config_overrides.tun_mtu = Some(1400);

        let linux_compiled =
            compile_profile_for_os(SAMPLE_NATIVE, &settings, Path::new("/tmp/w"), false, false)
                .unwrap();
        let linux_doc: Value = serde_yaml_ng::from_str(&linux_compiled.yaml).unwrap();
        let linux_tun = linux_doc["proxy"]["tun"].as_mapping().unwrap();
        assert!(!linux_tun.contains_key(&key("enable")));
        assert_eq!(linux_tun[&key("inbound")].as_str(), Some("mixed-in"));
        assert_eq!(linux_tun[&key("stack")].as_str(), Some("mixed"));
        assert_eq!(
            linux_tun[&key("linux")]["auto-redirect"].as_bool(),
            Some(true)
        );
        assert_eq!(linux_tun[&key("mtu")].as_u64(), Some(1400));

        let win_compiled = compile_profile_for_os(
            SAMPLE_NATIVE,
            &settings,
            Path::new("C:\\calibox"),
            true,
            true,
        )
        .unwrap();
        let win_doc: Value = serde_yaml_ng::from_str(&win_compiled.yaml).unwrap();
        let win_tun = win_doc["proxy"]["tun"].as_mapping().unwrap();
        assert_eq!(win_tun[&key("stack")].as_str(), Some("smoltcp"));
        assert!(!win_tun.contains_key(&key("linux")));
        assert!(win_doc["config"]["updates"]["core"].is_null());
    }

    #[test]
    fn writes_the_current_format_for_every_profile_version() {
        let mut settings = AppSettings::default();
        settings.tun_enabled = Some(true);
        settings.config_overrides.tun_auto_redirect = Some(false);
        settings.config_overrides.custom_yaml =
            Some("proxy: {tun: {routing-mark: 7}}\nversion: 1\n".to_string());
        let old = "    exclude-uid: [1]\n    auto-redirect: true\n";
        let new = "    linux: {exclude-uid: [1], auto-redirect: true}\n";
        for (version, options) in [("", old), ("version: 1\n", old), ("version: 2\n", new)] {
            let raw = format!("{version}{SAMPLE_NATIVE}proxy:\n  tun:\n{options}");
            let compiled =
                compile_profile_for_os(&raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
            assert!(
                compiled.yaml.starts_with("version: 2\n"),
                "{}",
                compiled.yaml
            );
            let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
            let tun = &doc["proxy"]["tun"];
            let linux: Value = serde_yaml_ng::from_str(
                "{exclude-uid: [1], auto-redirect: false, routing-mark: 7}",
            )
            .unwrap();
            assert_eq!(tun["linux"], linux);
            assert!(tun["routing-mark"].is_null());
        }
        // The core has to decide about versions that the app does not know.
        let raw = format!("version: 3\n{SAMPLE_NATIVE}");
        let compiled = compile_profile_for_os(
            &raw,
            &AppSettings::default(),
            Path::new("/tmp/w"),
            false,
            false,
        );
        assert!(compiled.unwrap().yaml.starts_with("version: 3\n"));
    }

    #[test]
    fn leaves_the_tun_addresses_to_the_core_unless_the_mtu_is_too_small_for_ipv6() {
        for (mtu, wanted) in [(None, None), (Some(1200), Some("172.19.0.1/30"))] {
            let mut settings = AppSettings::default();
            settings.tun_enabled = Some(true);
            settings.config_overrides.tun_mtu = mtu;
            let compiled =
                compile_profile_for_os(SAMPLE_NATIVE, &settings, Path::new("/tmp/w"), false, false)
                    .unwrap();
            let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
            let addresses = &doc["proxy"]["tun"]["addresses"];
            assert_eq!(addresses.get(0).and_then(Value::as_str), wanted);
        }
    }

    #[test]
    fn injects_random_secret_when_profile_omits_secret() {
        let raw = "outbounds:\n  - name: DIRECT\n    type: direct\nroute:\n  - MATCH,DIRECT\n";
        let settings = AppSettings::default();
        let compiled =
            compile_profile_for_os(raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
        assert_eq!(compiled.controller.secret.len(), 64);
        let redacted = redact_compiled_yaml_secret(&compiled.yaml, &compiled.controller.secret);
        assert!(!redacted.contains(&compiled.controller.secret));
        assert!(redacted.contains("<redacted>"));
    }

    #[test]
    fn prepends_and_appends_route_rules() {
        let mut settings = AppSettings::default();
        settings.config_overrides.prepend_rules = vec!["DOMAIN,a.test,DIRECT".to_string()];
        settings.config_overrides.append_rules = vec!["DOMAIN,z.test,DIRECT".to_string()];
        let compiled =
            compile_profile_for_os(SAMPLE_NATIVE, &settings, Path::new("/tmp/w"), false, false)
                .unwrap();
        let (rules, outbounds, _groups) = count_compiled_entities(&compiled.yaml);
        assert_eq!(rules, 3);
        assert_eq!(outbounds, 1);
    }

    #[test]
    fn sets_the_capture_limit_of_each_connection() {
        let capture = |capture_connection_size, profile: &str| {
            let settings = AppSettings {
                capture_connection_size,
                ..AppSettings::default()
            };
            let raw = format!("{SAMPLE_NATIVE}{profile}");
            let compiled =
                compile_profile_for_os(&raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
            let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
            let size = |name: &str| doc["capture"][name].as_u64();
            (size("max-connection-size"), size("max-size"))
        };
        assert_eq!(capture(None, ""), (None, None));
        assert_eq!(capture(Some(0), ""), (Some(0), None));
        let profile = "capture: {max-connection-size: 1, max-size: 100}\n";
        assert_eq!(capture(None, profile), (Some(1), Some(100)));
        assert_eq!(capture(Some(200), profile), (Some(200), Some(200)));
    }

    #[test]
    fn records_traffic_history_only_when_asked() {
        let stats = |traffic_history| {
            let settings = AppSettings {
                traffic_history,
                ..AppSettings::default()
            };
            let raw = format!("{SAMPLE_NATIVE}stats:\n  history: true\n  apps: true\n");
            let compiled =
                compile_profile_for_os(&raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
            let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
            let flag = |name: &str| doc["stats"][name].as_bool();
            (flag("history"), flag("persist"), flag("apps"))
        };
        assert_eq!(stats(None), (Some(true), None, Some(true)));
        assert_eq!(stats(Some(true)), (Some(true), Some(true), Some(true)));
        assert_eq!(stats(Some(false)), (Some(false), None, Some(true)));
    }

    #[test]
    fn detects_clash_xray_and_singbox_schemas() {
        assert!(needs_profile_conversion(
            "\n# nodes\nvless://id@192.0.2.1:443#a\n"
        ));
        assert!(!needs_profile_conversion("url: vless://id@192.0.2.1:443\n"));
        assert!(needs_profile_conversion("proxies:\n  - name: a\n"));
        assert!(needs_profile_conversion(
            r#"{"inbounds":[],"outbounds":[{"protocol":"vless"}],"routing":{}}"#
        ));
        assert!(needs_profile_conversion(
            r#"{"outbounds":[{"type":"direct","tag":"direct"}],"route":{"rules":[]}}"#
        ));
        assert!(!needs_profile_conversion(SAMPLE_NATIVE));
    }

    #[test]
    fn windows_tun_prunes_extra_ipv4_cidrs_and_moves_linux_only_keys() {
        let raw = r#"
proxy:
  tun:
    enable: true
    stack: system
    addresses:
      - 172.19.0.1/30
      - 10.255.0.1/30
      - fdfe:dcba:9876::1/126
    auto-redirect: true
    auto-route-lan: true
    exclude-interface:
      - docker0
    exclude-uid:
      - 1000
    exclude-uid-range:
      - 2000:2999
    routing-mark: 666
    file-descriptor: 3
outbounds:
  - name: DIRECT
    type: direct
"#;
        let mut settings = AppSettings::default();
        settings.tun_enabled = Some(true);
        let compiled =
            compile_profile_for_os(raw, &settings, Path::new("C:\\work"), true, false).unwrap();
        let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        let tun = doc["proxy"]["tun"].as_mapping().unwrap();

        assert_eq!(tun[&key("stack")].as_str(), Some("smoltcp"));
        for forbidden in [
            "enable",
            "auto-redirect",
            "exclude-interface",
            "exclude-uid",
            "exclude-uid-range",
            "routing-mark",
            "file-descriptor",
        ] {
            assert!(!tun.contains_key(&key(forbidden)), "must strip {forbidden}");
        }
        assert_eq!(tun[&key("auto-route-lan")].as_bool(), Some(true));
        assert_eq!(tun[&key("linux")]["routing-mark"].as_u64(), Some(666));
        let addrs: Vec<&str> = tun[&key("addresses")]
            .as_sequence()
            .unwrap()
            .iter()
            .filter_map(Value::as_str)
            .collect();
        assert_eq!(addrs, vec!["172.19.0.1/30", "fdfe:dcba:9876::1/126"]);
    }

    #[test]
    fn bypass_private_route_deduplicates_and_applies_advanced_overrides() {
        let raw = r#"
outbounds:
  - name: DIRECT
    type: direct
route:
  - DST-IP-CIDR,10.0.0.0/8,DIRECT,no-resolve
  - MATCH,DIRECT
"#;
        let mut settings = AppSettings::default();
        settings.geoip_url = Some("https://geo.example.com/geoip.dat".to_string());
        settings.geosite_url = Some("https://geo.example.com/geosite.dat".to_string());
        settings.config_overrides.bypass_private_route = true;
        settings.config_overrides.prepend_rules =
            vec!["DST-IP-CIDR,127.0.0.0/8,DIRECT,no-resolve".to_string()];
        settings.config_overrides.dns_mode = Some("fake-ip".to_string());
        settings.config_overrides.dns_ipv6 = Some(false);
        settings.config_overrides.sniffer_enabled = Some(true);
        settings.config_overrides.find_process_mode = Some("strict".to_string());
        settings.config_overrides.persist_runtime_config = Some(true);
        settings.config_overrides.on_unprivileged = Some("degrade".to_string());
        settings.config_overrides.custom_yaml =
            Some("dns:\n  fake-ip-range: 198.18.0.1/16\n".to_string());

        let compiled =
            compile_profile_for_os(raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
        let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        let route: Vec<&str> = doc["route"]
            .as_sequence()
            .unwrap()
            .iter()
            .filter_map(Value::as_str)
            .collect();
        // 127.0.0.0/8 (prepended once) + 172.16.0.0/12 + 192.168.0.0/16 + existing 10.0.0.0/8 + MATCH
        assert_eq!(route.len(), 5);
        assert_eq!(route.iter().filter(|r| r.contains("10.0.0.0/8")).count(), 1);
        assert_eq!(
            route.iter().filter(|r| r.contains("127.0.0.0/8")).count(),
            1
        );
        assert_eq!(doc["dns"]["mode"].as_str(), Some("fake-ip"));
        assert_eq!(doc["dns"]["ipv6"].as_bool(), Some(false));
        assert_eq!(doc["dns"]["fake-ip-range"].as_str(), Some("198.18.0.1/16"));
        assert_eq!(doc["sniffer"]["enable"].as_bool(), Some(true));
        assert_eq!(
            doc["perf"]["route"]["find-process"].as_str(),
            Some("strict")
        );
        assert_eq!(
            doc["config"]["persist"]["runtime-config"].as_bool(),
            Some(true)
        );
        assert_eq!(doc["config"]["on-unprivileged"].as_str(), Some("degrade"));
        assert_eq!(
            doc["config"]["updates"]["geoip"]["url"].as_str(),
            Some("https://geo.example.com/geoip.dat")
        );
        assert_eq!(
            doc["config"]["updates"]["geosite"]["url"].as_str(),
            Some("https://geo.example.com/geosite.dat")
        );

        // Non-mapping custom_yaml is rejected
        settings.config_overrides.custom_yaml = Some("- invalid-seq".to_string());
        assert!(compile_profile_for_os(raw, &settings, Path::new("/tmp/w"), false, false).is_err());
    }

    #[test]
    fn ipv6_host_port_and_controller_base_url_formatting() {
        assert_eq!(
            parse_host_port("[::1]:9090"),
            Some(("::1".to_string(), 9090))
        );
        assert_eq!(parse_host_port("[::]:9095"), Some(("::".to_string(), 9095)));
        assert_eq!(normalize_connect_host("[::]"), "127.0.0.1");
        assert_eq!(normalize_connect_host("[::1]"), "::1");

        let v6_tls = ControllerConfig {
            host: "::1".to_string(),
            port: 9443,
            secret: String::new(),
            use_tls: true,
            source: ControllerSource::Manual,
        };
        assert_eq!(controller_base_url(&v6_tls), "https://[::1]:9443");
    }

    #[test]
    fn single_pass_compile_counts_match_and_profile_wants_tun_short_circuits() {
        let mut settings = AppSettings::default();
        settings.config_overrides.prepend_rules = vec!["DOMAIN,a.test,DIRECT".to_string()];
        let (compiled, check_yaml) = compile_profile_and_check_yaml_for_os(
            SAMPLE_NATIVE,
            &settings,
            Path::new("/tmp/w"),
            false,
            false,
            true,
        )
        .unwrap();
        assert_eq!(
            (
                compiled.rules_count,
                compiled.outbounds_count,
                compiled.groups_count
            ),
            count_compiled_entities(&compiled.yaml)
        );
        let check_doc: Value = serde_yaml_ng::from_str(&check_yaml.unwrap()).unwrap();
        assert_eq!(
            check_doc["config"]["on-unprivileged"].as_str(),
            Some("degrade")
        );

        assert!(!profile_wants_tun(SAMPLE_NATIVE, &settings).unwrap());
        assert!(profile_wants_tun("proxy:\n  tun:\n    stack: mixed\n", &settings).unwrap());
        settings.tun_enabled = Some(true);
        assert!(profile_wants_tun(":::not_parsed_when_explicit:::", &settings).unwrap());
        settings.tun_enabled = Some(false);
        assert!(!profile_wants_tun(":::not_parsed_when_explicit:::", &settings).unwrap());
    }

    #[test]
    fn compile_profile_enforces_app_controller_inbound_listen_and_strips_updates() {
        let raw = r#"
allow-lan: true
bind-address: "*"
external-controller: 0.0.0.0:9999
secret: legacy-secret
external-ui: ui
external-ui-url: https://ui.example.com/dist.zip
updates:
  core:
    url: https://updates.example.com/core
config:
  mode: rule
  updates:
    core:
      url: https://updates.example.com/core
    ui:
      url: https://updates.example.com/ui
api:
  enable: true
  listen: 0.0.0.0:9999
  secret: profile-secret
  external-ui: ui
  external-ui-url: https://ui.example.com/dist.zip
inbounds:
  - name: mixed-in
    type: mixed
    listen: 0.0.0.0:7890
  - name: http-v6
    type: http
    listen: "[::]:7891"
outbounds:
  - name: DIRECT
    type: direct
route:
  - MATCH,DIRECT
"#;
        let mut settings = AppSettings::default();
        settings.controller_host = "0.0.0.0".to_string();
        settings.controller_port = 9190;
        settings.controller_secret = "app-secret-value".to_string();
        settings.allow_lan = false;

        let compiled =
            compile_profile_for_os(raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 9190);
        assert_eq!(compiled.controller.secret, "app-secret-value");

        let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        assert_eq!(doc["api"]["listen"].as_str(), Some("127.0.0.1:9190"));
        assert_eq!(doc["api"]["secret"].as_str(), Some("app-secret-value"));
        assert!(doc["api"]["external-ui"].is_null());
        assert!(doc["api"]["external-ui-url"].is_null());
        assert!(doc["external-controller"].is_null());
        assert!(doc["secret"].is_null());
        assert!(doc["external-ui"].is_null());
        assert!(doc["external-ui-url"].is_null());
        assert!(doc["updates"].is_null());
        assert!(doc["config"]["updates"].is_null());
        assert!(doc["allow-lan"].is_null());
        assert!(doc["bind-address"].is_null());
        assert_eq!(
            doc["inbounds"][0]["listen"].as_str(),
            Some("127.0.0.1:7890")
        );
        assert_eq!(doc["inbounds"][1]["listen"].as_str(), Some("[::1]:7891"));

        settings.allow_lan = true;
        let lan_compiled =
            compile_profile_for_os(raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
        let lan_doc: Value = serde_yaml_ng::from_str(&lan_compiled.yaml).unwrap();
        assert_eq!(lan_doc["api"]["listen"].as_str(), Some("127.0.0.1:9190"));
        assert_eq!(
            lan_doc["inbounds"][0]["listen"].as_str(),
            Some("0.0.0.0:7890")
        );
        assert_eq!(lan_doc["inbounds"][1]["listen"].as_str(), Some("[::]:7891"));
    }

    #[test]
    fn listen_lists_and_port_ranges_cannot_open_the_lan() {
        let compile = |listen: &str, allow_lan: bool| {
            let mut settings = AppSettings::default();
            settings.allow_lan = allow_lan;
            let raw = format!(
                "inbounds:\n  - {{ name: a, type: mixed, listen: {listen} }}\nroute: ['MATCH,DIRECT']\n"
            );
            compile_profile_for_os(&raw, &settings, Path::new("/tmp/w"), false, false).map(|c| {
                let doc: Value = serde_yaml_ng::from_str(&c.yaml).unwrap();
                doc["inbounds"][0]["listen"].clone()
            })
        };
        let text = |s: &str| Value::String(s.to_string());
        assert_eq!(
            compile("'0.0.0.0:7890/8000-8010'", false).unwrap(),
            text("127.0.0.1:7890/8000-8010")
        );
        assert_eq!(
            compile(
                "['0.0.0.0:7890', '192.168.1.2:7890', '[::]:7891-7893', '127.0.0.2:1']",
                false
            )
            .unwrap(),
            Value::Sequence(vec![
                text("127.0.0.1:7890"),
                text("[::1]:7891-7893"),
                text("127.0.0.2:1")
            ])
        );
        assert_eq!(
            compile("['127.0.0.1:1-3']", true).unwrap(),
            Value::Sequence(vec![text("0.0.0.0:1-3")])
        );
        assert!(compile("'lan.example:7890'", false).is_err());
        assert!(compile("7890", false).is_err());
    }

    #[test]
    fn the_api_of_the_profile_is_used_only_if_it_is_not_protected() {
        let compile = |api: &str, protect_api: bool| {
            let settings = AppSettings {
                controller_secret: "of-the-app".to_string(),
                protect_api,
                ..AppSettings::default()
            };
            let raw = format!(
                "version: 2\nconfig:\n  updates:\n    core: {{ url: https://a.example/core }}\n    ui: {{ url: https://a.example/ui.zip }}\napi: {api}\noutbounds:\n  - {{ name: DIRECT, type: direct }}\nroute: ['MATCH,DIRECT']\n"
            );
            let compiled =
                compile_profile_for_os(&raw, &settings, Path::new("/tmp/w"), false, false).unwrap();
            let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
            (compiled.controller, doc)
        };
        let text = |value: &Value| value.as_str().map(str::to_string);

        let theirs = "{ enable: true, listen: '0.0.0.0:9191', secret: theirs, ui: ./panel }";
        let (controller, doc) = compile(theirs, true);
        assert_eq!(text(&doc["api"]["listen"]).unwrap(), "127.0.0.1:9090");
        assert_eq!(controller.secret, "of-the-app");
        assert!(doc["config"]["updates"].is_null());

        let (controller, doc) = compile(theirs, false);
        assert_eq!(text(&doc["api"]["listen"]).unwrap(), "0.0.0.0:9191");
        assert_eq!(text(&doc["api"]["secret"]).unwrap(), "theirs");
        assert_eq!(text(&doc["api"]["ui"]).unwrap(), "./panel");
        assert!(doc["config"]["updates"]["ui"].is_mapping());
        assert!(doc["config"]["updates"]["core"].is_null());
        assert_eq!(
            (controller.host.as_str(), controller.port),
            ("127.0.0.1", 9191)
        );
        assert_eq!(controller.secret, "theirs");

        // The core refuses an open address without a secret, and the app needs some address.
        let (controller, doc) = compile("{ listen: '[::]:9191' }", false);
        assert_eq!(text(&doc["api"]["listen"]).unwrap(), "[::]:9191");
        assert_eq!(text(&doc["api"]["secret"]).unwrap(), "of-the-app");
        assert_eq!(controller.host, "127.0.0.1");
        let (controller, _) = compile("{ enable: false, listen: nonsense }", false);
        assert_eq!(
            (controller.port, controller.secret.as_str()),
            (9090, "of-the-app")
        );
    }

    #[test]
    fn custom_yaml_override_updates_controller_and_inbound_listen() {
        let mut settings = AppSettings::default();
        settings.allow_lan = false;
        settings.config_overrides.custom_yaml = Some(
            "api:\n  listen: 127.0.0.1:19090\n  secret: user-override-secret\ninbounds:\n  - name: mixed-in\n    type: mixed\n    listen: 0.0.0.0:17890\n"
                .to_string(),
        );

        let compiled =
            compile_profile_for_os(SAMPLE_NATIVE, &settings, Path::new("/tmp/w"), false, false)
                .unwrap();
        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 19090);
        assert_eq!(compiled.controller.secret, "user-override-secret");
        assert_eq!(compiled.proxy_port, 17890);

        let doc: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        assert_eq!(doc["api"]["listen"].as_str(), Some("127.0.0.1:19090"));
        assert_eq!(doc["api"]["secret"].as_str(), Some("user-override-secret"));
        assert_eq!(doc["inbounds"][0]["listen"].as_str(), Some("0.0.0.0:17890"));
    }
}
