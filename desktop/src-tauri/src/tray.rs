use serde_json::Value;
use tauri::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem, Submenu};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager};

use crate::core::compiler::controller_base_url;
use crate::core::manager;
use crate::platform;
use crate::profile::store as profile_store;
use crate::state::{AppState, CoreRunState};
use crate::sysproxy;
use crate::tun;

const TRAY_ID: &str = "calibox-main-tray";

fn labels(zh: bool) -> TrayLabels {
    if zh {
        TrayLabels {
            show: "显示主窗口",
            start_core: "启动内核",
            stop_core: "停止内核",
            restart_core: "重启内核",
            mode: "出站模式",
            mode_rule: "规则模式",
            mode_global: "全局模式",
            mode_direct: "直连模式",
            sys_proxy: "系统代理",
            sys_proxy_pending: "系统代理（启动后生效）",
            tun_mode: "虚拟网卡 (TUN)",
            tun_mode_pending: "虚拟网卡（启动后生效）",
            profiles: "配置文件",
            proxies: "策略组快切",
            copy_env: "复制终端代理命令",
            lightweight: "轻量模式（关闭界面，释放内存）",
            detach: "脱机模式（退出程序，内核继续运行）",
            quit: "退出并停止内核",
        }
    } else {
        TrayLabels {
            show: "Show Window",
            start_core: "Start Core",
            stop_core: "Stop Core",
            restart_core: "Restart Core",
            mode: "Outbound Mode",
            mode_rule: "Rule Mode",
            mode_global: "Global Mode",
            mode_direct: "Direct Mode",
            sys_proxy: "System Proxy",
            sys_proxy_pending: "System Proxy (on start)",
            tun_mode: "TUN Mode",
            tun_mode_pending: "TUN Mode (on start)",
            profiles: "Profiles",
            proxies: "Proxy Groups",
            copy_env: "Copy Proxy Env Command",
            lightweight: "Light Mode (close window, free memory)",
            detach: "Detached Mode (quit, keep core running)",
            quit: "Quit and Stop Core",
        }
    }
}

struct TrayLabels {
    show: &'static str,
    start_core: &'static str,
    stop_core: &'static str,
    restart_core: &'static str,
    mode: &'static str,
    mode_rule: &'static str,
    mode_global: &'static str,
    mode_direct: &'static str,
    sys_proxy: &'static str,
    sys_proxy_pending: &'static str,
    tun_mode: &'static str,
    tun_mode_pending: &'static str,
    profiles: &'static str,
    proxies: &'static str,
    copy_env: &'static str,
    lightweight: &'static str,
    detach: &'static str,
    quit: &'static str,
}

async fn fetch_selector_groups(state: &AppState) -> (String, Vec<(String, String, Vec<String>)>) {
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return ("rule".to_string(), Vec::new());
    }
    let client = match reqwest::Client::builder()
        .timeout(std::time::Duration::from_millis(800))
        .no_proxy()
        .build()
    {
        Ok(c) => c,
        Err(_) => return ("rule".to_string(), Vec::new()),
    };

    let base = controller_base_url(&status.controller);
    let mut cfg_req = client.get(format!("{base}/configs"));
    let mut prx_req = client.get(format!("{base}/proxies"));
    if !status.controller.secret.is_empty() {
        cfg_req = cfg_req.bearer_auth(&status.controller.secret);
        prx_req = prx_req.bearer_auth(&status.controller.secret);
    }

    let mode = match cfg_req.send().await {
        Ok(r) if r.status().is_success() => r
            .json::<Value>()
            .await
            .ok()
            .and_then(|v| v.get("mode").and_then(Value::as_str).map(str::to_lowercase))
            .unwrap_or_else(|| "rule".to_string()),
        _ => "rule".to_string(),
    };

    let mut groups = Vec::new();
    if let Ok(r) = prx_req.send().await {
        if r.status().is_success() {
            if let Ok(v) = r.json::<Value>().await {
                if let Some(map) = v.get("proxies").and_then(Value::as_object) {
                    for (name, obj) in map {
                        let ptype = obj.get("type").and_then(Value::as_str).unwrap_or("");
                        let hidden = obj.get("hidden").and_then(Value::as_bool).unwrap_or(false);
                        if hidden || !ptype.eq_ignore_ascii_case("Selector") {
                            continue;
                        }
                        let now = obj
                            .get("now")
                            .and_then(Value::as_str)
                            .unwrap_or("")
                            .to_string();
                        let all: Vec<String> = obj
                            .get("all")
                            .and_then(Value::as_array)
                            .map(|arr| {
                                arr.iter()
                                    .filter_map(Value::as_str)
                                    .take(24)
                                    .map(str::to_string)
                                    .collect()
                            })
                            .unwrap_or_default();
                        if !all.is_empty() {
                            groups.push((name.clone(), now, all));
                        }
                    }
                }
            }
        }
    }
    groups.sort_by(|a, b| a.0.cmp(&b.0));
    groups.truncate(8);
    (mode, groups)
}

async fn patch_outbound_mode(state: &AppState, mode: &str) {
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return;
    }
    if let Ok(client) = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(2))
        .no_proxy()
        .build()
    {
        let mut req = client
            .patch(format!(
                "{}/configs",
                controller_base_url(&status.controller)
            ))
            .json(&serde_json::json!({ "mode": mode }));
        if !status.controller.secret.is_empty() {
            req = req.bearer_auth(&status.controller.secret);
        }
        let _ = req.send().await;
    }
}

async fn switch_group_proxy(state: &AppState, group: &str, node: &str) {
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return;
    }
    if let Ok(client) = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(3))
        .no_proxy()
        .build()
    {
        let encoded = url::form_urlencoded::byte_serialize(group.as_bytes()).collect::<String>();
        let url = format!(
            "{}/proxies/{}",
            controller_base_url(&status.controller),
            encoded.replace('+', "%20")
        );
        let mut req = client.put(&url).json(&serde_json::json!({ "name": node }));
        if !status.controller.secret.is_empty() {
            req = req.bearer_auth(&status.controller.secret);
        }
        let _ = req.send().await;
    }
}

pub async fn build_tray_menu(app: &AppHandle) -> tauri::Result<Menu<tauri::Wry>> {
    let state = app.state::<AppState>();
    let settings = state.settings.lock().await.clone();
    let zh = settings.language.starts_with("zh");
    let l = labels(zh);
    let core_running = state.core_status.lock().await.state == CoreRunState::Running;
    let sys_pref = settings.system_proxy_enabled;
    let sys_active = core_running && *state.system_proxy_managed.lock().await;
    let tun_pref = settings.tun_enabled.unwrap_or(false);
    let tun_active = core_running && tun_pref;
    let profiles = profile_store::list_profiles(&state.paths)
        .await
        .unwrap_or_default();
    let (current_mode, groups) = fetch_selector_groups(&state).await;

    let menu = Menu::new(app)?;
    let show_item = MenuItem::with_id(app, "show", l.show, true, None::<&str>)?;
    menu.append(&show_item)?;
    menu.append(&PredefinedMenuItem::separator(app)?)?;

    if core_running {
        let stop_item = MenuItem::with_id(app, "core:stop", l.stop_core, true, None::<&str>)?;
        let restart_item =
            MenuItem::with_id(app, "core:restart", l.restart_core, true, None::<&str>)?;
        menu.append(&stop_item)?;
        menu.append(&restart_item)?;
    } else {
        let start_item = MenuItem::with_id(app, "core:start", l.start_core, true, None::<&str>)?;
        menu.append(&start_item)?;
    }

    let mode_menu = Submenu::with_id(app, "mode_menu", l.mode, core_running)?;
    mode_menu.append(&CheckMenuItem::with_id(
        app,
        "mode:rule",
        l.mode_rule,
        core_running,
        current_mode == "rule",
        None::<&str>,
    )?)?;
    mode_menu.append(&CheckMenuItem::with_id(
        app,
        "mode:global",
        l.mode_global,
        core_running,
        current_mode == "global",
        None::<&str>,
    )?)?;
    mode_menu.append(&CheckMenuItem::with_id(
        app,
        "mode:direct",
        l.mode_direct,
        core_running,
        current_mode == "direct",
        None::<&str>,
    )?)?;
    menu.append(&mode_menu)?;

    menu.append(&CheckMenuItem::with_id(
        app,
        "toggle:sysproxy",
        if sys_pref && !core_running {
            l.sys_proxy_pending
        } else {
            l.sys_proxy
        },
        true,
        sys_active || sys_pref,
        None::<&str>,
    )?)?;
    menu.append(&CheckMenuItem::with_id(
        app,
        "toggle:tun",
        if tun_pref && !core_running {
            l.tun_mode_pending
        } else {
            l.tun_mode
        },
        cfg!(any(target_os = "linux", target_os = "windows")),
        tun_active || tun_pref,
        None::<&str>,
    )?)?;

    if !profiles.is_empty() {
        let profiles_menu = Submenu::with_id(app, "profiles_menu", l.profiles, true)?;
        for p in profiles.iter().take(15) {
            let item = CheckMenuItem::with_id(
                app,
                format!("profile:{}", p.id),
                &p.name,
                true,
                p.active,
                None::<&str>,
            )?;
            profiles_menu.append(&item)?;
        }
        menu.append(&profiles_menu)?;
    }

    if !groups.is_empty() {
        let proxies_menu = Submenu::with_id(app, "proxies_menu", l.proxies, true)?;
        for (group_name, now, all) in groups {
            let sub = Submenu::with_id(
                app,
                format!("group_sub:{group_name}"),
                format!("{group_name} ({now})"),
                true,
            )?;
            for node in all {
                let id = format!("proxy:{group_name}\t{node}");
                sub.append(&CheckMenuItem::with_id(
                    app,
                    id,
                    &node,
                    true,
                    node == now,
                    None::<&str>,
                )?)?;
            }
            proxies_menu.append(&sub)?;
        }
        menu.append(&proxies_menu)?;
    }

    menu.append(&PredefinedMenuItem::separator(app)?)?;
    menu.append(&MenuItem::with_id(
        app,
        "copy_env",
        l.copy_env,
        true,
        None::<&str>,
    )?)?;
    menu.append(&MenuItem::with_id(
        app,
        "lightweight",
        l.lightweight,
        true,
        None::<&str>,
    )?)?;
    menu.append(&MenuItem::with_id(
        app,
        "detach",
        l.detach,
        core_running,
        None::<&str>,
    )?)?;
    menu.append(&MenuItem::with_id(app, "quit", l.quit, true, None::<&str>)?)?;

    Ok(menu)
}

pub async fn init_tray(app: &AppHandle) -> tauri::Result<()> {
    let menu = build_tray_menu(app).await?;
    let mut builder = TrayIconBuilder::with_id(TRAY_ID)
        .menu(&menu)
        .tooltip("Calibox")
        .on_menu_event(|app, event| {
            let id = event.id.0.clone();
            let handle = app.clone();
            tauri::async_runtime::spawn(async move {
                handle_tray_menu_event(&handle, &id).await;
            });
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                crate::show_or_recreate_main_window(tray.app_handle());
            }
        });

    if let Some(icon) = app.default_window_icon().cloned() {
        builder = builder.icon(icon);
    }

    let _ = builder.build(app)?;
    Ok(())
}

pub async fn rebuild_or_sync_tray(app: &AppHandle) {
    if let Some(tray) = app.tray_by_id(TRAY_ID) {
        if let Ok(menu) = build_tray_menu(app).await {
            let _ = tray.set_menu(Some(menu));
        }
    }
}

async fn handle_tray_menu_event(app: &AppHandle, id: &str) {
    let state = app.state::<AppState>();
    match id {
        "show" => crate::show_or_recreate_main_window(app),
        "core:start" => {
            let _ = manager::start_core(app, &state).await;
        }
        "core:stop" => {
            let _ = manager::stop_core(app, &state).await;
        }
        "core:restart" => {
            let _ = manager::restart_core(app, &state).await;
        }
        "toggle:sysproxy" => {
            let cur = state.settings.lock().await.system_proxy_enabled;
            let _ = sysproxy::set_system_proxy(app, &state, !cur).await;
        }
        "toggle:tun" => {
            let cur = state.settings.lock().await.tun_enabled.unwrap_or(false);
            let _ = tun::set_tun_enabled(app, &state, !cur).await;
        }
        "copy_env" => {
            let port = *state.active_proxy_port.lock().await;
            let command = platform::format_proxy_env_command(port);
            let _ = platform::copy_text_to_clipboard(&command);
            let _ = app.emit(
                "tray-copy-proxy-env",
                serde_json::json!({ "port": port, "command": command }),
            );
        }
        "lightweight" => crate::enter_lightweight_mode_now(app),
        "detach" => crate::quit_app(app, true),
        "quit" => crate::quit_app(app, false),
        other => {
            if let Some(mode) = other.strip_prefix("mode:") {
                patch_outbound_mode(&state, mode).await;
                let _ = app.emit("outbound-mode-changed", serde_json::json!({ "mode": mode }));
                rebuild_or_sync_tray(app).await;
            } else if let Some(pid) = other.strip_prefix("profile:") {
                let activate_res = {
                    let _g = state.profile_lock.lock().await;
                    profile_store::activate_profile(&state.paths, pid).await
                };
                if activate_res.is_ok() {
                    let _ = manager::reload_core_config(app, &state).await;
                    let _ = app.emit("profiles-updated", serde_json::json!({ "active": pid }));
                    rebuild_or_sync_tray(app).await;
                }
            } else if let Some(rest) = other.strip_prefix("proxy:") {
                if let Some((group, node)) = rest.split_once('\t') {
                    switch_group_proxy(&state, group, node).await;
                    let _ = app.emit(
                        "proxies-updated",
                        serde_json::json!({ "group": group, "node": node }),
                    );
                    rebuild_or_sync_tray(app).await;
                }
            }
        }
    }
}
