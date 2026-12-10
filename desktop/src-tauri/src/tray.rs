use std::collections::{HashMap, HashSet};
use std::time::Duration;

use tauri::menu::{
    CheckMenuItem, CheckMenuItemBuilder, Menu, MenuBuilder, MenuItem, MenuItemBuilder,
    SubmenuBuilder,
};
#[cfg(not(target_os = "macos"))]
use tauri::tray::{MouseButton, MouseButtonState, TrayIconEvent};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager, Wry};
use tokio::sync::Mutex;

use crate::core::compiler::controller_base_url;
use crate::core::manager::{reload_core_config, start_core, stop_core};
use crate::error::AppResult;
use crate::profile::store as profile_store;
use crate::state::{AppState, CoreRunState, ProfileMeta};
use crate::sysproxy::set_system_proxy;
use crate::tun::set_tun_enabled;
use crate::{
    enter_lightweight_mode_now, hide_main_window_to_tray, quit_app_cleanly,
    show_or_recreate_main_window,
};

const MAX_TRAY_PROXY_GROUPS: usize = 20;
const MAX_TRAY_GROUP_NODES: usize = 100;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TrayProxyGroup {
    pub name: String,
    pub now: Option<String>,
    pub all: Vec<String>,
}

pub struct TrayHandles {
    pub is_zh: bool,
    pub toggle_core: MenuItem<Wry>,
    pub toggle_sysproxy: CheckMenuItem<Wry>,
    pub toggle_tun: CheckMenuItem<Wry>,
    pub mode_rule: CheckMenuItem<Wry>,
    pub mode_global: CheckMenuItem<Wry>,
    pub mode_direct: CheckMenuItem<Wry>,
    pub proxy_items: Vec<(String, String, CheckMenuItem<Wry>)>,
    pub profile_items: Vec<(String, CheckMenuItem<Wry>)>,
}

pub struct TrayHandlesState(pub Mutex<TrayHandles>);

struct TrayLabels {
    show_window: &'static str,
    hide_to_tray: &'static str,
    lightweight_mode: &'static str,
    start_core: &'static str,
    stop_core: &'static str,
    reload_config: &'static str,
    system_proxy: &'static str,
    tun_mode: &'static str,
    outbound_mode: &'static str,
    mode_rule: &'static str,
    mode_global: &'static str,
    mode_direct: &'static str,
    proxy_groups: &'static str,
    no_proxy_groups: &'static str,
    profiles: &'static str,
    no_profiles: &'static str,
    copy_proxy_env: &'static str,
    quit: &'static str,
}

fn labels_for(is_zh: bool) -> TrayLabels {
    if is_zh {
        TrayLabels {
            show_window: "显示主窗口",
            hide_to_tray: "隐藏到托盘",
            lightweight_mode: "轻量模式",
            start_core: "启动核心",
            stop_core: "停止核心",
            reload_config: "重载配置",
            system_proxy: "系统代理",
            tun_mode: "TUN 模式",
            outbound_mode: "出站模式",
            mode_rule: "规则模式",
            mode_global: "全局模式",
            mode_direct: "直连模式",
            proxy_groups: "节点切换",
            no_proxy_groups: "暂无策略组",
            profiles: "配置文件",
            no_profiles: "暂无配置",
            copy_proxy_env: "复制代理环境变量",
            quit: "退出",
        }
    } else {
        TrayLabels {
            show_window: "Show Window",
            hide_to_tray: "Hide to Tray",
            lightweight_mode: "Lightweight Mode",
            start_core: "Start Core",
            stop_core: "Stop Core",
            reload_config: "Reload Config",
            system_proxy: "System Proxy",
            tun_mode: "TUN Mode",
            outbound_mode: "Outbound Mode",
            mode_rule: "Rule",
            mode_global: "Global",
            mode_direct: "Direct",
            proxy_groups: "Proxy Groups",
            no_proxy_groups: "No Proxy Groups",
            profiles: "Profiles",
            no_profiles: "No Profiles",
            copy_proxy_env: "Copy Proxy Env",
            quit: "Quit",
        }
    }
}

fn encode_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn decode_hex(hex: &str) -> Option<String> {
    if hex.len() % 2 != 0 {
        return None;
    }
    let bytes = hex.as_bytes();
    let mut out = Vec::with_capacity(bytes.len() / 2);
    for pair in bytes.chunks_exact(2) {
        let hi = (pair[0] as char).to_digit(16)? as u8;
        let lo = (pair[1] as char).to_digit(16)? as u8;
        out.push((hi << 4) | lo);
    }
    String::from_utf8(out).ok()
}

pub(crate) fn encode_tray_pair(group: &str, node: &str) -> String {
    format!(
        "proxy_select:{}:{}",
        encode_hex(group.as_bytes()),
        encode_hex(node.as_bytes())
    )
}

pub(crate) fn decode_tray_pair(id: &str) -> Option<(String, String)> {
    let rest = id.strip_prefix("proxy_select:")?;
    let (group_hex, node_hex) = rest.split_once(':')?;
    if group_hex.is_empty() || node_hex.is_empty() {
        return None;
    }
    Some((decode_hex(group_hex)?, decode_hex(node_hex)?))
}

pub(crate) fn encode_uri_component(s: &str) -> String {
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    let mut out = String::with_capacity(s.len());
    for &b in s.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push('%');
            out.push(HEX[(b >> 4) as usize] as char);
            out.push(HEX[(b & 0x0f) as usize] as char);
        }
    }
    out
}

fn parse_selector_group(name: &str, val: &serde_json::Value) -> Option<TrayProxyGroup> {
    let obj = val.as_object()?;
    if obj.get("hidden").and_then(|v| v.as_bool()) == Some(true) {
        return None;
    }
    let ptype = obj.get("type").and_then(|v| v.as_str())?;
    if !ptype.eq_ignore_ascii_case("Selector") {
        return None;
    }
    let all: Vec<String> = obj
        .get("all")?
        .as_array()?
        .iter()
        .filter_map(|v| v.as_str())
        .filter(|s| !s.is_empty())
        .take(MAX_TRAY_GROUP_NODES)
        .map(ToString::to_string)
        .collect();
    if all.is_empty() {
        return None;
    }
    let now = obj
        .get("now")
        .and_then(|v| v.as_str())
        .map(ToString::to_string);
    Some(TrayProxyGroup {
        name: name.to_string(),
        now,
        all,
    })
}

pub(crate) fn extract_tray_proxy_groups(raw: &serde_json::Value) -> Vec<TrayProxyGroup> {
    let Some(proxies) = raw.get("proxies").and_then(|v| v.as_object()) else {
        return Vec::new();
    };

    let mut result = Vec::new();
    let mut seen = HashSet::new();

    if let Some(global_all) = proxies
        .get("GLOBAL")
        .and_then(|v| v.get("all"))
        .and_then(|v| v.as_array())
    {
        for item in global_all {
            if result.len() >= MAX_TRAY_PROXY_GROUPS {
                break;
            }
            let Some(name) = item.as_str() else {
                continue;
            };
            if name == "GLOBAL" || seen.contains(name) {
                continue;
            }
            if let Some(val) = proxies.get(name) {
                if let Some(group) = parse_selector_group(name, val) {
                    seen.insert(name.to_string());
                    result.push(group);
                }
            }
        }
    }

    let mut remaining: Vec<&str> = proxies
        .keys()
        .map(String::as_str)
        .filter(|name| *name != "GLOBAL" && !seen.contains(*name))
        .collect();
    remaining.sort();

    for name in remaining {
        if result.len() >= MAX_TRAY_PROXY_GROUPS {
            break;
        }
        if let Some(val) = proxies.get(name) {
            if let Some(group) = parse_selector_group(name, val) {
                seen.insert(name.to_string());
                result.push(group);
            }
        }
    }

    if result.len() < MAX_TRAY_PROXY_GROUPS {
        if let Some(global_val) = proxies.get("GLOBAL") {
            if let Some(group) = parse_selector_group("GLOBAL", global_val) {
                result.push(group);
            }
        }
    }

    result
}

async fn fetch_running_proxy_groups(state: &AppState) -> Vec<TrayProxyGroup> {
    let (is_running, controller) = {
        let s = state.core_status.lock().await;
        (
            matches!(s.state, CoreRunState::Running),
            s.controller.clone(),
        )
    };
    if !is_running {
        return Vec::new();
    }
    let url = format!("{}/proxies", controller_base_url(&controller));
    let mut req = state.http_client.get(&url).timeout(Duration::from_secs(2));
    if !controller.secret.trim().is_empty() {
        req = req.bearer_auth(controller.secret.trim());
    }
    let Ok(resp) = req.send().await else {
        return Vec::new();
    };
    if !resp.status().is_success() {
        return Vec::new();
    }
    let Ok(json) = resp.json::<serde_json::Value>().await else {
        return Vec::new();
    };
    extract_tray_proxy_groups(&json)
}

fn is_zh_locale(language: &str) -> bool {
    let trimmed = language.trim().to_ascii_lowercase();
    if trimmed.starts_with("zh") {
        return true;
    }
    if trimmed.is_empty() || trimmed == "system" {
        if let Ok(lang) = std::env::var("LC_ALL").or_else(|_| std::env::var("LANG")) {
            return lang.trim().to_ascii_lowercase().starts_with("zh");
        }
    }
    false
}

fn build_tray_menu(
    app: &AppHandle,
    is_zh: bool,
    profiles: &[ProfileMeta],
    proxy_groups: &[TrayProxyGroup],
) -> AppResult<(Menu<Wry>, TrayHandles)> {
    let l = labels_for(is_zh);

    let show_window = MenuItemBuilder::with_id("show_window", l.show_window).build(app)?;
    let hide_to_tray = MenuItemBuilder::with_id("hide_to_tray", l.hide_to_tray).build(app)?;
    let lightweight_mode =
        MenuItemBuilder::with_id("lightweight_mode", l.lightweight_mode).build(app)?;
    let toggle_core = MenuItemBuilder::with_id("toggle_core", l.start_core).build(app)?;
    let reload_config = MenuItemBuilder::with_id("reload_config", l.reload_config).build(app)?;
    let toggle_sysproxy =
        CheckMenuItemBuilder::with_id("toggle_sysproxy", l.system_proxy).build(app)?;
    let toggle_tun = CheckMenuItemBuilder::with_id("toggle_tun", l.tun_mode).build(app)?;

    let mode_rule = CheckMenuItemBuilder::with_id("mode_rule", l.mode_rule).build(app)?;
    let mode_global = CheckMenuItemBuilder::with_id("mode_global", l.mode_global).build(app)?;
    let mode_direct = CheckMenuItemBuilder::with_id("mode_direct", l.mode_direct).build(app)?;
    let mode_menu = SubmenuBuilder::with_id(app, "mode", l.outbound_mode)
        .item(&mode_rule)
        .item(&mode_global)
        .item(&mode_direct)
        .build()?;

    let mut proxy_groups_builder = SubmenuBuilder::with_id(app, "proxy_groups", l.proxy_groups);
    let mut proxy_items = Vec::new();
    if proxy_groups.is_empty() {
        let empty_item = MenuItemBuilder::with_id("proxy_groups_empty", l.no_proxy_groups)
            .enabled(false)
            .build(app)?;
        proxy_groups_builder = proxy_groups_builder.item(&empty_item);
    } else {
        for group in proxy_groups {
            let group_id = format!("proxy_group:{}", encode_hex(group.name.as_bytes()));
            let mut group_builder = SubmenuBuilder::with_id(app, group_id, &group.name);
            for member in &group.all {
                let item = CheckMenuItemBuilder::with_id(
                    encode_tray_pair(&group.name, member),
                    member,
                )
                .checked(group.now.as_deref() == Some(member.as_str()))
                .build(app)?;
                group_builder = group_builder.item(&item);
                proxy_items.push((group.name.clone(), member.clone(), item));
            }
            let group_submenu = group_builder.build()?;
            proxy_groups_builder = proxy_groups_builder.item(&group_submenu);
        }
    }
    let proxy_groups_menu = proxy_groups_builder.build()?;

    let mut profiles_builder = SubmenuBuilder::with_id(app, "profiles", l.profiles);
    let mut profile_items = Vec::with_capacity(profiles.len());
    if profiles.is_empty() {
        let empty_item = MenuItemBuilder::with_id("profiles_empty", l.no_profiles)
            .enabled(false)
            .build(app)?;
        profiles_builder = profiles_builder.item(&empty_item);
    } else {
        for p in profiles {
            let item = CheckMenuItemBuilder::with_id(
                format!("profile_select:{}", p.id),
                &p.name,
            )
            .checked(p.active)
            .build(app)?;
            profiles_builder = profiles_builder.item(&item);
            profile_items.push((p.id.clone(), item));
        }
    }
    let profiles_menu = profiles_builder.build()?;

    let copy_proxy_env =
        MenuItemBuilder::with_id("copy_proxy_env", l.copy_proxy_env).build(app)?;
    let quit = MenuItemBuilder::with_id("quit", l.quit).build(app)?;

    let menu = MenuBuilder::new(app)
        .item(&show_window)
        .item(&hide_to_tray)
        .item(&lightweight_mode)
        .separator()
        .item(&toggle_core)
        .item(&reload_config)
        .item(&toggle_sysproxy)
        .item(&toggle_tun)
        .item(&mode_menu)
        .item(&proxy_groups_menu)
        .item(&profiles_menu)
        .item(&copy_proxy_env)
        .separator()
        .item(&quit)
        .build()?;

    Ok((
        menu,
        TrayHandles {
            is_zh,
            toggle_core,
            toggle_sysproxy,
            toggle_tun,
            mode_rule,
            mode_global,
            mode_direct,
            proxy_items,
            profile_items,
        },
    ))
}

fn read_profiles_sync(state: &AppState) -> Vec<ProfileMeta> {
    let path = state.paths.profiles_index_file();
    if let Ok(raw) = std::fs::read_to_string(path) {
        if let Ok(list) = serde_json::from_str::<Vec<ProfileMeta>>(&raw) {
            return list;
        }
    }
    Vec::new()
}

pub fn setup_tray(app: &AppHandle) -> AppResult<()> {
    let state = app.state::<AppState>();
    let is_zh = state
        .settings
        .try_lock()
        .map(|s| is_zh_locale(&s.language))
        .unwrap_or(false);
    let profiles = read_profiles_sync(&state);

    let (menu, handles) = build_tray_menu(app, is_zh, &profiles, &[])?;

    #[allow(unused_mut)]
    let mut builder = TrayIconBuilder::with_id("main-tray")
        .menu(&menu)
        .tooltip("Calibox")
        .on_menu_event(|app, event| {
            let id = event.id().as_ref().to_string();
            let app_handle = app.clone();
            tauri::async_runtime::spawn(async move {
                handle_tray_menu(&app_handle, &id).await;
            });
        });

    #[cfg(target_os = "macos")]
    {
        builder = builder.show_menu_on_left_click(true);
    }

    #[cfg(not(target_os = "macos"))]
    {
        builder = builder.on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                let app = tray.app_handle();
                if let Some(win) = app.get_webview_window("main") {
                    if win.is_visible().unwrap_or(false) {
                        hide_main_window_to_tray(app);
                        return;
                    }
                }
                show_or_recreate_main_window(app);
            }
        });
    }

    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }

    builder.build(app).map_err(|e| {
        crate::error::AppError::Core(format!("Failed to build system tray: {}", e))
    })?;

    app.manage(TrayHandlesState(Mutex::new(handles)));

    let app_handle = app.clone();
    tauri::async_runtime::spawn(async move {
        sync_tray_state(&app_handle).await;
    });

    Ok(())
}

pub async fn sync_tray_state(app: &AppHandle) {
    let Some(handles_state) = app.try_state::<TrayHandlesState>() else {
        return;
    };
    let state = app.state::<AppState>();
    let (core_state, sysproxy_enabled, core_tun_enabled) = {
        let s = state.core_status.lock().await;
        (s.state.clone(), s.system_proxy_enabled, s.tun_enabled)
    };
    let settings_tun = state.settings.lock().await.tun_enabled;
    let tun_enabled = settings_tun.unwrap_or(core_tun_enabled);
    let mode = state
        .current_outbound_mode
        .lock()
        .await
        .as_deref()
        .map(str::to_ascii_lowercase);

    let handles = handles_state.0.lock().await;
    let l = labels_for(handles.is_zh);
    let core_text = match core_state {
        CoreRunState::Running | CoreRunState::Starting => l.stop_core,
        _ => l.start_core,
    };
    let _ = handles.toggle_core.set_text(core_text);
    let _ = handles.toggle_sysproxy.set_checked(sysproxy_enabled);
    let _ = handles.toggle_tun.set_checked(tun_enabled);
    let _ = handles
        .mode_rule
        .set_checked(mode.as_deref() == Some("rule"));
    let _ = handles
        .mode_global
        .set_checked(mode.as_deref() == Some("global"));
    let _ = handles
        .mode_direct
        .set_checked(mode.as_deref() == Some("direct"));
}

pub async fn rebuild_or_sync_tray(app: &AppHandle) {
    let Some(tray) = app.tray_by_id("main-tray") else {
        return;
    };
    let Some(handles_state) = app.try_state::<TrayHandlesState>() else {
        return;
    };

    let state = app.state::<AppState>();
    let is_zh = {
        let s = state.settings.lock().await;
        is_zh_locale(&s.language)
    };
    let profiles = {
        let _guard = state.profile_lock.lock().await;
        profile_store::list_profiles(&state.paths)
            .await
            .unwrap_or_default()
    };
    let proxy_groups = fetch_running_proxy_groups(&state).await;

    if let Ok((menu, new_handles)) = build_tray_menu(app, is_zh, &profiles, &proxy_groups) {
        if let Err(e) = tray.set_menu(Some(menu)) {
            tracing::warn!("Failed to update tray menu: {}", e);
        } else {
            let mut guard = handles_state.0.lock().await;
            *guard = new_handles;
        }
    }

    sync_tray_state(app).await;
}

pub async fn sync_tray_proxy_selection(app: &AppHandle) {
    let Some(handles_state) = app.try_state::<TrayHandlesState>() else {
        return;
    };
    let state = app.state::<AppState>();
    let groups = fetch_running_proxy_groups(&state).await;

    let expected_pairs: Vec<(&str, &str)> = groups
        .iter()
        .flat_map(|g| g.all.iter().map(move |m| (g.name.as_str(), m.as_str())))
        .collect();

    let needs_rebuild = {
        let handles = handles_state.0.lock().await;
        if handles.proxy_items.len() != expected_pairs.len() {
            true
        } else {
            !handles
                .proxy_items
                .iter()
                .zip(expected_pairs.iter())
                .all(|((hg, hm, _), (eg, em))| hg == eg && hm == em)
        }
    };

    if needs_rebuild {
        rebuild_or_sync_tray(app).await;
        return;
    }

    let now_by_group: HashMap<&str, Option<&str>> = groups
        .iter()
        .map(|g| (g.name.as_str(), g.now.as_deref()))
        .collect();
    let handles = handles_state.0.lock().await;
    for (group_name, member_name, item) in &handles.proxy_items {
        let selected =
            now_by_group.get(group_name.as_str()).and_then(|opt| *opt) == Some(member_name.as_str());
        let _ = item.set_checked(selected);
    }
}

async fn patch_outbound_mode(app: &AppHandle, state: &AppState, mode: &str) {
    let (is_running, controller) = {
        let s = state.core_status.lock().await;
        (
            matches!(s.state, CoreRunState::Running),
            s.controller.clone(),
        )
    };
    if !is_running {
        return;
    }
    let url = format!("{}/configs", controller_base_url(&controller));
    let mut req = state
        .http_client
        .patch(&url)
        .json(&serde_json::json!({ "mode": mode }));
    if !controller.secret.trim().is_empty() {
        req = req.bearer_auth(controller.secret.trim());
    }
    if let Ok(resp) = req.send().await {
        if resp.status().is_success() {
            *state.current_outbound_mode.lock().await = Some(mode.to_string());
            let _ = app.emit(
                "outbound-mode-changed",
                serde_json::json!({ "mode": mode }),
            );
            sync_tray_state(app).await;
        }
    }
}

fn copy_to_os_clipboard_blocking(text: &str) {
    use std::io::Write;
    use std::process::{Command, Stdio};

    #[cfg(target_os = "macos")]
    let candidates: &[(&str, &[&str])] = &[("pbcopy", &[])];
    #[cfg(target_os = "linux")]
    let candidates: &[(&str, &[&str])] = &[
        ("wl-copy", &[]),
        ("xclip", &["-selection", "clipboard"]),
        ("xsel", &["--clipboard", "--input"]),
    ];
    #[cfg(target_os = "windows")]
    let candidates: &[(&str, &[&str])] = &[("clip", &[])];
    #[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "windows")))]
    let candidates: &[(&str, &[&str])] = &[];

    for (bin, args) in candidates {
        let mut cmd = Command::new(bin);
        cmd.args(*args).stdin(Stdio::piped()).stdout(Stdio::null()).stderr(Stdio::null());
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt;
            const CREATE_NO_WINDOW: u32 = 0x08000000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }
        if let Ok(mut child) = cmd.spawn() {
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(text.as_bytes());
            }
            if let Ok(status) = child.wait() {
                if status.success() {
                    return;
                }
            }
        }
    }
}

async fn handle_tray_menu(app: &AppHandle, id: &str) {
    let state = app.state::<AppState>();
    if let Some((group_name, node_name)) = decode_tray_pair(id) {
        let (is_running, controller) = {
            let s = state.core_status.lock().await;
            (
                matches!(s.state, CoreRunState::Running),
                s.controller.clone(),
            )
        };
        if is_running {
            let url = format!(
                "{}/proxies/{}",
                controller_base_url(&controller),
                encode_uri_component(&group_name)
            );
            let mut req = state
                .http_client
                .put(&url)
                .json(&serde_json::json!({ "name": node_name }));
            if !controller.secret.trim().is_empty() {
                req = req.bearer_auth(controller.secret.trim());
            }
            if let Ok(resp) = req.send().await {
                if resp.status().is_success() {
                    let _ = app.emit(
                        "proxies-updated",
                        serde_json::json!({ "group": group_name, "node": node_name }),
                    );
                    sync_tray_proxy_selection(app).await;
                }
            }
        }
        return;
    }

    if let Some(profile_id) = id.strip_prefix("profile_select:") {
        let res = {
            let _guard = state.profile_lock.lock().await;
            profile_store::activate_profile(&state.paths, profile_id).await
        };
        if res.is_ok() {
            let _ = reload_core_config(app, &state).await;
            let _ = app.emit(
                "profiles-updated",
                serde_json::json!({ "activeId": profile_id }),
            );
            rebuild_or_sync_tray(app).await;
        }
        return;
    }

    match id {
        "show_window" => show_or_recreate_main_window(app),
        "hide_to_tray" => hide_main_window_to_tray(app),
        "lightweight_mode" => enter_lightweight_mode_now(app),
        "toggle_core" => {
            let is_running = matches!(
                state.core_status.lock().await.state,
                CoreRunState::Running | CoreRunState::Starting
            );
            if is_running {
                let _ = stop_core(app, &state).await;
            } else {
                let _ = start_core(app, &state).await;
            }
        }
        "reload_config" => {
            let _ = reload_core_config(app, &state).await;
        }
        "toggle_sysproxy" => {
            let current = state.core_status.lock().await.system_proxy_enabled;
            let _ = set_system_proxy(app, &state, !current).await;
        }
        "toggle_tun" => {
            let core_tun = state.core_status.lock().await.tun_enabled;
            let current = state.settings.lock().await.tun_enabled.unwrap_or(core_tun);
            let _ = set_tun_enabled(app, &state, !current).await;
        }
        "mode_rule" => patch_outbound_mode(app, &state, "rule").await,
        "mode_global" => patch_outbound_mode(app, &state, "global").await,
        "mode_direct" => patch_outbound_mode(app, &state, "direct").await,
        "copy_proxy_env" => {
            let port = *state.active_proxy_port.lock().await;
            let command = if cfg!(target_os = "windows") {
                format!(
                    "$env:HTTP_PROXY=\"http://127.0.0.1:{p}\"; $env:HTTPS_PROXY=\"http://127.0.0.1:{p}\"; $env:ALL_PROXY=\"socks5://127.0.0.1:{p}\"",
                    p = port
                )
            } else {
                format!(
                    "export https_proxy=http://127.0.0.1:{p} http_proxy=http://127.0.0.1:{p} all_proxy=socks5://127.0.0.1:{p}",
                    p = port
                )
            };
            let cmd_copy = command.clone();
            let _ = tokio::task::spawn_blocking(move || copy_to_os_clipboard_blocking(&cmd_copy)).await;
            let _ = app.emit(
                "tray-copy-proxy-env",
                serde_json::json!({ "port": port, "command": command }),
            );
        }
        "quit" => quit_app_cleanly(app),
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hex_pair_round_trip_handles_unicode_and_symbols() {
        let pairs = [
            ("🚀 节点选择", "🇭🇰 Hong Kong {01} [Relay]"),
            ("Proxy:Main", "JP / Tokyo | IEPL"),
            ("Streaming", "DIRECT"),
        ];
        for (group, node) in pairs {
            let encoded = encode_tray_pair(group, node);
            assert!(encoded.starts_with("proxy_select:"));
            let decoded = decode_tray_pair(&encoded).expect("pair should decode cleanly");
            assert_eq!(decoded.0, group);
            assert_eq!(decoded.1, node);
        }

        assert!(decode_tray_pair("profile_select:abc").is_none());
        assert!(decode_tray_pair("proxy_select::abc").is_none());
        assert!(decode_tray_pair("proxy_select:zz:abc").is_none());
        assert!(decode_tray_pair("proxy_select:6162:6").is_none());
    }

    #[test]
    fn encodes_uri_component_for_group_names() {
        assert_eq!(encode_uri_component("Proxy"), "Proxy");
        assert_eq!(
            encode_uri_component("节点 选择/A&B"),
            "%E8%8A%82%E7%82%B9%20%E9%80%89%E6%8B%A9%2FA%26B"
        );
        assert_eq!(encode_uri_component("My-Group_1.0~"), "My-Group_1.0~");
    }

    #[test]
    fn extracts_ordered_selector_proxy_groups() {
        let payload = serde_json::json!({
            "proxies": {
                "GLOBAL": {
                    "type": "Selector",
                    "now": "Proxy",
                    "all": ["Proxy", "Streaming", "Auto", "DIRECT"]
                },
                "Proxy": {
                    "type": "Selector",
                    "now": "HK-1",
                    "all": ["HK-1", "JP-1", "Auto"]
                },
                "Streaming": {
                    "type": "Selector",
                    "now": "US-1",
                    "all": ["US-1", "DIRECT"]
                },
                "Auto": {
                    "type": "URLTest",
                    "now": "HK-1",
                    "all": ["HK-1", "JP-1"]
                },
                "AlphaExtra": {
                    "type": "Selector",
                    "now": "JP-1",
                    "all": ["JP-1"]
                },
                "HiddenGroup": {
                    "type": "Selector",
                    "hidden": true,
                    "now": "HK-1",
                    "all": ["HK-1"]
                },
                "EmptySelector": {
                    "type": "Selector",
                    "all": []
                },
                "DIRECT": {
                    "type": "Direct"
                }
            }
        });

        let groups = extract_tray_proxy_groups(&payload);
        let names: Vec<&str> = groups.iter().map(|g| g.name.as_str()).collect();
        assert_eq!(names, vec!["Proxy", "Streaming", "AlphaExtra", "GLOBAL"]);
        assert_eq!(groups[0].now.as_deref(), Some("HK-1"));
        assert_eq!(groups[1].all, vec!["US-1", "DIRECT"]);
    }
}
