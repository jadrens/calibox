mod commands;
mod core;
mod error;
mod platform;
mod profile;
mod settings;
mod state;
mod sysproxy;
mod tray;
mod tun;

use std::sync::atomic::Ordering;
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder, WindowEvent};
use tauri_plugin_deep_link::DeepLinkExt;

use state::{AppPaths, AppState, DeepLinkImportPayload, WindowGeometry};

fn parse_deep_link_url(raw: &str) -> Option<DeepLinkImportPayload> {
    let parsed = url::Url::parse(raw.trim()).ok()?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    if !matches!(scheme.as_str(), "calibox" | "clash" | "flclash") {
        return None;
    }
    let mut target_url = None;
    let mut name = None;
    for (k, v) in parsed.query_pairs() {
        match k.as_ref() {
            "url" if !v.trim().is_empty() => target_url = Some(v.into_owned()),
            "name" if !v.trim().is_empty() => name = Some(v.into_owned()),
            _ => {}
        }
    }
    let url = target_url?;
    Some(DeepLinkImportPayload {
        raw_url: raw.to_string(),
        url,
        name,
    })
}

fn dispatch_deep_link(app: &AppHandle, raw: &str) {
    let Some(payload) = parse_deep_link_url(raw) else {
        return;
    };
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        let state = handle.state::<AppState>();
        state.pending_deep_links.lock().await.push(payload.clone());
        let _ = handle.emit("deep-link-import", payload);
        show_or_recreate_main_window(&handle);
    });
}

pub fn hide_main_window_to_tray(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.hide();
    }
}

pub fn enter_lightweight_mode_now(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        save_window_geometry(app, &window);
        let _ = window.close();
    }
}

pub fn show_or_recreate_main_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
        return;
    }

    let geometry = app
        .try_state::<AppState>()
        .and_then(|s| tauri::async_runtime::block_on(async { s.settings.lock().await.window_geometry.clone() }));

    let mut builder = WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
        .title("Calibox")
        .min_inner_size(860.0, 620.0)
        .resizable(true);

    if let Some(geo) = geometry {
        builder = builder.inner_size(geo.width.max(860) as f64, geo.height.max(620) as f64);
        if let (Some(x), Some(y)) = (geo.x, geo.y) {
            builder = builder.position(x as f64, y as f64);
        }
    } else {
        builder = builder.inner_size(1180.0, 780.0).center();
    }

    if let Ok(window) = builder.build() {
        let _ = window.show();
        let _ = window.set_focus();
    }
}

fn save_window_geometry(app: &AppHandle, window: &tauri::WebviewWindow) {
    let Ok(size) = window.inner_size() else {
        return;
    };
    let scale = window.scale_factor().unwrap_or(1.0);
    let width = (size.width as f64 / scale).round() as u32;
    let height = (size.height as f64 / scale).round() as u32;
    let pos = window.outer_position().ok();
    let maximized = window.is_maximized().unwrap_or(false);
    let geo = WindowGeometry {
        width: width.max(860),
        height: height.max(620),
        x: pos.map(|p| (p.x as f64 / scale).round() as i32),
        y: pos.map(|p| (p.y as f64 / scale).round() as i32),
        maximized,
    };

    if let Some(state) = app.try_state::<AppState>() {
        let handle = app.clone();
        let _ = state;
        tauri::async_runtime::spawn(async move {
            let s = handle.state::<AppState>();
            let mut guard = s.settings.lock().await;
            guard.window_geometry = Some(geo);
            let _ = settings::save_settings(&s.paths, &guard);
        });
    }
}

pub fn quit_app_cleanly(app: &AppHandle) {
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        let state = handle.state::<AppState>();
        state.quitting_flag.store(true, Ordering::SeqCst);
        if *state.system_proxy_managed.lock().await {
            let _ = sysproxy::set_system_proxy(&handle, &state, false).await;
        }
        let _ = core::manager::stop_core(&handle, &state).await;
        handle.exit(0);
    });
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "calibox_desktop=info".into()),
        )
        .init();

    let paths = AppPaths::resolve();
    let _ = paths.ensure_dirs();
    let loaded_settings = settings::load_settings(&paths);
    let start_on_launch = loaded_settings.start_core_on_launch;
    let state = AppState::new(paths, loaded_settings);

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, args, _cwd| {
            show_or_recreate_main_window(app);
            for arg in args {
                if arg.contains("://") {
                    dispatch_deep_link(app, &arg);
                }
            }
        }))
        .plugin(tauri_plugin_deep_link::init())
        .plugin(tauri_plugin_autostart::init(
            tauri_plugin_autostart::MacosLauncher::LaunchAgent,
            None,
        ))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_shell::init())
        .manage(state)
        .on_window_event(|window, event| {
            if window.label() != "main" {
                return;
            }
            if let WindowEvent::CloseRequested { api, .. } = event {
                let app = window.app_handle();
                if let Some(state) = app.try_state::<AppState>() {
                    if !state.quitting_flag.load(Ordering::SeqCst)
                        && state.minimize_to_tray_flag.load(Ordering::SeqCst)
                    {
                        api.prevent_close();
                        let _ = window.hide();
                    }
                }
            }
        })
        .setup(move |app| {
            let handle = app.handle().clone();

            // Register deep link handler
            let dl_handle = handle.clone();
            app.deep_link().on_open_url(move |event| {
                for url in event.urls() {
                    dispatch_deep_link(&dl_handle, url.as_str());
                }
            });

            // Initialize system tray
            let tray_handle = handle.clone();
            tauri::async_runtime::spawn(async move {
                let _ = tray::init_tray(&tray_handle).await;
            });

            // Auto-start core if configured
            if start_on_launch {
                let start_handle = handle.clone();
                tauri::async_runtime::spawn(async move {
                    let s = start_handle.state::<AppState>();
                    let _ = core::manager::start_core(&start_handle, &s).await;
                });
            }

            // Periodic subscription auto-update scheduler (every 30 min)
            let upd_handle = handle.clone();
            tauri::async_runtime::spawn(async move {
                let mut ticker = tokio::time::interval(Duration::from_secs(30 * 60));
                ticker.tick().await;
                loop {
                    ticker.tick().await;
                    let s = upd_handle.state::<AppState>();
                    let _ = commands::profile::run_auto_update_due_profiles(&upd_handle, &s).await;
                }
            });

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            // Core lifecycle & platform
            commands::core::get_core_status,
            commands::core::start_core,
            commands::core::stop_core,
            commands::core::restart_core,
            commands::core::reload_core_config,
            commands::core::validate_profile_yaml,
            commands::core::read_core_log_tail,
            commands::core::detect_core_binary,
            commands::core::get_platform_info,
            // System proxy & TUN
            commands::system::get_system_proxy_status,
            commands::system::set_system_proxy,
            commands::system::get_tun_status,
            commands::system::set_tun_enabled,
            commands::system::prepare_tun_privilege,
            // Profiles & deep links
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
            commands::profile::drain_pending_deep_links,
            // Settings, diagnostics, backup, window/tray
            commands::system::get_app_settings,
            commands::system::update_app_settings,
            commands::system::sync_outbound_mode,
            commands::system::sync_tray_proxies,
            commands::system::hide_to_tray,
            commands::system::enter_lightweight_mode,
            commands::system::quit_app,
            commands::system::probe_outbound_ip,
            commands::system::get_lan_ips,
            commands::system::get_proxy_env_command,
            commands::system::export_text_file,
            commands::system::probe_connectivity,
            commands::system::list_geo_resources,
            commands::system::open_app_dir,
            commands::system::export_backup,
            commands::system::import_backup,
            commands::system::test_webdav_connection,
            commands::system::webdav_upload_backup,
            commands::system::webdav_restore_backup,
        ])
        .run(tauri::generate_context!())
        .expect("error while running Calibox desktop application");
}
