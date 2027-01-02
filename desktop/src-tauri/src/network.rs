use chrono::Utc;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::path::Path;
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};

use crate::backup::sha256_hex;
use crate::core::compiler::{controller_base_url, controller_http_client};
use crate::error::AppResult;
use crate::settings;
use crate::state::{AppPaths, AppState, CoreRunState, NetworkSwitchRule};

pub const MAX_NETWORK_BUCKETS: usize = 16;
pub const MAX_NODES_PER_BUCKET: usize = 300;
pub const MAX_SAMPLES_PER_NODE: usize = 20;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct NetworkEnvironment {
    pub fingerprint: String,
    pub transport: String,
    pub interface_name: Option<String>,
    pub local_ip: Option<String>,
    pub subnet_cidr: Option<String>,
    pub gateway: Option<String>,
    pub ssid: Option<String>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ProbeSample {
    pub ts_ms: i64,
    pub delay_ms: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct NodeHealthSummary {
    pub samples: usize,
    pub success_count: usize,
    pub success_rate: u8,
    pub p50_ms: Option<u32>,
    pub p95_ms: Option<u32>,
    pub jitter_ms: Option<u32>,
    pub grade: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NodeHealthSnapshot {
    pub fingerprint: String,
    pub environment: NetworkEnvironment,
    pub nodes: HashMap<String, NodeHealthSummary>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PersistedBucket {
    updated_ms: i64,
    nodes: BTreeMap<String, Vec<ProbeSample>>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PersistedHealthStore {
    version: u32,
    buckets: BTreeMap<String, PersistedBucket>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SwitchAction {
    pub target_kind: String,
    pub target_name: String,
    pub choice: String,
    pub rule_id: Option<String>,
}

// ---------------------------------------------------------------------------
// Physical Network Detection & Desensitized Fingerprint
// ---------------------------------------------------------------------------

fn is_virtual_or_tunnel_iface(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    [
        "lo",
        "calibox",
        "tun",
        "tap",
        "utun",
        "wg",
        "tailscale",
        "docker",
        "veth",
        "virbr",
        "br-",
        "zt",
        "vmnet",
        "vboxnet",
    ]
    .iter()
    .any(|prefix| lower == *prefix || lower.starts_with(prefix))
}

fn ipv4_to_24_cidr(ip: Ipv4Addr) -> String {
    let o = ip.octets();
    format!("{}.{}.{}.0/24", o[0], o[1], o[2])
}

fn probe_outbound_local_ipv4(target: Ipv4Addr) -> Option<Ipv4Addr> {
    let sock = UdpSocket::bind("0.0.0.0:0").ok()?;
    sock.connect(SocketAddr::from((target, 80))).ok()?;
    match sock.local_addr().ok()?.ip() {
        IpAddr::V4(ip) if !ip.is_loopback() && !ip.is_unspecified() => Some(ip),
        _ => None,
    }
}

#[cfg(target_os = "linux")]
fn parse_linux_proc_route_ipv4(hex_host_order: &str) -> Option<Ipv4Addr> {
    let raw = u32::from_str_radix(hex_host_order, 16).ok()?;
    Some(Ipv4Addr::from(raw.to_ne_bytes()))
}

#[cfg(target_os = "linux")]
fn detect_linux_default_route() -> Option<(String, Option<Ipv4Addr>)> {
    let content = std::fs::read_to_string("/proc/net/route").ok()?;
    let mut best: Option<(u32, String, Option<Ipv4Addr>)> = None;
    for line in content.lines().skip(1) {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 8 {
            continue;
        }
        let iface = cols[0];
        if is_virtual_or_tunnel_iface(iface) {
            continue;
        }
        let Ok(dest) = u32::from_str_radix(cols[1], 16) else {
            continue;
        };
        let Ok(gw_raw) = u32::from_str_radix(cols[2], 16) else {
            continue;
        };
        let flags = u32::from_str_radix(cols[3], 16).unwrap_or(0);
        let metric = cols[6].parse::<u32>().unwrap_or(0);
        let mask = u32::from_str_radix(cols[7], 16).unwrap_or(u32::MAX);
        // RTF_UP = 0x1; default route has dest == 0 && mask == 0
        if (flags & 0x1) == 0 || dest != 0 || mask != 0 {
            continue;
        }
        let gw = if gw_raw != 0 {
            parse_linux_proc_route_ipv4(cols[2])
        } else {
            None
        };
        if best.as_ref().map(|b| metric < b.0).unwrap_or(true) {
            best = Some((metric, iface.to_string(), gw));
        }
    }
    best.map(|(_, iface, gw)| (iface, gw))
}

#[cfg(target_os = "linux")]
fn lookup_arp_mac_for_gateway(iface: &str, gw: Ipv4Addr) -> Option<String> {
    let arp = std::fs::read_to_string("/proc/net/arp").ok()?;
    let gw_str = gw.to_string();
    for line in arp.lines().skip(1) {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() >= 6 && cols[0] == gw_str && cols[5] == iface {
            let mac = cols[3].to_ascii_lowercase();
            if mac != "00:00:00:00:00:00" && mac.contains(':') {
                return Some(mac);
            }
        }
    }
    None
}

#[cfg(target_os = "linux")]
fn detect_linux_iface_transport(iface: &str) -> &'static str {
    let sys = Path::new("/sys/class/net").join(iface);
    if sys.join("wireless").exists() || sys.join("phy80211").exists() {
        return "wifi";
    }
    let lower = iface.to_ascii_lowercase();
    if lower.starts_with("wl") {
        "wifi"
    } else if lower.starts_with("ww") || lower.starts_with("rmnet") || lower.starts_with("ccmni") {
        "cellular"
    } else if lower.starts_with("en") || lower.starts_with("eth") {
        "ethernet"
    } else {
        "other"
    }
}

pub fn build_desensitized_fingerprint(
    transport: &str,
    subnet_cidr: Option<&str>,
    gateway: Option<&str>,
    hw_hint: Option<&str>,
    iface: Option<&str>,
) -> String {
    if transport == "offline" {
        return "offline".to_string();
    }
    let seed = format!(
        "calibox-net-fp-v1|{transport}|{}|{}|{}|{}",
        subnet_cidr.unwrap_or(""),
        gateway.unwrap_or(""),
        hw_hint.unwrap_or(""),
        if transport == "cellular" {
            iface.unwrap_or("")
        } else {
            ""
        }
    );
    let digest = sha256_hex(seed.as_bytes());
    let prefix = match transport {
        "wifi" => "wifi",
        "ethernet" => "eth",
        "cellular" => "cell",
        _ => "net",
    };
    format!("{prefix}:{}", &digest[..10])
}

/// Transport, name, address and gateway of the best physical adapter. A TUN is not one of them.
#[cfg(windows)]
fn detect_windows_adapter() -> Option<(&'static str, String, Ipv4Addr, Ipv4Addr)> {
    use windows_sys::Win32::NetworkManagement::IpHelper::{
        GetAdaptersAddresses, GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST,
        GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST, IF_TYPE_ETHERNET_CSMACD,
        IF_TYPE_IEEE80211, IF_TYPE_WWANPP, IF_TYPE_WWANPP2, IP_ADAPTER_ADDRESSES_LH,
    };
    use windows_sys::Win32::NetworkManagement::Ndis::IfOperStatusUp;
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN, SOCKET_ADDRESS};

    // SAFETY: Windows gives a valid socket address, whose family tells its type.
    unsafe fn ipv4(address: &SOCKET_ADDRESS) -> Option<Ipv4Addr> {
        let raw = address.lpSockaddr;
        if raw.is_null() || (*raw).sa_family != AF_INET {
            return None;
        }
        let v4 = (*raw.cast::<SOCKADDR_IN>()).sin_addr.S_un.S_addr;
        Some(Ipv4Addr::from(v4.to_ne_bytes())).filter(|ip| !ip.is_unspecified())
    }

    let flags = GAA_FLAG_INCLUDE_GATEWAYS
        | GAA_FLAG_SKIP_ANYCAST
        | GAA_FLAG_SKIP_MULTICAST
        | GAA_FLAG_SKIP_DNS_SERVER;
    let mut size = 32 * 1024u32;
    let mut buffer: Vec<u64> = Vec::new();
    let mut result = u32::MAX;
    for _ in 0..3 {
        buffer = vec![0; (size as usize).div_ceil(8)];
        // SAFETY: the buffer is aligned and has at least `size` bytes.
        result = unsafe {
            GetAdaptersAddresses(
                AF_INET as u32,
                flags,
                std::ptr::null(),
                buffer.as_mut_ptr().cast(),
                &mut size,
            )
        };
        if result != 111 {
            break;
        }
    }
    if result != 0 {
        return None;
    }

    let mut best: Option<(u32, (&'static str, String, Ipv4Addr, Ipv4Addr))> = None;
    let mut next = buffer.as_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
    // SAFETY: the call succeeded, so all pointers of the list are null or point into the buffer.
    unsafe {
        while let Some(adapter) = next.as_ref() {
            next = adapter.Next;
            let transport = match adapter.IfType {
                IF_TYPE_IEEE80211 => "wifi",
                IF_TYPE_ETHERNET_CSMACD => "ethernet",
                IF_TYPE_WWANPP | IF_TYPE_WWANPP2 => "cellular",
                _ => continue,
            };
            if adapter.OperStatus != IfOperStatusUp {
                continue;
            }
            let ip = adapter
                .FirstUnicastAddress
                .as_ref()
                .and_then(|a| ipv4(&a.Address));
            let gateway = adapter
                .FirstGatewayAddress
                .as_ref()
                .and_then(|a| ipv4(&a.Address));
            let (Some(ip), Some(gateway)) = (ip, gateway) else {
                continue;
            };
            if best.as_ref().is_some_and(|(m, _)| *m <= adapter.Ipv4Metric) {
                continue;
            }
            let mut name = Vec::new();
            let mut c = adapter.FriendlyName;
            while !c.is_null() && *c != 0 {
                name.push(*c);
                c = c.add(1);
            }
            let name = String::from_utf16_lossy(&name);
            best = Some((adapter.Ipv4Metric, (transport, name, ip, gateway)));
        }
    }
    best.map(|(_, adapter)| adapter)
}

pub fn detect_network_environment() -> NetworkEnvironment {
    #[cfg(windows)]
    if let Some((transport, name, ip, gateway)) = detect_windows_adapter() {
        let subnet = ipv4_to_24_cidr(ip);
        let gateway = gateway.to_string();
        return NetworkEnvironment {
            fingerprint: build_desensitized_fingerprint(
                transport,
                Some(&subnet),
                Some(&gateway),
                None,
                Some(&name),
            ),
            transport: transport.to_string(),
            interface_name: Some(name),
            local_ip: Some(ip.to_string()),
            subnet_cidr: Some(subnet),
            gateway: Some(gateway),
            ssid: None,
        };
    }

    #[cfg(target_os = "linux")]
    {
        if let Some((iface, gw)) = detect_linux_default_route() {
            let transport = detect_linux_iface_transport(&iface).to_string();
            let probe_target = gw.unwrap_or(Ipv4Addr::new(1, 1, 1, 1));
            let local_v4 = probe_outbound_local_ipv4(probe_target);
            let subnet = local_v4.or(gw).map(ipv4_to_24_cidr);
            let gw_mac = gw.and_then(|g| lookup_arp_mac_for_gateway(&iface, g));
            let gw_str = gw.map(|g| g.to_string());
            let fp = build_desensitized_fingerprint(
                &transport,
                subnet.as_deref(),
                gw_str.as_deref(),
                gw_mac.as_deref(),
                Some(&iface),
            );
            return NetworkEnvironment {
                fingerprint: fp,
                transport,
                interface_name: Some(iface),
                local_ip: local_v4.map(|ip| ip.to_string()),
                subnet_cidr: subnet,
                gateway: gw_str,
                ssid: None,
            };
        }
    }

    if let Some(local_v4) = probe_outbound_local_ipv4(Ipv4Addr::new(1, 1, 1, 1)) {
        // Avoid classifying TUN fake addresses (198.18.0.0/15 or 172.19.0.x) as physical LAN
        let oct = local_v4.octets();
        if !(matches!(oct, [198, 18 | 19, ..] | [172, 19, 0, _])) {
            let subnet = ipv4_to_24_cidr(local_v4);
            let fp = build_desensitized_fingerprint("other", Some(&subnet), None, None, None);
            return NetworkEnvironment {
                fingerprint: fp,
                transport: "other".to_string(),
                interface_name: None,
                local_ip: Some(local_v4.to_string()),
                subnet_cidr: Some(subnet),
                gateway: None,
                ssid: None,
            };
        }
    }

    NetworkEnvironment {
        fingerprint: "offline".to_string(),
        transport: "offline".to_string(),
        interface_name: None,
        local_ip: None,
        subnet_cidr: None,
        gateway: None,
        ssid: None,
    }
}

// ---------------------------------------------------------------------------
// Node Health Computation & Disk Persistence
// ---------------------------------------------------------------------------

pub fn compute_node_health(samples: &[ProbeSample]) -> Option<NodeHealthSummary> {
    if samples.is_empty() {
        return None;
    }
    let total = samples.len();
    let mut ok_delays: Vec<u32> = samples
        .iter()
        .filter_map(|s| (s.delay_ms > 0).then_some(s.delay_ms))
        .collect();
    let success_count = ok_delays.len();
    let success_rate = ((success_count * 100 + total / 2) / total).min(100) as u8;

    ok_delays.sort_unstable();
    let (p50_ms, p95_ms, jitter_ms) = if ok_delays.is_empty() {
        (None, None, None)
    } else {
        let p50 = percentile_sorted(&ok_delays, 50);
        let p95 = percentile_sorted(&ok_delays, 95);
        (Some(p50), Some(p95), Some(p95.saturating_sub(p50)))
    };

    let grade = if success_rate < 50 {
        "bad"
    } else if success_rate >= 85
        && jitter_ms.unwrap_or(0) <= 150
        && p50_ms.unwrap_or(u32::MAX) <= 400
    {
        "good"
    } else {
        "warn"
    };

    Some(NodeHealthSummary {
        samples: total,
        success_count,
        success_rate,
        p50_ms,
        p95_ms,
        jitter_ms,
        grade: grade.to_string(),
    })
}

fn percentile_sorted(sorted: &[u32], pct: usize) -> u32 {
    if sorted.len() == 1 {
        return sorted[0];
    }
    let idx = ((sorted.len() - 1) * pct + 50) / 100;
    sorted[idx.min(sorted.len() - 1)]
}

fn health_store_file(paths: &AppPaths) -> std::path::PathBuf {
    paths.work_dir.join("node-health.json")
}

fn load_health_store_sync(paths: &AppPaths) -> PersistedHealthStore {
    let file = health_store_file(paths);
    std::fs::read_to_string(file)
        .ok()
        .and_then(|raw| serde_json::from_str::<PersistedHealthStore>(&raw).ok())
        .unwrap_or_else(|| PersistedHealthStore {
            version: 1,
            buckets: BTreeMap::new(),
        })
}

fn save_health_store_sync(paths: &AppPaths, store: &PersistedHealthStore) -> AppResult<()> {
    let bytes = serde_json::to_vec(store)?;
    settings::write_private_file_sync(&health_store_file(paths), &bytes)?;
    Ok(())
}

pub fn summarize_bucket(
    paths: &AppPaths,
    env: NetworkEnvironment,
    override_fp: Option<&str>,
) -> NodeHealthSnapshot {
    let fp = override_fp
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&env.fingerprint)
        .to_string();
    let store = load_health_store_sync(paths);
    let mut nodes = HashMap::new();
    if let Some(bucket) = store.buckets.get(&fp) {
        for (name, samples) in &bucket.nodes {
            if let Some(summary) = compute_node_health(samples) {
                nodes.insert(name.clone(), summary);
            }
        }
    }
    NodeHealthSnapshot {
        fingerprint: fp,
        environment: env,
        nodes,
    }
}

pub fn record_probes_sync(
    paths: &AppPaths,
    fingerprint: &str,
    probes: &HashMap<String, u32>,
    now_ms: i64,
) -> AppResult<HashMap<String, NodeHealthSummary>> {
    let fp = fingerprint.trim();
    if fp.is_empty() || fp == "offline" || probes.is_empty() {
        return Ok(HashMap::new());
    }
    let mut store = load_health_store_sync(paths);
    store.version = 1;
    let bucket = store.buckets.entry(fp.to_string()).or_default();
    bucket.updated_ms = now_ms;

    for (node, &delay_ms) in probes {
        let trimmed = node.trim();
        if trimmed.is_empty() {
            continue;
        }
        let entry = bucket.nodes.entry(trimmed.to_string()).or_default();
        entry.push(ProbeSample {
            ts_ms: now_ms,
            delay_ms,
        });
        if entry.len() > MAX_SAMPLES_PER_NODE {
            let drain = entry.len() - MAX_SAMPLES_PER_NODE;
            entry.drain(0..drain);
        }
    }

    if bucket.nodes.len() > MAX_NODES_PER_BUCKET {
        let excess = bucket.nodes.len() - MAX_NODES_PER_BUCKET;
        let keys_to_drop: Vec<String> = bucket.nodes.keys().take(excess).cloned().collect();
        for k in keys_to_drop {
            bucket.nodes.remove(&k);
        }
    }

    if store.buckets.len() > MAX_NETWORK_BUCKETS {
        let mut by_age: Vec<(i64, String)> = store
            .buckets
            .iter()
            .map(|(k, b)| (b.updated_ms, k.clone()))
            .collect();
        by_age.sort_unstable();
        let drop_count = store.buckets.len() - MAX_NETWORK_BUCKETS;
        for (_, key) in by_age.into_iter().take(drop_count) {
            store.buckets.remove(&key);
        }
    }

    let mut summaries = HashMap::new();
    if let Some(b) = store.buckets.get(fp) {
        for (name, samples) in &b.nodes {
            if let Some(s) = compute_node_health(samples) {
                summaries.insert(name.clone(), s);
            }
        }
    }
    save_health_store_sync(paths, &store)?;
    Ok(summaries)
}

pub fn clear_health_store_sync(paths: &AppPaths) -> AppResult<()> {
    let file = health_store_file(paths);
    if file.is_file() {
        std::fs::remove_file(file)?;
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Network-Aware Selector / Dialer Rule Matching Engine
// ---------------------------------------------------------------------------

pub fn ip_matches_cidr(ip_str: &str, cidr_str: &str) -> bool {
    let ip_trim = ip_str.trim();
    let cidr_trim = cidr_str.trim();
    if ip_trim.is_empty() || cidr_trim.is_empty() {
        return false;
    }
    let Ok(ip) = ip_trim.parse::<IpAddr>() else {
        return false;
    };
    let (net_part, prefix_part) = match cidr_trim.split_once('/') {
        Some((n, p)) => (n.trim(), Some(p.trim())),
        None => (cidr_trim, None),
    };
    let Ok(net_ip) = net_part.parse::<IpAddr>() else {
        return false;
    };
    match (ip, net_ip) {
        (IpAddr::V4(a), IpAddr::V4(b)) => {
            let prefix: u32 = match prefix_part {
                Some(p) => match p.parse::<u32>() {
                    Ok(v) if v <= 32 => v,
                    _ => return false,
                },
                None => 32,
            };
            if prefix == 0 {
                return true;
            }
            let mask = u32::MAX << (32 - prefix);
            (u32::from(a) & mask) == (u32::from(b) & mask)
        }
        (IpAddr::V6(a), IpAddr::V6(b)) => {
            let prefix: u32 = match prefix_part {
                Some(p) => match p.parse::<u32>() {
                    Ok(v) if v <= 128 => v,
                    _ => return false,
                },
                None => 128,
            };
            if prefix == 0 {
                return true;
            }
            let mask = u128::MAX << (128 - prefix);
            (u128::from(a) & mask) == (u128::from(b) & mask)
        }
        _ => false,
    }
}

pub fn rule_matches_environment(rule: &NetworkSwitchRule, env: &NetworkEnvironment) -> bool {
    if !rule.enabled || env.transport == "offline" {
        return false;
    }
    if rule.target_name.trim().is_empty() || rule.choice.trim().is_empty() {
        return false;
    }
    let t = rule.transport.trim().to_ascii_lowercase();
    let has_transport_cond = !t.is_empty() && t != "any";
    let has_cidr_cond = !rule.cidr.trim().is_empty();
    let has_gw_cond = !rule.gateway.trim().is_empty();
    let has_ssid_cond = !rule.ssid.trim().is_empty();
    let has_fp_cond = !rule.fingerprint.trim().is_empty();

    // Never match a completely blank condition rule
    if !(has_transport_cond || has_cidr_cond || has_gw_cond || has_ssid_cond || has_fp_cond) {
        return false;
    }
    if has_transport_cond && env.transport.to_ascii_lowercase() != t {
        return false;
    }
    if has_fp_cond && env.fingerprint != rule.fingerprint.trim() {
        return false;
    }
    if has_gw_cond {
        let Some(ref gw) = env.gateway else {
            return false;
        };
        if gw.trim() != rule.gateway.trim() {
            return false;
        }
    }
    if has_cidr_cond {
        let cidr = rule.cidr.trim();
        let local_ok = env
            .local_ip
            .as_deref()
            .is_some_and(|ip| ip_matches_cidr(ip, cidr));
        let gw_ok = env
            .gateway
            .as_deref()
            .is_some_and(|ip| ip_matches_cidr(ip, cidr));
        let sub_ok = env
            .subnet_cidr
            .as_deref()
            .is_some_and(|s| s.eq_ignore_ascii_case(cidr));
        if !(local_ok || gw_ok || sub_ok) {
            return false;
        }
    }
    if has_ssid_cond {
        let want = rule.ssid.trim();
        let ssid_ok = env
            .ssid
            .as_deref()
            .is_some_and(|s| s.eq_ignore_ascii_case(want));
        let iface_ok = env
            .interface_name
            .as_deref()
            .is_some_and(|s| s.eq_ignore_ascii_case(want));
        if !(ssid_ok || iface_ok) {
            return false;
        }
    }
    true
}

/// Evaluates rules in priority order (first match per `(target_kind, target_name)` wins).
/// If a previously active rule for `(target_kind, target_name)` no longer matches and no other
/// rule matches that target, emits its `fallback_choice` when non-empty.
pub fn evaluate_network_switch_actions(
    env: &NetworkEnvironment,
    rules: &[NetworkSwitchRule],
    previously_active_by_target: &mut HashMap<(String, String), (String, String)>,
) -> Vec<SwitchAction> {
    let mut actions = Vec::new();
    let mut decided_targets: HashMap<(String, String), SwitchAction> = HashMap::new();

    for rule in rules {
        if !rule.enabled {
            continue;
        }
        let kind = if rule.target_kind.trim().eq_ignore_ascii_case("dialer") {
            "dialer".to_string()
        } else {
            "group".to_string()
        };
        let target = rule.target_name.trim().to_string();
        if target.is_empty() {
            continue;
        }
        let key = (kind.clone(), target.clone());
        if decided_targets.contains_key(&key) {
            continue;
        }
        if rule_matches_environment(rule, env) {
            decided_targets.insert(
                key.clone(),
                SwitchAction {
                    target_kind: kind,
                    target_name: target,
                    choice: rule.choice.trim().to_string(),
                    rule_id: Some(rule.id.clone()),
                },
            );
            previously_active_by_target.insert(
                key,
                (rule.id.clone(), rule.fallback_choice.trim().to_string()),
            );
        }
    }

    // Keep the fallbacks while offline: a change from Wi-Fi to cellular passes through it.
    if env.transport == "offline" {
        actions.extend(decided_targets.into_values());
        return actions;
    }

    // Check targets whose previously matched rule no longer matches
    let prev_keys: Vec<(String, String)> = previously_active_by_target.keys().cloned().collect();
    for key in prev_keys {
        if !decided_targets.contains_key(&key) {
            if let Some((_, fallback)) = previously_active_by_target.remove(&key) {
                if !fallback.is_empty() {
                    actions.push(SwitchAction {
                        target_kind: key.0,
                        target_name: key.1,
                        choice: fallback,
                        rule_id: None,
                    });
                }
            }
        }
    }

    actions.extend(decided_targets.into_values());
    actions
}

// ---------------------------------------------------------------------------
// Core Application & Optional Background Auto-Probe Loop
// ---------------------------------------------------------------------------

/// How often a switch is tried, for a core that is not ready yet.
const SWITCH_ATTEMPTS: u32 = 3;

/// Returns the actions that failed.
pub async fn apply_switch_actions_to_core(
    state: &AppState,
    actions: Vec<SwitchAction>,
) -> Vec<SwitchAction> {
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return actions;
    }
    let client = controller_http_client();
    let base = controller_base_url(&status.controller);
    let mut failed = Vec::new();

    for act in actions {
        let encoded: String =
            url::form_urlencoded::byte_serialize(act.target_name.as_bytes()).collect();
        let path_seg = encoded.replace('+', "%20");
        let endpoint = if act.target_kind == "dialer" {
            format!("{base}/dialers/{path_seg}")
        } else {
            format!("{base}/proxies/{path_seg}")
        };
        let mut req = client
            .put(&endpoint)
            .timeout(Duration::from_secs(3))
            .json(&serde_json::json!({ "name": act.choice }));
        if !status.controller.secret.is_empty() {
            req = req.bearer_auth(&status.controller.secret);
        }
        if !req.send().await.is_ok_and(|r| r.status().is_success()) {
            failed.push(act);
        }
    }
    failed
}

pub async fn run_background_group_probe_once(state: &AppState, fingerprint: &str) -> bool {
    if fingerprint.is_empty() || fingerprint == "offline" {
        return false;
    }
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return false;
    }
    let client = controller_http_client();
    let base = controller_base_url(&status.controller);

    let mut req = client
        .get(format!("{base}/proxies"))
        .timeout(Duration::from_secs(4));
    if !status.controller.secret.is_empty() {
        req = req.bearer_auth(&status.controller.secret);
    }
    let Ok(resp) = req.send().await else {
        return false;
    };
    if !resp.status().is_success() {
        return false;
    }
    let Ok(json) = resp.json::<Value>().await else {
        return false;
    };

    let mut group_names = Vec::new();
    if let Some(map) = json.get("proxies").and_then(Value::as_object) {
        for (name, obj) in map {
            let ptype = obj.get("type").and_then(Value::as_str).unwrap_or("");
            let hidden = obj.get("hidden").and_then(Value::as_bool).unwrap_or(false);
            if hidden {
                continue;
            }
            if matches!(
                ptype.to_ascii_lowercase().as_str(),
                "selector" | "urltest" | "fallback" | "loadbalance"
            ) {
                group_names.push(name.clone());
            }
        }
    }
    group_names.sort();
    group_names.truncate(4);
    if group_names.is_empty() {
        return false;
    }

    let test_url: String =
        url::form_urlencoded::byte_serialize(state.settings.lock().await.delay_test_url.as_bytes())
            .collect();
    let mut merged_samples: HashMap<String, u32> = HashMap::new();
    for group in group_names {
        let encoded: String = url::form_urlencoded::byte_serialize(group.as_bytes()).collect();
        let path_seg = encoded.replace('+', "%20");
        let url = format!("{base}/group/{path_seg}/delay?url={test_url}&timeout=5000");
        let mut dreq = client.get(&url).timeout(Duration::from_secs(8));
        if !status.controller.secret.is_empty() {
            dreq = dreq.bearer_auth(&status.controller.secret);
        }
        if let Ok(dresp) = dreq.send().await {
            let code = dresp.status().as_u16();
            if dresp.status().is_success() {
                if let Ok(val) = dresp.json::<Value>().await {
                    if let Some(obj) = val.as_object() {
                        for (node, v) in obj {
                            if let Some(ms) = v.as_u64() {
                                merged_samples.insert(node.clone(), ms.min(u32::MAX as u64) as u32);
                            }
                        }
                    }
                }
            } else if code == 504 {
                if let Some(members) = json
                    .get("proxies")
                    .and_then(|p| p.get(&group))
                    .and_then(|g| g.get("all"))
                    .and_then(Value::as_array)
                {
                    for m in members {
                        if let Some(name) = m.as_str() {
                            merged_samples.entry(name.to_string()).or_insert(0);
                        }
                    }
                }
            }
        }
    }
    if merged_samples.is_empty() {
        return false;
    }

    let paths = state.paths.clone();
    let fp = fingerprint.to_string();
    let now_ms = Utc::now().timestamp_millis();
    let recorded = tokio::task::spawn_blocking(move || {
        record_probes_sync(&paths, &fp, &merged_samples, now_ms)
    })
    .await
    .ok()
    .and_then(|r| r.ok())
    .is_some();
    recorded
}

pub fn spawn_network_watcher(app: AppHandle) {
    tauri::async_runtime::spawn(async move {
        let mut ticker = tokio::time::interval(Duration::from_secs(5));
        let mut last_fingerprint = String::new();
        let mut last_core_running = false;
        let mut last_rules_snapshot: Vec<NetworkSwitchRule> = Vec::new();
        let mut active_by_target: HashMap<(String, String), (String, String)> = HashMap::new();
        let mut pending_actions: Vec<SwitchAction> = Vec::new();
        let mut attempts_left = 0u32;
        let mut last_probe_at: Option<std::time::Instant> = None;

        loop {
            ticker.tick().await;
            let state = app.state::<AppState>();
            if state
                .quitting_flag
                .load(std::sync::atomic::Ordering::SeqCst)
            {
                break;
            }
            let core_running = state.core_status.lock().await.state == CoreRunState::Running;
            let (rules, auto_probe, probe_mins) = {
                let s = state.settings.lock().await;
                (
                    s.network_switch_rules.clone(),
                    s.auto_background_probe,
                    s.background_probe_interval_mins.max(1),
                )
            };

            let env = tokio::task::spawn_blocking(detect_network_environment)
                .await
                .unwrap_or_default();

            let fp_changed = env.fingerprint != last_fingerprint;
            let core_just_started = core_running && !last_core_running;
            let rules_changed = rules != last_rules_snapshot;

            if fp_changed {
                last_fingerprint = env.fingerprint.clone();
                if auto_probe && core_running && env.transport != "offline" {
                    // Trigger a fresh probe shortly after roaming to a new network if opt-in is on
                    last_probe_at = None;
                }
            }
            last_core_running = core_running;
            if rules_changed {
                last_rules_snapshot = rules.clone();
            }

            if core_running && (fp_changed || core_just_started || rules_changed) {
                pending_actions =
                    evaluate_network_switch_actions(&env, &rules, &mut active_by_target);
                attempts_left = SWITCH_ATTEMPTS;
            }
            if core_running && attempts_left > 0 && !pending_actions.is_empty() {
                attempts_left -= 1;
                let before = pending_actions.len();
                pending_actions =
                    apply_switch_actions_to_core(&state, std::mem::take(&mut pending_actions))
                        .await;
                if pending_actions.len() < before {
                    let _ = app.emit("proxies-updated", ());
                    crate::tray::rebuild_or_sync_tray(&app).await;
                }
            }

            if auto_probe && core_running && env.transport != "offline" {
                let interval = Duration::from_secs(probe_mins as u64 * 60);
                let due = last_probe_at
                    .map(|t| t.elapsed() >= interval)
                    .unwrap_or(true);
                if due {
                    last_probe_at = Some(std::time::Instant::now());
                    if run_background_group_probe_once(&state, &env.fingerprint).await {
                        let _ = app.emit("proxies-updated", ());
                    }
                }
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use uuid::Uuid;

    #[test]
    fn computes_node_health_percentiles_and_grades() {
        let samples = vec![
            ProbeSample {
                ts_ms: 1,
                delay_ms: 60,
            },
            ProbeSample {
                ts_ms: 2,
                delay_ms: 65,
            },
            ProbeSample {
                ts_ms: 3,
                delay_ms: 70,
            },
            ProbeSample {
                ts_ms: 4,
                delay_ms: 85,
            },
            ProbeSample {
                ts_ms: 5,
                delay_ms: 90,
            },
            ProbeSample {
                ts_ms: 6,
                delay_ms: 110,
            },
        ];
        let summary = compute_node_health(&samples).unwrap();
        assert_eq!(summary.samples, 6);
        assert_eq!(summary.success_count, 6);
        assert_eq!(summary.success_rate, 100);
        assert_eq!(summary.grade, "good");
        assert!(summary.p50_ms.unwrap() >= 70 && summary.p50_ms.unwrap() <= 85);
        assert_eq!(summary.p95_ms, Some(110));

        let flaky = vec![
            ProbeSample {
                ts_ms: 1,
                delay_ms: 0,
            },
            ProbeSample {
                ts_ms: 2,
                delay_ms: 0,
            },
            ProbeSample {
                ts_ms: 3,
                delay_ms: 220,
            },
        ];
        let flaky_sum = compute_node_health(&flaky).unwrap();
        assert_eq!(flaky_sum.success_rate, 33);
        assert_eq!(flaky_sum.grade, "bad");
    }

    #[test]
    fn isolates_node_health_buckets_by_network_fingerprint() {
        let root = std::env::temp_dir().join(format!("calibox-net-health-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();

        let mut wifi_probes = HashMap::new();
        wifi_probes.insert("TW-ADTP".to_string(), 45u32);
        record_probes_sync(&paths, "wifi:home123456", &wifi_probes, 1000).unwrap();
        record_probes_sync(&paths, "wifi:home123456", &wifi_probes, 2000).unwrap();

        let mut cell_probes = HashMap::new();
        cell_probes.insert("TW-ADTP".to_string(), 0u32);
        record_probes_sync(&paths, "cell:5g99887766", &cell_probes, 3000).unwrap();
        record_probes_sync(&paths, "cell:5g99887766", &cell_probes, 4000).unwrap();

        let env_wifi = NetworkEnvironment {
            fingerprint: "wifi:home123456".to_string(),
            transport: "wifi".to_string(),
            ..Default::default()
        };
        let snap_wifi = summarize_bucket(&paths, env_wifi, None);
        assert_eq!(snap_wifi.nodes["TW-ADTP"].success_rate, 100);
        assert_eq!(snap_wifi.nodes["TW-ADTP"].grade, "good");

        let env_cell = NetworkEnvironment {
            fingerprint: "cell:5g99887766".to_string(),
            transport: "cellular".to_string(),
            ..Default::default()
        };
        let snap_cell = summarize_bucket(&paths, env_cell, None);
        assert_eq!(snap_cell.nodes["TW-ADTP"].success_rate, 0);
        assert_eq!(snap_cell.nodes["TW-ADTP"].grade, "bad");

        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn evaluates_cidr_gateway_and_fallback_network_switch_rules() {
        let rules = vec![NetworkSwitchRule {
            id: "home-rule".to_string(),
            name: "Home Wi-Fi".to_string(),
            enabled: true,
            transport: "wifi".to_string(),
            cidr: "192.168.50.0/24".to_string(),
            gateway: "192.168.50.1".to_string(),
            ssid: String::new(),
            fingerprint: String::new(),
            target_kind: "group".to_string(),
            target_name: "Home-NAS".to_string(),
            choice: "DIRECT".to_string(),
            fallback_choice: "TW-ADTP".to_string(),
        }];

        let mut tracker = HashMap::new();
        let home_env = NetworkEnvironment {
            fingerprint: "wifi:1122334455".to_string(),
            transport: "wifi".to_string(),
            local_ip: Some("192.168.50.28".to_string()),
            subnet_cidr: Some("192.168.50.0/24".to_string()),
            gateway: Some("192.168.50.1".to_string()),
            ..Default::default()
        };
        let act_home = evaluate_network_switch_actions(&home_env, &rules, &mut tracker);
        assert_eq!(act_home.len(), 1);
        assert_eq!(act_home[0].target_name, "Home-NAS");
        assert_eq!(act_home[0].choice, "DIRECT");

        let offline = NetworkEnvironment {
            transport: "offline".to_string(),
            ..Default::default()
        };
        assert!(evaluate_network_switch_actions(&offline, &rules, &mut tracker).is_empty());

        // Roam to cellular -> triggers fallbackChoice TW-ADTP
        let away_env = NetworkEnvironment {
            fingerprint: "cell:aabbccdde0".to_string(),
            transport: "cellular".to_string(),
            local_ip: Some("10.112.44.9".to_string()),
            subnet_cidr: Some("10.112.44.0/24".to_string()),
            gateway: None,
            ..Default::default()
        };
        let act_away = evaluate_network_switch_actions(&away_env, &rules, &mut tracker);
        assert_eq!(act_away.len(), 1);
        assert_eq!(act_away[0].target_name, "Home-NAS");
        assert_eq!(act_away[0].choice, "TW-ADTP");
        assert!(act_away[0].rule_id.is_none());

        #[cfg(target_os = "linux")]
        {
            #[cfg(target_endian = "little")]
            {
                assert_eq!(
                    parse_linux_proc_route_ipv4("0101A8C0"),
                    Some(Ipv4Addr::new(192, 168, 1, 1))
                );
                assert_eq!(
                    parse_linux_proc_route_ipv4("0132A8C0"),
                    Some(Ipv4Addr::new(192, 168, 50, 1))
                );
            }
        }
    }
}
