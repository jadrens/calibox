use serde_json::Value;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;
use tauri::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem, Submenu};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager};

use crate::core::compiler::{controller_base_url, controller_http_client};
use crate::core::manager;
use crate::i18n::{tr, Language};
use crate::platform;
use crate::profile::store as profile_store;
use crate::state::{AppState, CoreRunState};
use crate::sysproxy;
use crate::tun;

const TRAY_ID: &str = "calibox-main-tray";
static TRAY_REBUILD_SEQ: AtomicU64 = AtomicU64::new(0);

async fn fetch_selector_groups(state: &AppState) -> (String, Vec<(String, String, Vec<String>)>) {
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return ("rule".to_string(), Vec::new());
    }
    let client = controller_http_client();
    let timeout = Duration::from_millis(800);

    let base = controller_base_url(&status.controller);
    let mut cfg_req = client.get(format!("{base}/configs")).timeout(timeout);
    let mut prx_req = client.get(format!("{base}/proxies")).timeout(timeout);
    if !status.controller.secret.is_empty() {
        cfg_req = cfg_req.bearer_auth(&status.controller.secret);
        prx_req = prx_req.bearer_auth(&status.controller.secret);
    }

    let (cfg_res, prx_res) = tokio::join!(cfg_req.send(), prx_req.send());

    let mode = match cfg_res {
        Ok(r) if r.status().is_success() => r
            .json::<Value>()
            .await
            .ok()
            .and_then(|v| v.get("mode").and_then(Value::as_str).map(str::to_lowercase))
            .unwrap_or_else(|| "rule".to_string()),
        _ => "rule".to_string(),
    };

    let mut groups = Vec::new();
    if let Ok(r) = prx_res {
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
    let client = controller_http_client();
    let mut req = client
        .patch(format!(
            "{}/configs",
            controller_base_url(&status.controller)
        ))
        .timeout(Duration::from_secs(2))
        .json(&serde_json::json!({ "mode": mode }));
    if !status.controller.secret.is_empty() {
        req = req.bearer_auth(&status.controller.secret);
    }
    let _ = req.send().await;
}

async fn switch_group_proxy(state: &AppState, group: &str, node: &str) {
    let status = state.core_status.lock().await.clone();
    if status.state != CoreRunState::Running {
        return;
    }
    let client = controller_http_client();
    let encoded = url::form_urlencoded::byte_serialize(group.as_bytes()).collect::<String>();
    let url = format!(
        "{}/proxies/{}",
        controller_base_url(&status.controller),
        encoded.replace('+', "%20")
    );
    let mut req = client
        .put(&url)
        .timeout(Duration::from_secs(3))
        .json(&serde_json::json!({ "name": node }));
    if !status.controller.secret.is_empty() {
        req = req.bearer_auth(&status.controller.secret);
    }
    let _ = req.send().await;
}

pub async fn build_tray_menu(app: &AppHandle) -> tauri::Result<Menu<tauri::Wry>> {
    let state = app.state::<AppState>();
    let settings = state.settings.lock().await.clone();
    let language = Language::from_setting(&settings.language);
    let label = |text| tr(language, text, &[]);
    let core_running = state.core_status.lock().await.state == CoreRunState::Running;
    let sys_pref = settings.system_proxy_enabled;
    let sys_active = core_running && *state.system_proxy_managed.lock().await;
    let tun_pref = settings.tun_enabled.unwrap_or(false);
    let tun_active = core_running && tun_pref;
    let (profiles_res, (current_mode, groups)) = tokio::join!(
        profile_store::list_profiles(&state.paths),
        fetch_selector_groups(&state)
    );
    let profiles = profiles_res.unwrap_or_default();

    let menu = Menu::new(app)?;
    let show_item = MenuItem::with_id(app, "show", label("Show Window"), true, None::<&str>)?;
    menu.append(&show_item)?;
    menu.append(&PredefinedMenuItem::separator(app)?)?;

    if core_running {
        let stop_item =
            MenuItem::with_id(app, "core:stop", label("Stop Core"), true, None::<&str>)?;
        let restart_item = MenuItem::with_id(
            app,
            "core:restart",
            label("Restart Core"),
            true,
            None::<&str>,
        )?;
        menu.append(&stop_item)?;
        menu.append(&restart_item)?;
    } else {
        let start_item =
            MenuItem::with_id(app, "core:start", label("Start Core"), true, None::<&str>)?;
        menu.append(&start_item)?;
    }

    let mode_menu = Submenu::with_id(app, "mode_menu", label("Outbound Mode"), core_running)?;
    mode_menu.append(&CheckMenuItem::with_id(
        app,
        "mode:rule",
        label("Rule Mode"),
        core_running,
        current_mode == "rule",
        None::<&str>,
    )?)?;
    mode_menu.append(&CheckMenuItem::with_id(
        app,
        "mode:global",
        label("Global Mode"),
        core_running,
        current_mode == "global",
        None::<&str>,
    )?)?;
    mode_menu.append(&CheckMenuItem::with_id(
        app,
        "mode:direct",
        label("Direct Mode"),
        core_running,
        current_mode == "direct",
        None::<&str>,
    )?)?;
    menu.append(&mode_menu)?;

    menu.append(&CheckMenuItem::with_id(
        app,
        "toggle:sysproxy",
        if sys_pref && !core_running {
            label("System Proxy (on start)")
        } else {
            label("System Proxy")
        },
        true,
        sys_active || sys_pref,
        None::<&str>,
    )?)?;
    menu.append(&CheckMenuItem::with_id(
        app,
        "toggle:tun",
        if tun_pref && !core_running {
            label("TUN Mode (on start)")
        } else {
            label("TUN Mode")
        },
        cfg!(any(target_os = "linux", target_os = "windows")),
        tun_active || tun_pref,
        None::<&str>,
    )?)?;

    if !profiles.is_empty() {
        let profiles_menu = Submenu::with_id(app, "profiles_menu", label("Profiles"), true)?;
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
        let proxies_menu = Submenu::with_id(app, "proxies_menu", label("Proxy Groups"), true)?;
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
        label("Copy Proxy Env Command"),
        true,
        None::<&str>,
    )?)?;
    menu.append(&MenuItem::with_id(
        app,
        "lightweight",
        label("Light Mode (close window, free memory)"),
        true,
        None::<&str>,
    )?)?;
    menu.append(&MenuItem::with_id(
        app,
        "detach",
        label("Detached Mode (quit, keep core running)"),
        core_running,
        None::<&str>,
    )?)?;
    menu.append(&MenuItem::with_id(
        app,
        "quit",
        label("Quit and Stop Core"),
        true,
        None::<&str>,
    )?)?;

    Ok(menu)
}

fn format_tray_tooltip(
    language: Language,
    run_state: &CoreRunState,
    error: Option<&str>,
) -> String {
    let state_word = match run_state {
        CoreRunState::Running => tr(language, "Running", &[]),
        CoreRunState::Starting => tr(language, "Starting", &[]),
        CoreRunState::Stopping => tr(language, "Stopping", &[]),
        CoreRunState::Error => tr(language, "Failed", &[]),
        CoreRunState::Stopped => tr(language, "Stopped", &[]),
    };
    match (run_state, error.map(str::trim).filter(|e| !e.is_empty())) {
        (CoreRunState::Error, Some(detail)) => {
            let first_line = detail.lines().next().unwrap_or(detail);
            let clipped: String = first_line.chars().take(120).collect();
            format!("Calibox — {state_word}: {clipped}")
        }
        _ => format!("Calibox — {state_word}"),
    }
}

async fn current_tray_tooltip(app: &AppHandle) -> String {
    let state = app.state::<AppState>();
    let language = Language::from_setting(&state.settings.lock().await.language);
    let status = state.core_status.lock().await.clone();
    format_tray_tooltip(language, &status.state, status.error.as_deref())
}

pub async fn init_tray(app: &AppHandle) -> tauri::Result<()> {
    let menu = build_tray_menu(app).await?;
    let tooltip = current_tray_tooltip(app).await;
    let mut builder = TrayIconBuilder::with_id(TRAY_ID)
        .menu(&menu)
        .tooltip(&tooltip)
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
    if app.tray_by_id(TRAY_ID).is_none() {
        return;
    }
    let seq = TRAY_REBUILD_SEQ.fetch_add(1, Ordering::SeqCst) + 1;
    let tooltip = current_tray_tooltip(app).await;
    if let Ok(menu) = build_tray_menu(app).await {
        if TRAY_REBUILD_SEQ.load(Ordering::SeqCst) == seq {
            if let Some(tray) = app.tray_by_id(TRAY_ID) {
                let _ = tray.set_menu(Some(menu));
                let _ = tray.set_tooltip(Some(&tooltip));
            }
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{AppPaths, AppSettings, ControllerConfig, ControllerSource};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;
    use uuid::Uuid;

    fn dummy_state() -> AppState {
        let root = std::env::temp_dir().join(format!("calibox-tray-test-{}", Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("cfg"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        AppState::new(paths, AppSettings::default())
    }

    #[tokio::test]
    async fn fetch_selector_groups_returns_defaults_when_stopped() {
        let state = dummy_state();
        let (mode, groups) = fetch_selector_groups(&state).await;
        assert_eq!(mode, "rule");
        assert!(groups.is_empty());
    }

    #[tokio::test]
    async fn tray_controller_queries_and_mutations_respect_auth_and_caps() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let recorded = std::sync::Arc::new(tokio::sync::Mutex::new(Vec::<String>::new()));
        let recorded_srv = recorded.clone();

        let server = tokio::spawn(async move {
            for _ in 0..4 {
                let Ok((mut sock, _)) = listener.accept().await else {
                    break;
                };
                let mut buf = vec![0u8; 4096];
                let n = sock.read(&mut buf).await.unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).into_owned();
                let first_line = req.lines().next().unwrap_or("").to_string();
                let has_auth = req
                    .lines()
                    .any(|l| l.eq_ignore_ascii_case("authorization: Bearer tray-secret"));
                recorded_srv
                    .lock()
                    .await
                    .push(format!("{first_line}|auth={has_auth}"));

                let body = if first_line.starts_with("GET /configs ") {
                    r#"{"mode":"Global"}"#.to_string()
                } else if first_line.starts_with("GET /proxies ") {
                    let many_nodes: Vec<String> = (0..30).map(|i| format!("\"N{i:02}\"")).collect();
                    let mut entries = Vec::new();
                    for g in 0..10 {
                        entries.push(format!(
                            "\"G{g:02}\":{{\"type\":\"Selector\",\"now\":\"N00\",\"all\":[{}]}}",
                            many_nodes.join(",")
                        ));
                    }
                    entries.push(
                        r#""HiddenGroup":{"type":"Selector","hidden":true,"now":"N00","all":["N00"]}"#
                            .to_string(),
                    );
                    entries.push(
                        r#""AutoGroup":{"type":"URLTest","now":"N00","all":["N00"]}"#.to_string(),
                    );
                    format!("{{\"proxies\":{{{}}}}}", entries.join(","))
                } else {
                    "{}".to_string()
                };

                let resp = format!(
                    "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                );
                let json_resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                if first_line.starts_with("GET ") {
                    let _ = sock.write_all(json_resp.as_bytes()).await;
                } else {
                    let _ = sock.write_all(resp.as_bytes()).await;
                }
            }
        });

        let state = dummy_state();
        {
            let mut st = state.core_status.lock().await;
            st.state = CoreRunState::Running;
            st.controller = ControllerConfig {
                host: "127.0.0.1".to_string(),
                port,
                secret: "tray-secret".to_string(),
                use_tls: false,
                source: ControllerSource::Profile,
            };
        }

        let (mode, groups) = fetch_selector_groups(&state).await;
        assert_eq!(mode, "global");
        assert_eq!(groups.len(), 8);
        assert_eq!(groups[0].0, "G00");
        assert_eq!(groups[0].1, "N00");
        assert_eq!(groups[0].2.len(), 24);
        assert_eq!(groups[7].0, "G07");

        patch_outbound_mode(&state, "direct").await;
        switch_group_proxy(&state, "Proxy Group", "HK 01").await;

        let _ = server.await;
        let seen = recorded.lock().await.clone();
        assert_eq!(seen.len(), 4);
        assert!(seen.iter().all(|entry| entry.ends_with("|auth=true")));
        assert!(seen.iter().any(|e| e.starts_with("PATCH /configs ")));
        assert!(seen
            .iter()
            .any(|e| e.starts_with("PUT /proxies/Proxy%20Group ")));
    }

    #[test]
    fn format_tray_tooltip_reflects_localized_state_and_error_summary() {
        let en = Language::from_setting("en-US");
        assert_eq!(
            format_tray_tooltip(en, &CoreRunState::Running, None),
            "Calibox — Running"
        );
        assert_eq!(
            format_tray_tooltip(en, &CoreRunState::Error, Some("bind failed\nextra line")),
            "Calibox — Failed: bind failed"
        );

        let zh = Language::from_setting("zh-CN");
        let zh_tip = format_tray_tooltip(zh, &CoreRunState::Stopped, None);
        assert!(zh_tip.starts_with("Calibox — "));
        assert_ne!(zh_tip, "Calibox — Stopped");
    }
}
