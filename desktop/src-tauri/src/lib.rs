pub mod commands;
pub mod core;
pub mod error;
pub mod profile;
pub mod settings;
pub mod state;
pub mod sysproxy;
pub mod tray;
pub mod tun;

use std::sync::atomic::Ordering;
use state::{AppPaths, AppState, DeepLinkImportPayload, WindowGeometry};
use tauri::{AppHandle, Emitter, Manager, RunEvent, WebviewWindow, WebviewWindowBuilder, WindowEvent};

fn percent_decode_str(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (
                (bytes[i + 1] as char).to_digit(16),
                (bytes[i + 2] as char).to_digit(16),
            ) {
                out.push(((hi << 4) | lo) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn parse_clash_deep_link(arg: &str) -> Option<DeepLinkImportPayload> {
    let raw_link = arg.trim();
    let (scheme, rest) = raw_link.split_once("://")?;
    if !scheme.eq_ignore_ascii_case("clash") && !scheme.eq_ignore_ascii_case("flclash") {
        return None;
    }

    let (host_path, query) = rest.split_once('?')?;
    let normalized_host = host_path.trim_end_matches('/');
    if !normalized_host.eq_ignore_ascii_case("install-config") {
        return None;
    }

    let mut url: Option<String> = None;
    let mut name: Option<String> = None;

    for pair in query.split('&') {
        if pair.is_empty() {
            continue;
        }
        let (raw_k, raw_v) = pair.split_once('=').unwrap_or((pair, ""));
        let key = percent_decode_str(raw_k).trim().to_ascii_lowercase();
        let val = percent_decode_str(raw_v).trim().to_string();
        match key.as_str() {
            "url" => {
                if !val.is_empty() {
                    url = Some(val);
                }
            }
            "name" => {
                if !val.is_empty() {
                    name = Some(val);
                }
            }
            _ => {}
        }
    }

    let url = url?;
    Some(DeepLinkImportPayload {
        url,
        name,
        raw_link: raw_link.to_string(),
    })
}

pub fn apply_saved_window_geometry(win: &WebviewWindow, geom: &WindowGeometry) {
    let width = geom.width.max(860);
    let height = geom.height.max(580);
    let _ = win.set_size(tauri::PhysicalSize::new(width, height));

    if let (Some(x), Some(y)) = (geom.x, geom.y) {
        if (-4000..=16000).contains(&x) && (-4000..=16000).contains(&y) {
            let _ = win.set_position(tauri::PhysicalPosition::new(x, y));
        }
    }

    if geom.maximized {
        let _ = win.maximize();
    }
}

pub fn show_or_recreate_main_window(app: &AppHandle) {
    let state = app.state::<AppState>();
    state.lightweight_gen.fetch_add(1, Ordering::SeqCst);

    if let Some(win) = app.get_webview_window("main") {
        let _ = win.unminimize();
        let _ = win.show();
        let _ = win.set_focus();
        return;
    }

    let saved_geom = state
        .settings
        .try_lock()
        .ok()
        .and_then(|g| g.window_geometry.clone());

    if let Some(cfg) = app.config().app.windows.first() {
        match WebviewWindowBuilder::from_config(app, cfg).and_then(|b| b.build()) {
            Ok(win) => {
                if let Some(ref geom) = saved_geom {
                    apply_saved_window_geometry(&win, geom);
                }
                attach_window_close_handler(&win);
                let _ = win.show();
                let _ = win.set_focus();
            }
            Err(e) => {
                tracing::error!("Failed to recreate main window: {}", e);
            }
        }
    }
}

pub fn enter_lightweight_mode_now(app: &AppHandle) {
    let state = app.state::<AppState>();
    state.lightweight_gen.fetch_add(1, Ordering::SeqCst);

    if let Some(win) = app.get_webview_window("main") {
        let _ = win.destroy();
    }
}

pub fn hide_main_window_to_tray(app: &AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.hide();
    }
    schedule_lightweight_if_enabled(app);
}

fn schedule_lightweight_if_enabled(app: &AppHandle) {
    let state = app.state::<AppState>();
    let gen_id = state.lightweight_gen.fetch_add(1, Ordering::SeqCst) + 1;
    let app_handle = app.clone();

    tauri::async_runtime::spawn(async move {
        let st = app_handle.state::<AppState>();
        let (enabled, delay_secs) = {
            let guard = st.settings.lock().await;
            (guard.lightweight_mode, guard.lightweight_mode_delay_secs)
        };
        if !enabled {
            return;
        }
        if delay_secs > 0 {
            tokio::time::sleep(std::time::Duration::from_secs(delay_secs)).await;
        }
        if st.lightweight_gen.load(Ordering::SeqCst) == gen_id
            && !st.is_quitting.load(Ordering::SeqCst)
        {
            enter_lightweight_mode_now(&app_handle);
        }
    });
}

pub fn quit_app_cleanly(app: &AppHandle) {
    let state = app.state::<AppState>();
    state.is_quitting.store(true, Ordering::SeqCst);
    state.lightweight_gen.fetch_add(1, Ordering::SeqCst);

    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        let st = handle.state::<AppState>();
        sysproxy::cleanup_system_proxy(Some(&handle), &st).await;
        let _ = core::manager::stop_core(&handle, &st).await;
        handle.exit(0);
    });
}

fn schedule_window_geometry_save(win: &WebviewWindow) {
    let app = win.app_handle().clone();
    let st = app.state::<AppState>();
    let gen_id = st.window_geom_gen.fetch_add(1, Ordering::SeqCst) + 1;
    let win_clone = win.clone();

    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_millis(400)).await;
        let st = app.state::<AppState>();
        if st.window_geom_gen.load(Ordering::SeqCst) != gen_id
            || st.is_quitting.load(Ordering::SeqCst)
        {
            return;
        }
        let Ok(is_min) = win_clone.is_minimized() else {
            return;
        };
        if is_min {
            return;
        }
        let Ok(size) = win_clone.inner_size() else {
            return;
        };
        if size.width == 0 || size.height == 0 {
            return;
        }
        let maximized = win_clone.is_maximized().unwrap_or(false);
        let pos = win_clone.outer_position().ok();

        let mut guard = st.settings.lock().await;
        let new_geom = if maximized {
            match guard.window_geometry.clone() {
                Some(mut prev) => {
                    prev.maximized = true;
                    prev
                }
                None => WindowGeometry {
                    width: size.width,
                    height: size.height,
                    x: pos.map(|p| p.x),
                    y: pos.map(|p| p.y),
                    maximized: true,
                },
            }
        } else {
            WindowGeometry {
                width: size.width,
                height: size.height,
                x: pos.map(|p| p.x),
                y: pos.map(|p| p.y),
                maximized: false,
            }
        };
        guard.window_geometry = Some(new_geom);
        let _ = settings::save_settings(&st.paths, &guard);
    });
}

fn attach_window_close_handler(win: &WebviewWindow) {
    let win_clone = win.clone();
    win.on_window_event(move |event| match event {
        WindowEvent::CloseRequested { api, .. } => {
            let app = win_clone.app_handle().clone();
            let st = app.state::<AppState>();
            if st.is_quitting.load(Ordering::SeqCst) {
                return;
            }
            let minimize_to_tray = st.minimize_to_tray_flag.load(Ordering::SeqCst);
            if minimize_to_tray {
                api.prevent_close();
                hide_main_window_to_tray(&app);
            } else {
                api.prevent_close();
                quit_app_cleanly(&app);
            }
        }
        WindowEvent::Resized(_) | WindowEvent::Moved(_) => {
            schedule_window_geometry_save(&win_clone);
        }
        _ => {}
    });
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "calibox_lib=info".into()),
        )
        .init();

    let paths = AppPaths::resolve();
    let initial_settings = settings::load_settings(&paths);
    let auto_start_core = initial_settings.auto_start_core;
    let silent_start = initial_settings.silent_start;
    let initial_geometry = initial_settings.window_geometry.clone();
    let app_state = AppState::new(paths, initial_settings);

    let initial_deep_links: Vec<DeepLinkImportPayload> = std::env::args()
        .skip(1)
        .filter_map(|arg| parse_clash_deep_link(&arg))
        .collect();
    if !initial_deep_links.is_empty() {
        if let Ok(mut guard) = app_state.pending_deep_links.try_lock() {
            guard.extend(initial_deep_links);
        }
    }

    tauri::Builder::default()
        .manage(app_state)
        .plugin(tauri_plugin_autostart::init(
            tauri_plugin_autostart::MacosLauncher::LaunchAgent,
            None,
        ))
        .plugin(tauri_plugin_single_instance::init(|app, args, _cwd| {
            let links: Vec<DeepLinkImportPayload> = args
                .iter()
                .filter_map(|arg| parse_clash_deep_link(arg))
                .collect();
            if !links.is_empty() {
                let st = app.state::<AppState>();
                let locked_ok = if let Ok(mut guard) = st.pending_deep_links.try_lock() {
                    for link in &links {
                        guard.push(link.clone());
                        let _ = app.emit("deep-link-import", link);
                    }
                    true
                } else {
                    false
                };
                if !locked_ok {
                    let app_handle = app.clone();
                    tauri::async_runtime::spawn(async move {
                        let st = app_handle.state::<AppState>();
                        let mut guard = st.pending_deep_links.lock().await;
                        for link in links {
                            guard.push(link.clone());
                            let _ = app_handle.emit("deep-link-import", &link);
                        }
                    });
                }
            }
            show_or_recreate_main_window(app);
        }))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_shell::init())
        .setup(move |app| {
            if let Err(e) = tray::setup_tray(app.handle()) {
                tracing::warn!("System tray setup failed: {}", e);
            }
            if let Some(main_win) = app.get_webview_window("main") {
                if let Some(ref geom) = initial_geometry {
                    apply_saved_window_geometry(&main_win, geom);
                }
                attach_window_close_handler(&main_win);
                if silent_start {
                    schedule_lightweight_if_enabled(app.handle());
                } else {
                    let _ = main_win.show();
                    let _ = main_win.set_focus();
                }
            }
            if auto_start_core {
                let handle = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    let st = handle.state::<AppState>();
                    let _ = core::manager::start_core(&handle, &st).await;
                });
            }
            {
                let handle = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    tokio::time::sleep(std::time::Duration::from_secs(30)).await;
                    loop {
                        let st = handle.state::<AppState>();
                        if st.is_quitting.load(Ordering::SeqCst) {
                            break;
                        }
                        let _ = commands::profile::run_auto_update_due_profiles(&handle, &st).await;
                        tokio::time::sleep(std::time::Duration::from_secs(900)).await;
                    }
                });
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::core::get_core_status,
            commands::core::start_core,
            commands::core::stop_core,
            commands::core::restart_core,
            commands::core::reload_core_config,
            commands::core::validate_profile_yaml,
            commands::core::read_core_log_tail,
            commands::system::get_system_proxy_status,
            commands::system::set_system_proxy,
            commands::system::get_tun_status,
            commands::system::set_tun_enabled,
            commands::system::prepare_tun_privilege,
            commands::system::get_app_settings,
            commands::system::update_app_settings,
            commands::system::hide_to_tray,
            commands::system::enter_lightweight_mode,
            commands::system::quit_app,
            commands::system::probe_outbound_ip,
            commands::system::get_lan_ips,
            commands::system::export_text_file,
            commands::system::probe_connectivity,
            commands::system::list_geo_resources,
            commands::system::open_app_dir,
            commands::system::export_backup,
            commands::system::import_backup,
            commands::system::test_webdav_connection,
            commands::system::webdav_upload_backup,
            commands::system::webdav_restore_backup,
            commands::system::drain_pending_deep_links,
            commands::system::sync_outbound_mode,
            commands::system::sync_tray_proxies,
            commands::profile::list_profiles,
            commands::profile::create_subscription_profile,
            commands::profile::import_local_profile,
            commands::profile::update_profile,
            commands::profile::refresh_profile_subscription,
            commands::profile::activate_profile,
            commands::profile::delete_profile,
            commands::profile::read_profile_yaml,
            commands::profile::write_profile_yaml,
            commands::profile::duplicate_profile,
            commands::profile::export_profile_yaml,
            commands::profile::preview_compiled_profile,
        ])
        .build(tauri::generate_context!())
        .expect("error while building calibox")
        .run(|app_handle, event| match event {
            RunEvent::ExitRequested { api, .. } => {
                let st = app_handle.state::<AppState>();
                if !st.is_quitting.load(Ordering::SeqCst) {
                    api.prevent_exit();
                }
            }
            #[cfg(target_os = "macos")]
            RunEvent::Reopen { .. } => {
                show_or_recreate_main_window(app_handle);
            }
            RunEvent::Exit => {
                let handle = app_handle.clone();
                tauri::async_runtime::block_on(async move {
                    let st = handle.state::<AppState>();
                    sysproxy::cleanup_system_proxy(Some(&handle), &st).await;
                    let _ = core::manager::stop_core(&handle, &st).await;
                });
            }
            _ => {}
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_clash_and_flclash_deep_links() {
        let p1 = parse_clash_deep_link(
            "clash://install-config?url=https%3A%2F%2Fexample.com%2Fsub%3Ftoken%3Dabc&name=My%20Sub",
        )
        .expect("clash deep link should parse");
        assert_eq!(p1.url, "https://example.com/sub?token=abc");
        assert_eq!(p1.name.as_deref(), Some("My Sub"));

        let p2 = parse_clash_deep_link(
            "FLCLASH://Install-Config/?name=%E4%B8%AD%E6%96%87&url=https://sub.test/yaml",
        )
        .expect("case-insensitive flclash deep link should parse");
        assert_eq!(p2.url, "https://sub.test/yaml");
        assert_eq!(p2.name.as_deref(), Some("中文"));

        let p3 = parse_clash_deep_link("clash://install-config?url=https://a.b/c&name=")
            .expect("empty name becomes None");
        assert_eq!(p3.url, "https://a.b/c");
        assert_eq!(p3.name, None);

        assert_eq!(parse_clash_deep_link("https://example.com/sub"), None);
        assert_eq!(parse_clash_deep_link("clash://other-action?url=https://a.b"), None);
        assert_eq!(parse_clash_deep_link("clash://install-config?name=only"), None);
        assert_eq!(parse_clash_deep_link("clash://install-config?url=%20%20"), None);
    }

    #[test]
    fn deep_link_decodes_percent_encoded_url_and_name() {
        let parsed = parse_clash_deep_link(
            "clash://install-config?url=https%3A%2F%2Fsub.example.com%2Fapi%2Fv1%3Ftoken%3Dx%26flag%3D1&name=Work%20%26%20Home",
        )
        .expect("percent-encoded deep link should parse");
        assert_eq!(parsed.url, "https://sub.example.com/api/v1?token=x&flag=1");
        assert_eq!(parsed.name.as_deref(), Some("Work & Home"));
    }

    #[test]
    fn deep_link_rejects_missing_url_and_non_clash_schemes() {
        assert_eq!(parse_clash_deep_link("https://install-config?url=https://a.b/sub"), None);
        assert_eq!(parse_clash_deep_link("http://install-config?url=https://a.b/sub"), None);
        assert_eq!(parse_clash_deep_link("clash://install-config"), None);
        assert_eq!(parse_clash_deep_link("clash://install-config?name=NoUrl&foo=bar"), None);
        assert_eq!(parse_clash_deep_link("clash://install-config?url="), None);
    }

    #[test]
    fn deep_link_flclash_scheme_works_without_name() {
        let parsed = parse_clash_deep_link("flclash://install-config?url=https%3A%2F%2Ffl.example.com%2Fsub")
            .expect("flclash deep link without name should parse");
        assert_eq!(parsed.url, "https://fl.example.com/sub");
        assert_eq!(parsed.name, None);
        assert_eq!(
            parsed.raw_link,
            "flclash://install-config?url=https%3A%2F%2Ffl.example.com%2Fsub"
        );
    }
}
