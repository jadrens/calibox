use serde_yaml_ng::{Mapping, Value};

use crate::error::{AppError, AppResult};
use crate::state::{
    AppSettings, ConfigOverrides, ControllerConfig, ControllerSource, GeoSourceConfig,
};

#[derive(Debug, Clone)]
pub struct CompiledProfile {
    pub yaml: String,
    pub controller: ControllerConfig,
    pub proxy_port: u16,
    pub tun_enabled: bool,
}

fn k(s: &str) -> Value {
    Value::String(s.to_string())
}

fn ensure_default(map: &mut Mapping, key: &str, default_val: Value) {
    let key_val = k(key);
    if !map.contains_key(&key_val) {
        map.insert(key_val, default_val);
    }
}

fn ensure_submap<'a>(map: &'a mut Mapping, key: &str) -> &'a mut Mapping {
    let key_val = k(key);
    if !matches!(map.get(&key_val), Some(Value::Mapping(_))) {
        map.insert(key_val.clone(), Value::Mapping(Mapping::new()));
    }
    match map.get_mut(&key_val) {
        Some(Value::Mapping(m)) => m,
        _ => unreachable!(),
    }
}

fn apply_tun_defaults(tun: &mut Mapping) {
    ensure_default(tun, "enable", Value::Bool(false));
    ensure_default(tun, "stack", Value::String("mixed".to_string()));
    ensure_default(tun, "auto-route", Value::Bool(true));
    ensure_default(tun, "auto-detect-interface", Value::Bool(true));
    ensure_default(
        tun,
        "dns-hijack",
        Value::Sequence(vec![Value::String("any:53".to_string())]),
    );
}

fn apply_compat_defaults(root: &mut Mapping) {
    ensure_default(root, "mixed-port", Value::Number(7890.into()));
    ensure_default(root, "allow-lan", Value::Bool(false));
    ensure_default(root, "mode", Value::String("rule".to_string()));
    ensure_default(root, "log-level", Value::String("info".to_string()));
    ensure_default(root, "ipv6", Value::Bool(true));

    let ec_key = k("external-controller");
    let ec_missing = match root.get(&ec_key) {
        None => true,
        Some(Value::String(s)) => s.trim().is_empty(),
        Some(Value::Null) => true,
        _ => false,
    };
    if ec_missing {
        root.insert(ec_key, Value::String("127.0.0.1:9090".to_string()));
    }

    // DNS defaults
    {
        let dns = ensure_submap(root, "dns");
        ensure_default(dns, "enable", Value::Bool(true));
        ensure_default(dns, "enhanced-mode", Value::String("fake-ip".to_string()));
        ensure_default(dns, "fake-ip-range", Value::String("198.18.0.1/16".to_string()));
        ensure_default(
            dns,
            "default-nameserver",
            Value::Sequence(vec![
                Value::String("223.5.5.5".to_string()),
                Value::String("119.29.29.29".to_string()),
            ]),
        );
        ensure_default(
            dns,
            "nameserver",
            Value::Sequence(vec![
                Value::String("223.5.5.5".to_string()),
                Value::String("119.29.29.29".to_string()),
            ]),
        );
    }

    // Profile persistence defaults
    {
        let profile = ensure_submap(root, "profile");
        ensure_default(profile, "store-selected", Value::Bool(true));
        ensure_default(profile, "store-fake-ip", Value::Bool(true));
    }

    // TUN defaults
    {
        let tun = ensure_submap(root, "tun");
        apply_tun_defaults(tun);
    }

    // Fallback Proxy group if proxy-groups missing or empty
    let groups_key = k("proxy-groups");
    let groups_empty = match root.get(&groups_key) {
        None | Some(Value::Null) => true,
        Some(Value::Sequence(seq)) => seq.is_empty(),
        _ => false,
    };
    if groups_empty {
        let mut group_proxies = Vec::new();
        if let Some(Value::Sequence(proxies)) = root.get(&k("proxies")) {
            for p in proxies {
                if let Some(name) = p.get("name").and_then(|v| v.as_str()) {
                    group_proxies.push(Value::String(name.to_string()));
                }
            }
        }
        if group_proxies.is_empty() {
            group_proxies.push(Value::String("DIRECT".to_string()));
        }
        let mut group = Mapping::new();
        group.insert(k("name"), Value::String("Proxy".to_string()));
        group.insert(k("type"), Value::String("select".to_string()));
        group.insert(k("proxies"), Value::Sequence(group_proxies));
        root.insert(groups_key, Value::Sequence(vec![Value::Mapping(group)]));
    }

    // Fallback MATCH rule if rules missing or empty
    let rules_key = k("rules");
    let rules_empty = match root.get(&rules_key) {
        None | Some(Value::Null) => true,
        Some(Value::Sequence(seq)) => seq.is_empty(),
        _ => false,
    };
    if rules_empty {
        root.insert(
            rules_key,
            Value::Sequence(vec![Value::String("MATCH,Proxy".to_string())]),
        );
    }
}

fn apply_geo_source(root: &mut Mapping, geo: &GeoSourceConfig) {
    let preset = geo.preset.trim().to_ascii_lowercase();
    if preset.is_empty() || preset == "profile" {
        return;
    }

    let (geoip, geosite, mmdb, asn): (Option<&str>, Option<&str>, Option<&str>, Option<&str>) =
        match preset.as_str() {
            "metacubex-github" | "metacubex_github" => (
                Some("https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat"),
                Some("https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat"),
                Some("https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/country.mmdb"),
                Some("https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb"),
            ),
            "metacubex-jsdelivr" | "metacubex_jsdelivr" => (
                Some("https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat"),
                Some("https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat"),
                Some("https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/country.mmdb"),
                Some("https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/GeoLite2-ASN.mmdb"),
            ),
            "loyalsoldier" => (
                Some("https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat"),
                Some("https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat"),
                Some("https://github.com/Loyalsoldier/geoip/releases/latest/download/Country.mmdb"),
                Some("https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb"),
            ),
            "custom" => (
                geo.geoip_url.as_deref().map(str::trim).filter(|s| !s.is_empty()),
                geo.geosite_url.as_deref().map(str::trim).filter(|s| !s.is_empty()),
                geo.mmdb_url.as_deref().map(str::trim).filter(|s| !s.is_empty()),
                geo.asn_url.as_deref().map(str::trim).filter(|s| !s.is_empty()),
            ),
            _ => return,
        };

    let geox = ensure_submap(root, "geox-url");
    if let Some(u) = geoip {
        geox.insert(k("geoip"), Value::String(u.to_string()));
    }
    if let Some(u) = geosite {
        geox.insert(k("geosite"), Value::String(u.to_string()));
    }
    if let Some(u) = mmdb {
        geox.insert(k("mmdb"), Value::String(u.to_string()));
    }
    if let Some(u) = asn {
        geox.insert(k("asn"), Value::String(u.to_string()));
    }
}

fn deep_merge_mapping(target: &mut Mapping, overlay: Mapping) {
    for (key, value) in overlay {
        match (target.get_mut(&key), value) {
            (Some(Value::Mapping(existing_map)), Value::Mapping(overlay_map)) => {
                deep_merge_mapping(existing_map, overlay_map);
            }
            (_, val) => {
                target.insert(key, val);
            }
        }
    }
}

fn is_match_rule(val: &Value) -> bool {
    val.as_str()
        .map(|s| {
            let upper = s.trim().to_ascii_uppercase();
            upper == "MATCH" || upper.starts_with("MATCH,")
        })
        .unwrap_or(false)
}

fn clean_string_list(items: &[String]) -> Vec<String> {
    items
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .collect()
}

fn append_unique_strings(seq: &mut Vec<Value>, items: &[String]) {
    for item in items {
        let exists = seq.iter().any(|v| v.as_str() == Some(item.as_str()));
        if !exists {
            seq.push(Value::String(item.clone()));
        }
    }
}

fn apply_config_overrides(root: &mut Mapping, overrides: &ConfigOverrides) -> AppResult<()> {
    if let Some(ref custom_yaml) = overrides.custom_yaml {
        if !custom_yaml.trim().is_empty() {
            let parsed: Value = serde_yaml_ng::from_str(custom_yaml)?;
            match parsed {
                Value::Mapping(overlay) => deep_merge_mapping(root, overlay),
                _ => {
                    return Err(AppError::InvalidInput(
                        "customYaml override must be a YAML mapping".to_string(),
                    ));
                }
            }
        }
    }

    if let Some(ref stack) = overrides.tun_stack {
        let trimmed = stack.trim();
        if !trimmed.is_empty() {
            let tun = ensure_submap(root, "tun");
            tun.insert(k("stack"), Value::String(trimmed.to_string()));
        }
    }

    if let Some(b) = overrides.unified_delay {
        root.insert(k("unified-delay"), Value::Bool(b));
    }

    if let Some(b) = overrides.tcp_concurrent {
        root.insert(k("tcp-concurrent"), Value::Bool(b));
    }

    if let Some(ref mode) = overrides.find_process_mode {
        let trimmed = mode.trim();
        if !trimmed.is_empty() {
            root.insert(k("find-process-mode"), Value::String(trimmed.to_string()));
        }
    }

    if let Some(ref fp) = overrides.global_client_fingerprint {
        let trimmed = fp.trim();
        if !trimmed.is_empty() {
            root.insert(
                k("global-client-fingerprint"),
                Value::String(trimmed.to_string()),
            );
        }
    }

    if let Some(enabled) = overrides.sniffer_enabled {
        let sniffer = ensure_submap(root, "sniffer");
        sniffer.insert(k("enable"), Value::Bool(enabled));
        if enabled && !sniffer.contains_key(&k("sniff")) {
            let mut sniff_map = Mapping::new();

            let mut http_map = Mapping::new();
            http_map.insert(
                k("ports"),
                Value::Sequence(vec![
                    Value::Number(80.into()),
                    Value::String("8080-8880".to_string()),
                ]),
            );
            http_map.insert(k("override-destination"), Value::Bool(true));
            sniff_map.insert(k("HTTP"), Value::Mapping(http_map));

            let mut tls_map = Mapping::new();
            tls_map.insert(
                k("ports"),
                Value::Sequence(vec![
                    Value::Number(443.into()),
                    Value::Number(8443.into()),
                ]),
            );
            sniff_map.insert(k("TLS"), Value::Mapping(tls_map));

            let mut quic_map = Mapping::new();
            quic_map.insert(
                k("ports"),
                Value::Sequence(vec![
                    Value::Number(443.into()),
                    Value::Number(8443.into()),
                ]),
            );
            sniff_map.insert(k("QUIC"), Value::Mapping(quic_map));

            sniffer.insert(k("sniff"), Value::Mapping(sniff_map));
        }
    }

    if let Some(ref mode) = overrides.dns_enhanced_mode {
        let trimmed = mode.trim();
        if !trimmed.is_empty() {
            let dns = ensure_submap(root, "dns");
            dns.insert(k("enhanced-mode"), Value::String(trimmed.to_string()));
        }
    }

    let nameservers = clean_string_list(&overrides.dns_nameservers);
    if !nameservers.is_empty() {
        let dns = ensure_submap(root, "dns");
        dns.insert(k("enable"), Value::Bool(true));
        dns.insert(
            k("nameserver"),
            Value::Sequence(nameservers.into_iter().map(Value::String).collect()),
        );
    }

    let fallbacks = clean_string_list(&overrides.dns_fallback);
    if !fallbacks.is_empty() {
        let dns = ensure_submap(root, "dns");
        dns.insert(
            k("fallback"),
            Value::Sequence(fallbacks.into_iter().map(Value::String).collect()),
        );
    }

    let fake_ip_filters = clean_string_list(&overrides.fake_ip_filter);
    if !fake_ip_filters.is_empty() {
        let dns = ensure_submap(root, "dns");
        let key = k("fake-ip-filter");
        if !matches!(dns.get(&key), Some(Value::Sequence(_))) {
            dns.insert(key.clone(), Value::Sequence(Vec::new()));
        }
        if let Some(Value::Sequence(seq)) = dns.get_mut(&key) {
            append_unique_strings(seq, &fake_ip_filters);
        }
    }

    let skip_domains = clean_string_list(&overrides.sniffer_skip_domain);
    if !skip_domains.is_empty() {
        let sniffer = ensure_submap(root, "sniffer");
        let key = k("skip-domain");
        if !matches!(sniffer.get(&key), Some(Value::Sequence(_))) {
            sniffer.insert(key.clone(), Value::Sequence(Vec::new()));
        }
        if let Some(Value::Sequence(seq)) = sniffer.get_mut(&key) {
            append_unique_strings(seq, &skip_domains);
        }
    }

    if overrides.bypass_private_route {
        const PRIVATE_CIDRS: &[&str] = &[
            "10.0.0.0/8",
            "172.16.0.0/12",
            "192.168.0.0/16",
            "127.0.0.0/8",
            "169.254.0.0/16",
            "fc00::/7",
            "fe80::/10",
        ];
        let tun = ensure_submap(root, "tun");
        let key = k("route-exclude-address");
        if !matches!(tun.get(&key), Some(Value::Sequence(_))) {
            tun.insert(key.clone(), Value::Sequence(Vec::new()));
        }
        let Some(Value::Sequence(seq)) = tun.get_mut(&key) else {
            unreachable!();
        };
        for cidr in PRIVATE_CIDRS {
            let exists = seq.iter().any(|v| v.as_str() == Some(*cidr));
            if !exists {
                seq.push(Value::String((*cidr).to_string()));
            }
        }
    }

    let prepend: Vec<Value> = overrides
        .prepend_rules
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .map(|s| Value::String(s.to_string()))
        .collect();
    let append: Vec<Value> = overrides
        .append_rules
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .map(|s| Value::String(s.to_string()))
        .collect();

    if !prepend.is_empty() || !append.is_empty() {
        let rules_key = k("rules");
        if !matches!(root.get(&rules_key), Some(Value::Sequence(_))) {
            root.insert(rules_key.clone(), Value::Sequence(Vec::new()));
        }
        let Some(Value::Sequence(seq)) = root.get_mut(&rules_key) else {
            unreachable!();
        };

        if !prepend.is_empty() {
            seq.splice(0..0, prepend);
        }

        if !append.is_empty() {
            if seq.last().is_some_and(is_match_rule) {
                let idx = seq.len() - 1;
                seq.splice(idx..idx, append);
            } else {
                seq.extend(append);
            }
        }
    }

    Ok(())
}

pub fn parse_controller_addr(raw: &str) -> (String, u16) {
    let trimmed = raw.trim();
    if let Some((host_part, port_part)) = trimmed.rsplit_once(':') {
        if let Ok(port) = port_part.parse::<u16>() {
            if port > 0 {
                let host = host_part.trim_matches(|c| c == '[' || c == ']');
                let normalized_host = match host {
                    "" | "0.0.0.0" | "::" => "127.0.0.1",
                    other => other,
                };
                return (normalized_host.to_string(), port);
            }
        }
    }
    ("127.0.0.1".to_string(), 9090)
}

pub fn count_compiled_entities(yaml: &str) -> (usize, usize, usize) {
    let Ok(doc) = serde_yaml_ng::from_str::<Value>(yaml) else {
        return (0, 0, 0);
    };
    let seq_len = |key: &str| -> usize {
        doc.get(key)
            .and_then(|v| v.as_sequence())
            .map(|s| s.len())
            .unwrap_or(0)
    };
    (
        seq_len("rules"),
        seq_len("proxies"),
        seq_len("proxy-groups"),
    )
}

pub fn controller_base_url(controller: &ControllerConfig) -> String {
    let trimmed = controller.host.trim();
    let stripped = trimmed.trim_start_matches('[').trim_end_matches(']');
    let normalized = match stripped {
        "" | "0.0.0.0" | "::" => "127.0.0.1",
        other => other,
    };
    let formatted_host = if normalized.contains(':') {
        format!("[{}]", normalized)
    } else {
        normalized.to_string()
    };
    format!("http://{}:{}", formatted_host, controller.port)
}

fn extract_port(root: &Mapping, key: &str) -> Option<u16> {
    root.get(&k(key))
        .and_then(|v| v.as_u64())
        .and_then(|n| u16::try_from(n).ok())
        .filter(|&p| p > 0)
}

pub fn compile_profile(raw_yaml: &str, settings: &AppSettings) -> AppResult<CompiledProfile> {
    let mut doc: Value = serde_yaml_ng::from_str(raw_yaml)?;
    let root = doc
        .as_mapping_mut()
        .ok_or_else(|| AppError::Profile("Profile YAML root must be a mapping".to_string()))?;

    if settings.fill_compatible_defaults {
        apply_compat_defaults(root);
    }

    apply_geo_source(root, &settings.geo_source);
    apply_config_overrides(root, &settings.config_overrides)?;

    // Always ensure external-controller is present and non-zero port even when fill_compatible_defaults is false
    let ec_key = k("external-controller");
    let ec_needs_default = match root.get(&ec_key) {
        None | Some(Value::Null) => true,
        Some(Value::String(s)) => {
            let trimmed = s.trim();
            trimmed.is_empty()
                || trimmed
                    .rsplit_once(':')
                    .and_then(|(_, p)| p.parse::<u16>().ok())
                    == Some(0)
        }
        _ => true,
    };
    if ec_needs_default {
        root.insert(ec_key, Value::String("127.0.0.1:9090".to_string()));
    }

    match settings.tun_enabled {
        Some(true) => {
            let tun = ensure_submap(root, "tun");
            apply_tun_defaults(tun);
            tun.insert(k("enable"), Value::Bool(true));
        }
        Some(false) => {
            let tun = ensure_submap(root, "tun");
            tun.insert(k("enable"), Value::Bool(false));
        }
        None => {}
    }

    let (host, port) = root
        .get(&k("external-controller"))
        .and_then(|v| v.as_str())
        .map(parse_controller_addr)
        .unwrap_or_else(|| ("127.0.0.1".to_string(), 9090));

    let secret = root
        .get(&k("secret"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    let proxy_port = extract_port(root, "mixed-port")
        .or_else(|| extract_port(root, "port"))
        .or_else(|| extract_port(root, "socks-port"))
        .unwrap_or(7890);

    let tun_enabled = root
        .get(&k("tun"))
        .and_then(|v| v.as_mapping())
        .and_then(|m| m.get(&k("enable")))
        .and_then(|v| v.as_bool())
        .unwrap_or(false);

    if tun_enabled {
        let dns = ensure_submap(root, "dns");
        dns.insert(k("enable"), Value::Bool(true));
        let ns_key = k("nameserver");
        let ns_empty = match dns.get(&ns_key) {
            None | Some(Value::Null) => true,
            Some(Value::Sequence(seq)) => seq.is_empty(),
            _ => false,
        };
        if ns_empty {
            dns.insert(
                ns_key,
                Value::Sequence(vec![
                    Value::String("223.5.5.5".to_string()),
                    Value::String("119.29.29.29".to_string()),
                ]),
            );
        }
    }

    let yaml = serde_yaml_ng::to_string(&doc)?;

    Ok(CompiledProfile {
        yaml,
        controller: ControllerConfig {
            host,
            port,
            secret,
            source: ControllerSource::Profile,
        },
        proxy_port,
        tun_enabled,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn injects_missing_compat_defaults_without_clobbering() {
        let raw = r#"
mixed-port: 7899
mode: global
proxies:
  - name: hk1
    type: direct
"#;
        let settings = AppSettings::default();
        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert_eq!(parsed["mixed-port"].as_u64(), Some(7899));
        assert_eq!(parsed["mode"].as_str(), Some("global"));
        assert_eq!(parsed["allow-lan"].as_bool(), Some(false));
        assert_eq!(parsed["dns"]["enable"].as_bool(), Some(true));
        assert_eq!(parsed["dns"]["enhanced-mode"].as_str(), Some("fake-ip"));
        assert_eq!(parsed["profile"]["store-selected"].as_bool(), Some(true));
        assert_eq!(parsed["proxy-groups"][0]["name"].as_str(), Some("Proxy"));
        assert_eq!(parsed["proxy-groups"][0]["proxies"][0].as_str(), Some("hk1"));
        assert_eq!(parsed["rules"][0].as_str(), Some("MATCH,Proxy"));
        assert_eq!(compiled.proxy_port, 7899);
        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 9090);
    }

    #[test]
    fn applies_geo_presets_and_extracts_controller() {
        let raw = r#"
external-controller: 0.0.0.0:9095
secret: my-secret
socks-port: 1080
tun:
  enable: true
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.geo_source.preset = "loyalsoldier".to_string();

        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 9095);
        assert_eq!(compiled.controller.secret, "my-secret");
        assert_eq!(compiled.proxy_port, 1080);
        assert!(compiled.tun_enabled);
        assert!(parsed["geox-url"]["geoip"]
            .as_str()
            .unwrap()
            .contains("Loyalsoldier"));
        assert_eq!(
            parsed["geox-url"]["asn"].as_str(),
            Some("https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb")
        );
    }

    #[test]
    fn parses_ipv6_controller_and_builds_base_url() {
        let raw = r#"
external-controller: "[::1]:9090"
"#;
        let settings = AppSettings::default();
        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        assert_eq!(compiled.controller.host, "::1");
        assert_eq!(compiled.controller.port, 9090);
        assert_eq!(
            controller_base_url(&compiled.controller),
            "http://[::1]:9090"
        );

        let wildcard = ControllerConfig {
            host: "[::]".to_string(),
            port: 9090,
            secret: String::new(),
            source: ControllerSource::Managed,
        };
        assert_eq!(controller_base_url(&wildcard), "http://127.0.0.1:9090");

        let zero = ControllerConfig {
            host: "0.0.0.0".to_string(),
            port: 9091,
            secret: String::new(),
            source: ControllerSource::Managed,
        };
        assert_eq!(controller_base_url(&zero), "http://127.0.0.1:9091");

        let empty = ControllerConfig {
            host: "".to_string(),
            port: 9092,
            secret: String::new(),
            source: ControllerSource::Managed,
        };
        assert_eq!(controller_base_url(&empty), "http://127.0.0.1:9092");
    }

    #[test]
    fn tun_enabled_true_forces_tun_and_dns() {
        let raw = r#"
dns:
  enable: false
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.tun_enabled = Some(true);

        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert!(compiled.tun_enabled);
        assert_eq!(parsed["tun"]["enable"].as_bool(), Some(true));
        assert_eq!(parsed["tun"]["stack"].as_str(), Some("mixed"));
        assert_eq!(parsed["dns"]["enable"].as_bool(), Some(true));
        assert_eq!(
            parsed["dns"]["nameserver"][0].as_str(),
            Some("223.5.5.5")
        );
        assert_eq!(
            parsed["dns"]["nameserver"][1].as_str(),
            Some("119.29.29.29")
        );
    }

    #[test]
    fn tun_enabled_false_forces_tun_disabled() {
        let raw = r#"
tun:
  enable: true
  stack: system
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.tun_enabled = Some(false);

        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert!(!compiled.tun_enabled);
        assert_eq!(parsed["tun"]["enable"].as_bool(), Some(false));
        assert_eq!(parsed["tun"]["stack"].as_str(), Some("system"));
    }

    #[test]
    fn applies_config_overrides_rules_tun_stack_and_custom_yaml() {
        let raw = r#"
mixed-port: 7890
dns:
  enable: true
  enhanced-mode: fake-ip
  nameserver:
    - 1.1.1.1
rules:
  - DOMAIN-SUFFIX,example.com,Proxy
  - MATCH,Proxy
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.config_overrides = ConfigOverrides {
            prepend_rules: vec![
                "  DOMAIN,first.local,DIRECT  ".to_string(),
                "   ".to_string(),
            ],
            append_rules: vec![
                "DOMAIN,before-match.local,REJECT".to_string(),
                "IP-CIDR,10.0.0.0/8,DIRECT".to_string(),
            ],
            tun_stack: Some("gvisor".to_string()),
            custom_yaml: Some(
                r#"
mixed-port: 7895
dns:
  ipv6: false
  nameserver:
    - 8.8.8.8
tun:
  stack: system
  mtu: 1500
"#
                .to_string(),
            ),
            ..ConfigOverrides::default()
        };

        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert_eq!(compiled.proxy_port, 7895);
        assert_eq!(parsed["mixed-port"].as_u64(), Some(7895));
        // Deep merge keeps existing dns keys and merges/replaces new ones
        assert_eq!(parsed["dns"]["enable"].as_bool(), Some(true));
        assert_eq!(parsed["dns"]["enhanced-mode"].as_str(), Some("fake-ip"));
        assert_eq!(parsed["dns"]["ipv6"].as_bool(), Some(false));
        assert_eq!(parsed["dns"]["nameserver"].as_sequence().unwrap().len(), 1);
        assert_eq!(parsed["dns"]["nameserver"][0].as_str(), Some("8.8.8.8"));
        // tun_stack overrides custom_yaml's tun.stack while keeping tun.mtu from custom_yaml
        assert_eq!(parsed["tun"]["stack"].as_str(), Some("gvisor"));
        assert_eq!(parsed["tun"]["mtu"].as_u64(), Some(1500));

        let rules: Vec<&str> = parsed["rules"]
            .as_sequence()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect();
        assert_eq!(
            rules,
            vec![
                "DOMAIN,first.local,DIRECT",
                "DOMAIN-SUFFIX,example.com,Proxy",
                "DOMAIN,before-match.local,REJECT",
                "IP-CIDR,10.0.0.0/8,DIRECT",
                "MATCH,Proxy",
            ]
        );
    }

    #[test]
    fn append_rules_without_match_appends_to_end() {
        let raw = r#"
rules:
  - DOMAIN,a.com,Proxy
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.config_overrides.append_rules = vec!["DOMAIN,b.com,DIRECT".to_string()];

        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        let rules: Vec<&str> = parsed["rules"]
            .as_sequence()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect();
        assert_eq!(rules, vec!["DOMAIN,a.com,Proxy", "DOMAIN,b.com,DIRECT"]);
    }

    #[test]
    fn invalid_custom_yaml_returns_error() {
        let raw = "mixed-port: 7890\n";

        let mut bad_syntax = AppSettings::default();
        bad_syntax.config_overrides.custom_yaml = Some("foo: [unclosed".to_string());
        assert!(compile_profile(raw, &bad_syntax).is_err());

        let mut non_mapping = AppSettings::default();
        non_mapping.config_overrides.custom_yaml = Some("- item1\n- item2\n".to_string());
        assert!(compile_profile(raw, &non_mapping).is_err());
    }

    #[test]
    fn bypass_private_route_and_advanced_overrides_apply_cleanly() {
        let raw = r#"
mixed-port: 7890
tun:
  route-exclude-address:
    - 192.168.0.0/16
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.config_overrides.bypass_private_route = true;
        settings.config_overrides.unified_delay = Some(true);
        settings.config_overrides.tcp_concurrent = Some(true);
        settings.config_overrides.find_process_mode = Some("strict".to_string());
        settings.config_overrides.global_client_fingerprint = Some("chrome".to_string());
        settings.config_overrides.sniffer_enabled = Some(true);
        settings.config_overrides.dns_enhanced_mode = Some("redir-host".to_string());

        let compiled = compile_profile(raw, &settings).expect("compile should succeed");
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        let excludes: Vec<&str> = parsed["tun"]["route-exclude-address"]
            .as_sequence()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect();
        assert_eq!(
            excludes,
            vec![
                "192.168.0.0/16",
                "10.0.0.0/8",
                "172.16.0.0/12",
                "127.0.0.0/8",
                "169.254.0.0/16",
                "fc00::/7",
                "fe80::/10",
            ]
        );
        assert_eq!(parsed["unified-delay"].as_bool(), Some(true));
        assert_eq!(parsed["tcp-concurrent"].as_bool(), Some(true));
        assert_eq!(parsed["find-process-mode"].as_str(), Some("strict"));
        assert_eq!(parsed["global-client-fingerprint"].as_str(), Some("chrome"));
        assert_eq!(parsed["sniffer"]["enable"].as_bool(), Some(true));
        assert!(parsed["sniffer"]["sniff"]["HTTP"].is_mapping());
        assert_eq!(parsed["dns"]["enhanced-mode"].as_str(), Some("redir-host"));
        assert_eq!(parsed["external-controller"].as_str(), Some("127.0.0.1:9090"));
    }

    #[test]
    fn rejects_zero_controller_port_and_counts_entities() {
        assert_eq!(parse_controller_addr("127.0.0.1:0"), ("127.0.0.1".to_string(), 9090));
        assert_eq!(parse_controller_addr("0.0.0.0:0"), ("127.0.0.1".to_string(), 9090));

        let raw = r#"
external-controller: 127.0.0.1:0
proxies:
  - name: p1
    type: direct
  - name: p2
    type: direct
proxy-groups:
  - name: Proxy
    type: select
    proxies: [p1, p2]
rules:
  - DOMAIN,a.com,Proxy
  - MATCH,Proxy
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        let compiled = compile_profile(raw, &settings).unwrap();
        assert_eq!(compiled.controller.port, 9090);
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        assert_eq!(parsed["external-controller"].as_str(), Some("127.0.0.1:9090"));
        assert_eq!(count_compiled_entities(&compiled.yaml), (2, 2, 1));
    }

    #[test]
    fn custom_and_unknown_geo_presets_behave_correctly() {
        let raw = "mixed-port: 7890\n";

        let mut custom_settings = AppSettings::default();
        custom_settings.fill_compatible_defaults = false;
        custom_settings.geo_source = GeoSourceConfig {
            preset: "custom".to_string(),
            geoip_url: Some("https://mirror.example/geoip.dat".to_string()),
            geosite_url: Some("  ".to_string()),
            mmdb_url: Some("https://mirror.example/country.mmdb".to_string()),
            asn_url: None,
        };
        let compiled_custom = compile_profile(raw, &custom_settings).unwrap();
        let parsed_custom: Value = serde_yaml_ng::from_str(&compiled_custom.yaml).unwrap();
        assert_eq!(
            parsed_custom["geox-url"]["geoip"].as_str(),
            Some("https://mirror.example/geoip.dat")
        );
        assert_eq!(
            parsed_custom["geox-url"]["mmdb"].as_str(),
            Some("https://mirror.example/country.mmdb")
        );
        assert!(parsed_custom["geox-url"]["geosite"].is_null());
        assert!(parsed_custom["geox-url"]["asn"].is_null());

        let mut unknown_settings = AppSettings::default();
        unknown_settings.fill_compatible_defaults = false;
        unknown_settings.geo_source.preset = "unknown".to_string();
        let compiled_unknown = compile_profile(raw, &unknown_settings).unwrap();
        let parsed_unknown: Value = serde_yaml_ng::from_str(&compiled_unknown.yaml).unwrap();
        assert!(parsed_unknown["geox-url"].is_null());
    }

    #[test]
    fn non_mapping_yaml_root_returns_error() {
        let settings = AppSettings::default();
        assert!(compile_profile("- item\n", &settings).is_err());
        assert!(compile_profile("hello\n", &settings).is_err());
    }

    #[test]
    fn missing_external_controller_injects_default_even_without_compat_defaults() {
        let raw = "mixed-port: 7891\nmode: direct\n";
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;

        let compiled = compile_profile(raw, &settings).unwrap();
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        assert_eq!(parsed["external-controller"].as_str(), Some("127.0.0.1:9090"));
        assert_eq!(compiled.controller.host, "127.0.0.1");
        assert_eq!(compiled.controller.port, 9090);
        // Other compat defaults are NOT injected when fill_compatible_defaults = false
        assert!(parsed["proxy-groups"].is_null());
    }

    #[test]
    fn bypass_private_route_deduplicates_existing_cidrs() {
        let raw = r#"
tun:
  route-exclude-address:
    - 10.0.0.0/8
    - 192.168.0.0/16
    - fc00::/7
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.config_overrides.bypass_private_route = true;

        let compiled = compile_profile(raw, &settings).unwrap();
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();
        let excludes: Vec<&str> = parsed["tun"]["route-exclude-address"]
            .as_sequence()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect();

        assert_eq!(excludes.len(), 7);
        assert_eq!(
            excludes.iter().filter(|&&c| c == "10.0.0.0/8").count(),
            1
        );
        assert_eq!(
            excludes.iter().filter(|&&c| c == "192.168.0.0/16").count(),
            1
        );
        assert_eq!(
            excludes.iter().filter(|&&c| c == "fc00::/7").count(),
            1
        );
    }

    #[test]
    fn sniffer_enabled_creates_default_sniff_protocols() {
        let raw = "mixed-port: 7890\n";
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.config_overrides.sniffer_enabled = Some(true);

        let compiled = compile_profile(raw, &settings).unwrap();
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert_eq!(parsed["sniffer"]["enable"].as_bool(), Some(true));
        assert_eq!(
            parsed["sniffer"]["sniff"]["HTTP"]["override-destination"].as_bool(),
            Some(true)
        );
        assert!(parsed["sniffer"]["sniff"]["HTTP"]["ports"].is_sequence());
        assert!(parsed["sniffer"]["sniff"]["TLS"]["ports"].is_sequence());
        assert!(parsed["sniffer"]["sniff"]["QUIC"]["ports"].is_sequence());
    }

    #[test]
    fn structured_dns_and_sniffer_overrides_merge_cleanly() {
        let raw = r#"
mixed-port: 7890
dns:
  enable: false
  fake-ip-filter:
    - "*.lan"
sniffer:
  enable: true
  skip-domain:
    - "Mijia Cloud"
"#;
        let mut settings = AppSettings::default();
        settings.fill_compatible_defaults = false;
        settings.config_overrides.dns_nameservers =
            vec![" 223.5.5.5 ".to_string(), "".to_string(), "119.29.29.29".to_string()];
        settings.config_overrides.dns_fallback = vec!["https://1.1.1.1/dns-query".to_string()];
        settings.config_overrides.fake_ip_filter =
            vec!["*.lan".to_string(), "+.stun.*.*".to_string()];
        settings.config_overrides.sniffer_skip_domain =
            vec!["Mijia Cloud".to_string(), "+.apple.com".to_string()];

        let compiled = compile_profile(raw, &settings).unwrap();
        let parsed: Value = serde_yaml_ng::from_str(&compiled.yaml).unwrap();

        assert_eq!(parsed["dns"]["enable"].as_bool(), Some(true));
        assert_eq!(parsed["dns"]["nameserver"][0].as_str(), Some("223.5.5.5"));
        assert_eq!(parsed["dns"]["nameserver"][1].as_str(), Some("119.29.29.29"));
        assert_eq!(
            parsed["dns"]["fallback"][0].as_str(),
            Some("https://1.1.1.1/dns-query")
        );
        let filters: Vec<&str> = parsed["dns"]["fake-ip-filter"]
            .as_sequence()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect();
        assert_eq!(filters, vec!["*.lan", "+.stun.*.*"]);

        let skips: Vec<&str> = parsed["sniffer"]["skip-domain"]
            .as_sequence()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap())
            .collect();
        assert_eq!(skips, vec!["Mijia Cloud", "+.apple.com"]);
    }
}
