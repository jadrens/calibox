use std::path::Path;
use serde_yaml_ng::{Mapping, Value};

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

pub fn is_clash_schema(raw_yaml: &str) -> bool {
    let Ok(Value::Mapping(map)) = serde_yaml_ng::from_str::<Value>(raw_yaml) else {
        return false;
    };
    let has_outbounds = map.contains_key(&key("outbounds"));
    if has_outbounds {
        return false;
    }
    map.contains_key(&key("proxies"))
        || map.contains_key(&key("proxy-groups"))
        || map.contains_key(&key("rules"))
}

pub fn normalize_connect_host(raw: &str) -> String {
    let trimmed = raw.trim().trim_matches(|c| c == '[' || c == ']');
    match trimmed {
        "" | "0.0.0.0" | "::" | "*" => "127.0.0.1".to_string(),
        other => other.to_string(),
    }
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

pub fn count_compiled_entities(yaml: &str) -> (usize, usize, usize) {
    let Ok(Value::Mapping(map)) = serde_yaml_ng::from_str::<Value>(yaml) else {
        return (0, 0, 0);
    };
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

pub fn compile_profile(
    raw_yaml: &str,
    settings: &AppSettings,
    work_dir: &Path,
) -> AppResult<CompiledProfile> {
    let mut doc: Value = serde_yaml_ng::from_str(raw_yaml)?;
    let root = doc.as_mapping_mut().ok_or_else(|| {
        AppError::InvalidInput("Profile YAML root must be a mapping".to_string())
    })?;

    let ov = &settings.config_overrides;

    // 1. Ensure `config` mapping and native data-dir
    {
        let cfg = ensure_mapping(root, "config");
        cfg.insert(
            key("data-dir"),
            Value::String(work_dir.to_string_lossy().to_string()),
        );
        if let Some(ud) = ov.unified_delay {
            cfg.insert(key("enable-unified-delay"), Value::Bool(ud));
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
                geoip.insert(key("url"), Value::String(trimmed.to_string()));
            }
        }
        if let Some(ref geosite_url) = settings.geosite_url {
            let trimmed = geosite_url.trim();
            if !trimmed.is_empty() {
                let updates = ensure_mapping(cfg, "updates");
                let geosite = ensure_mapping(updates, "geosite");
                geosite.insert(key("url"), Value::String(trimmed.to_string()));
            }
        }
    }

    // 2. Ensure `api` mapping & resolve controller config
    let controller = {
        let api = ensure_mapping(root, "api");
        api.insert(key("enable"), Value::Bool(true));

        let existing_listen = api
            .get(&key("listen"))
            .and_then(Value::as_str)
            .map(str::to_string);
        let listen = match existing_listen {
            Some(l) if !l.trim().is_empty() => l,
            _ => {
                let default_listen = format!(
                    "{}:{}",
                    settings.controller_host.trim(),
                    settings.controller_port
                );
                api.insert(key("listen"), Value::String(default_listen.clone()));
                default_listen
            }
        };

        let existing_secret = api
            .get(&key("secret"))
            .and_then(Value::as_str)
            .map(str::to_string)
            .unwrap_or_default();
        let secret = if existing_secret.is_empty() && !settings.controller_secret.trim().is_empty() {
            let s = settings.controller_secret.trim().to_string();
            api.insert(key("secret"), Value::String(s.clone()));
            s
        } else {
            existing_secret
        };

        let (raw_host, port) =
            parse_host_port(&listen).unwrap_or(("127.0.0.1".to_string(), settings.controller_port));
        ControllerConfig {
            host: normalize_connect_host(&raw_host),
            port,
            secret,
            use_tls: false,
            source: ControllerSource::Profile,
        }
    };

    // 3. Ensure a local inbound exists for system proxy / TUN binding
    let (inbound_name, proxy_port) = match find_local_inbound(root) {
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
            inbound.insert(key("name"), Value::String("mixed-in".to_string()));
            inbound.insert(key("type"), Value::String("mixed".to_string()));
            inbound.insert(key("listen"), Value::String("127.0.0.1:7890".to_string()));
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
        // Never leave a stray `enable` field (calibox-core uses deny_unknown_fields)
        tun.remove(&key("enable"));

        if !tun.contains_key(&key("inbound")) {
            tun.insert(key("inbound"), Value::String(inbound_name));
        }
        if let Some(ref stack) = ov.tun_stack {
            let trimmed = stack.trim();
            if !trimmed.is_empty() {
                tun.insert(key("stack"), Value::String(trimmed.to_string()));
            }
        } else if !tun.contains_key(&key("stack")) {
            tun.insert(key("stack"), Value::String("mixed".to_string()));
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
            tun.insert(key("mtu"), Value::from(1420u16));
        }

        if !tun.contains_key(&key("addresses")) {
            tun.insert(
                key("addresses"),
                Value::Sequence(vec![Value::String("172.19.0.1/30".to_string())]),
            );
        }
        if !tun.contains_key(&key("enable-auto-route")) {
            tun.insert(key("enable-auto-route"), Value::Bool(true));
        }
        if let Some(strict) = ov.tun_strict_route {
            tun.insert(key("enable-strict-route"), Value::Bool(strict));
        } else if !tun.contains_key(&key("enable-strict-route")) {
            tun.insert(key("enable-strict-route"), Value::Bool(true));
        }
        if let Some(redir) = ov.tun_auto_redirect {
            tun.insert(key("enable-auto-redirect"), Value::Bool(redir));
        }
        if !tun.contains_key(&key("enable-endpoint-independent-nat")) {
            tun.insert(key("enable-endpoint-independent-nat"), Value::Bool(true));
        }

        let s = tun
            .get(&key("stack"))
            .and_then(Value::as_str)
            .unwrap_or("mixed")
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
        (
            ov.tun_stack.clone().unwrap_or_else(|| "mixed".to_string()),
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
            dns.insert(key("enable-ipv6"), Value::Bool(ipv6));
        }
    }

    // 6. Native `route` prepend / bypass private / append
    let has_route_edits = !ov.prepend_rules.is_empty()
        || !ov.append_rules.is_empty()
        || ov.bypass_private_route;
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

    // 7. Deep-merge custom YAML overrides
    if let Some(ref custom_raw) = ov.custom_yaml {
        if !custom_raw.trim().is_empty() {
            let patch: Value = serde_yaml_ng::from_str(custom_raw)?;
            if !patch.is_mapping() {
                return Err(AppError::InvalidInput(
                    "customYaml override must be a YAML mapping".to_string(),
                ));
            }
            deep_merge(&mut doc, patch);
        }
    }

    let yaml = serde_yaml_ng::to_string(&doc)?;
    Ok(CompiledProfile {
        yaml,
        controller,
        proxy_port,
        tun_enabled,
        tun_stack,
        tun_device,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    const SAMPLE_NATIVE: &str = r#"
config:
  mode: rule
  enable-unified-delay: true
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
        let compiled = compile_profile(SAMPLE_NATIVE, &settings, &work_dir).unwrap();
        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 9090);
        assert_eq!(compiled.controller.secret, "test-secret");
        assert_eq!(compiled.proxy_port, 7892);
        assert!(!compiled.tun_enabled);
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        assert!(parsed["proxy"].is_null());
        assert_eq!(parsed["config"]["data-dir"].as_str(), Some("/tmp/calibox-work-test"));
    }

    #[test]
    fn enables_tun_without_unknown_enable_field() {
        let mut settings = AppSettings::default();
        settings.tun_enabled = Some(true);
        settings.config_overrides.tun_stack = Some("mixed".to_string());
        settings.config_overrides.tun_mtu = Some(1400);
        let compiled = compile_profile(SAMPLE_NATIVE, &settings, Path::new("/tmp/w")).unwrap();
        assert!(compiled.tun_enabled);
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        let tun = parsed["proxy"]["tun"].as_mapping().expect("proxy.tun mapping");
        assert!(!tun.contains_key(&key("enable")));
        assert_eq!(tun[&key("inbound")].as_str(), Some("mixed-in"));
        assert_eq!(tun[&key("stack")].as_str(), Some("mixed"));
        assert_eq!(tun[&key("mtu")].as_u64(), Some(1400));
    }

    #[test]
    fn prepends_and_appends_route_rules() {
        let mut settings = AppSettings::default();
        settings.config_overrides.prepend_rules = vec!["DOMAIN,a.test,DIRECT".to_string()];
        settings.config_overrides.append_rules = vec!["DOMAIN,z.test,DIRECT".to_string()];
        let compiled = compile_profile(SAMPLE_NATIVE, &settings, Path::new("/tmp/w")).unwrap();
        let (rules, outbounds, _groups) = count_compiled_entities(&compiled.yaml);
        assert_eq!(rules, 3);
        assert_eq!(outbounds, 1);
    }

    #[test]
    fn detects_clash_schema() {
        assert!(is_clash_schema("proxies:\n  - name: a\n"));
        assert!(!is_clash_schema(SAMPLE_NATIVE));
    }

    #[test]
    fn compiles_real_desktop_yaml_and_passes_core_check() {
        let desktop_yaml = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../../calibox-config-generator/output/desktop.yaml");
        let core_bin = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../../calibox-core/target/debug/calibox-core");
        if !desktop_yaml.is_file() || !core_bin.is_file() {
            return;
        }
        let raw = std::fs::read_to_string(&desktop_yaml).expect("read desktop.yaml");
        let mut doc: Value = serde_yaml_ng::from_str(&raw).expect("parse desktop.yaml");
        // Drop GEOSITE/GEOIP rules only in this isolated unit test so it doesn't depend on external .dat assets.
        if let Some(route) = doc.get_mut("route").and_then(Value::as_sequence_mut) {
            route.retain(|v| {
                v.as_str()
                    .map(|s| {
                        let up = s.to_ascii_uppercase();
                        !up.contains("GEOSITE") && !up.contains("GEOIP")
                    })
                    .unwrap_or(true)
            });
        }
        let filtered_raw = serde_yaml_ng::to_string(&doc).expect("serialize desktop.yaml");

        let work_dir = std::env::temp_dir().join(format!("calibox-smoke-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&work_dir).unwrap();

        for tun_on in [false, true] {
            let mut settings = AppSettings::default();
            settings.tun_enabled = Some(tun_on);
            let compiled = compile_profile(&filtered_raw, &settings, &work_dir).expect("compile");
            let out_yaml = work_dir.join(format!("runtime-tun-{tun_on}.yaml"));
            std::fs::write(&out_yaml, &compiled.yaml).unwrap();
            let output = std::process::Command::new(&core_bin)
                .arg("-d")
                .arg(&work_dir)
                .arg("-c")
                .arg(&out_yaml)
                .arg("--check")
                .output()
                .expect("run calibox-core --check");
            assert!(
                output.status.success(),
                "calibox-core --check failed (tun={tun_on}): {}",
                String::from_utf8_lossy(&output.stderr)
            );
        }

        let _ = std::fs::remove_dir_all(&work_dir);
    }
}
