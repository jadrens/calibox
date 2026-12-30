mod backup;
mod commands;
mod core;
mod error;
mod i18n;
mod network;
mod platform;
mod profile;
mod settings;
mod state;
mod sysproxy;
mod tray;
mod tun;
mod window_placement;

use std::path::Path;
use std::sync::atomic::Ordering;
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager, RunEvent, WebviewUrl, WebviewWindowBuilder, WindowEvent};
use tauri_plugin_deep_link::DeepLinkExt;

use state::{AppPaths, AppState, CloseAction, DeepLinkImportPayload, WindowGeometry};

pub const AUTOSTART_ARG: &str = "--autostart";

pub fn should_start_silently<S: AsRef<str>>(args: &[S]) -> bool {
    let mut has_silent_flag = false;
    for raw in args {
        let arg = raw.as_ref().trim();
        if matches!(arg, "--autostart" | "--silent" | "--minimized") {
            has_silent_flag = true;
        } else if parse_deep_link_url(arg).is_some() {
            return false;
        }
    }
    has_silent_flag
}

pub fn handle_early_cli_args() -> Option<i32> {
    #[cfg(target_os = "linux")]
    if std::env::var_os("SUDO_UID").is_some() && platform::linux::is_running_as_root() {
        eprintln!(
            "请不要用 sudo 运行 Calibox。直接打开即可，需要权限时程序会弹窗询问。\nDo not run Calibox with sudo. Open it as your own user; it asks for approval when needed."
        );
        return Some(1);
    }
    let args: Vec<String> = std::env::args().skip(1).collect();
    let first = args.first().map(String::as_str)?;
    match first {
        "--sysproxy-guard" => {
            if args.len() >= 3 {
                sysproxy::run_sysproxy_guard_process(Path::new(&args[1]), Path::new(&args[2]));
            }
            Some(0)
        }
        #[cfg(target_os = "windows")]
        "--windows-setup-service" => {
            match platform::windows::run_windows_setup_service_elevated(&args[1..]) {
                Ok(()) => Some(0),
                Err(code) => Some(code.as_exit_code()),
            }
        }
        #[cfg(target_os = "windows")]
        "--windows-remove-service" => {
            match platform::windows::run_windows_remove_service_elevated() {
                Ok(()) => Some(0),
                Err(code) => Some(code.as_exit_code()),
            }
        }
        #[cfg(target_os = "windows")]
        "--windows-ctrl-break" => {
            if let Some(pid) = args.get(1).and_then(|s| s.parse::<u32>().ok()) {
                let _ = platform::windows::send_ctrl_break_in_helper_process(pid);
            }
            Some(0)
        }
        _ => None,
    }
}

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
            "url" if !v.trim().is_empty() => target_url = Some(v.trim().to_string()),
            "name" if !v.trim().is_empty() => name = Some(v.trim().to_string()),
            _ => {}
        }
    }
    let url_str = target_url?;
    let target_parsed = url::Url::parse(&url_str).ok()?;
    if !matches!(target_parsed.scheme(), "http" | "https") || target_parsed.host_str().is_none() {
        return None;
    }
    Some(DeepLinkImportPayload {
        raw_url: format!("{scheme}://import"),
        url: url_str,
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
        {
            let mut pending = state.pending_deep_links.lock().await;
            if !pending.iter().any(|p| p.url == payload.url) {
                pending.push(payload.clone());
            }
        }
        show_or_recreate_main_window(&handle);
        let _ = handle.emit("deep-link-import", payload);
    });
}

pub fn hide_main_window_to_tray(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        save_window_geometry(app, &window);
        let _ = window.hide();
    }
}

pub fn enter_lightweight_mode_now(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        save_window_geometry(app, &window);
        let _ = window.destroy();
    }
}

pub fn show_or_recreate_main_window(app: &AppHandle) {
    let geometry = app
        .try_state::<AppState>()
        .and_then(|s| s.settings.try_lock().ok()?.window_geometry.clone());

    if let Some(window) = app.get_webview_window("main") {
        let needs_initial_placement = app
            .try_state::<AppState>()
            .is_some_and(|s| s.initial_placement_pending.swap(false, Ordering::SeqCst));
        let _ = window.unminimize();
        if needs_initial_placement {
            window_placement::apply_initial_window_placement(&window, geometry.as_ref());
        } else {
            window_placement::clamp_existing_window_to_work_area(&window);
        }
        let _ = window.show();
        let _ = window.set_focus();
        return;
    }

    if let Some(s) = app.try_state::<AppState>() {
        s.initial_placement_pending.store(false, Ordering::SeqCst);
    }

    let builder = WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
        .title("Calibox")
        .inner_size(
            window_placement::DEFAULT_LOGICAL_WIDTH as f64,
            window_placement::DEFAULT_LOGICAL_HEIGHT as f64,
        )
        .min_inner_size(
            window_placement::MIN_LOGICAL_WIDTH as f64,
            window_placement::MIN_LOGICAL_HEIGHT as f64,
        )
        .resizable(true)
        .visible(false);

    if let Ok(window) = builder.build() {
        window_placement::apply_initial_window_placement(&window, geometry.as_ref());
        let _ = window.show();
        let _ = window.set_focus();
    }
}

fn save_window_geometry(app: &AppHandle, window: &tauri::WebviewWindow) {
    if app
        .try_state::<AppState>()
        .is_some_and(|s| s.initial_placement_pending.load(Ordering::SeqCst))
    {
        return;
    }
    if window.is_minimized().unwrap_or(false) {
        return;
    }
    let Ok(size) = window.inner_size() else {
        return;
    };
    let scale = window.scale_factor().unwrap_or(1.0);
    let width = (size.width as f64 / scale).round() as u32;
    let height = (size.height as f64 / scale).round() as u32;
    let pos = window.outer_position().ok();
    let maximized = window.is_maximized().unwrap_or(false);

    if app.try_state::<AppState>().is_some() {
        let handle = app.clone();
        tauri::async_runtime::spawn(async move {
            let s = handle.state::<AppState>();
            let _ = settings::update_and_save_settings(&s, move |guard| {
                let geo = if maximized {
                    if let Some(prev) = guard.window_geometry.clone() {
                        WindowGeometry {
                            maximized: true,
                            ..prev
                        }
                    } else {
                        WindowGeometry {
                            width: window_placement::DEFAULT_LOGICAL_WIDTH,
                            height: window_placement::DEFAULT_LOGICAL_HEIGHT,
                            x: None,
                            y: None,
                            maximized: true,
                        }
                    }
                } else {
                    WindowGeometry {
                        width: width.max(window_placement::MIN_LOGICAL_WIDTH),
                        height: height.max(window_placement::MIN_LOGICAL_HEIGHT),
                        x: pos.map(|p| (p.x as f64 / scale).round() as i32),
                        y: pos.map(|p| (p.y as f64 / scale).round() as i32),
                        maximized: false,
                    }
                };
                guard.window_geometry = Some(geo);
            })
            .await;
        });
    }
}

pub fn quit_app(app: &AppHandle, keep_core: bool) {
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        let state = handle.state::<AppState>();
        if state.quitting_flag.swap(true, Ordering::SeqCst) {
            return;
        }
        if let Some(window) = handle.get_webview_window("main") {
            save_window_geometry(&handle, &window);
        }
        if keep_core && state.core_status.lock().await.state == crate::state::CoreRunState::Running
        {
            let _guard = state.core_lock.lock().await;
            sysproxy::leave_system_proxy_on(&state).await;
            state.detached.store(true, Ordering::SeqCst);
            tokio::time::sleep(Duration::from_millis(100)).await;
            handle.exit(0);
            return;
        }
        let _ = core::manager::stop_core(&handle, &state).await;
        if *state.system_proxy_managed.lock().await
            || state.paths.sysproxy_backup_file().is_file()
            || state.sysproxy_guard_stdin.lock().await.is_some()
        {
            sysproxy::sync_system_proxy_with_core(&handle, &state, false).await;
        }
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
    #[cfg(target_os = "linux")]
    platform::linux::fix_appimage_autostart_entry();

    let cli_args: Vec<String> = std::env::args().skip(1).collect();
    let silent_launch = should_start_silently(&cli_args);

    let loaded_settings = settings::load_settings(&paths);
    let start_on_launch = loaded_settings.start_core_on_launch;
    let initial_window_geometry = loaded_settings.window_geometry.clone();
    let state = AppState::new(paths, loaded_settings);
    state
        .initial_placement_pending
        .store(silent_launch, Ordering::SeqCst);

    let app = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, args, _cwd| {
            let tail = args.get(1..).unwrap_or(&[]);
            if !should_start_silently(tail) {
                show_or_recreate_main_window(app);
            }
            for arg in tail {
                if arg.contains("://") {
                    dispatch_deep_link(app, arg);
                }
            }
        }))
        .plugin(tauri_plugin_deep_link::init())
        .plugin(tauri_plugin_autostart::init(
            tauri_plugin_autostart::MacosLauncher::LaunchAgent,
            Some(vec![AUTOSTART_ARG]),
        ))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .manage(state)
        .on_window_event(|window, event| {
            if window.label() != "main" {
                return;
            }
            if let WindowEvent::CloseRequested { api, .. } = event {
                let app = window.app_handle();
                if let Some(state) = app.try_state::<AppState>() {
                    if !state.quitting_flag.load(Ordering::SeqCst) {
                        api.prevent_close();
                        let action = state.close_action.lock().map(|a| *a).unwrap_or_default();
                        match action {
                            CloseAction::Hide => hide_main_window_to_tray(app),
                            CloseAction::Light => enter_lightweight_mode_now(app),
                            CloseAction::Detach => quit_app(app, true),
                            CloseAction::Quit => quit_app(app, false),
                        }
                    }
                }
            }
        })
        .setup(move |app| {
            let handle = app.handle().clone();

            if !silent_launch {
                if let Some(main_window) = app.get_webview_window("main") {
                    window_placement::apply_initial_window_placement(
                        &main_window,
                        initial_window_geometry.as_ref(),
                    );
                    let _ = main_window.show();
                    let _ = main_window.set_focus();
                }
            }

            for arg in &cli_args {
                if arg.contains("://") {
                    dispatch_deep_link(&handle, arg);
                }
            }

            let dl_handle = handle.clone();
            app.deep_link().on_open_url(move |event| {
                for url in event.urls() {
                    dispatch_deep_link(&dl_handle, url.as_str());
                }
            });

            let tray_handle = handle.clone();
            tauri::async_runtime::spawn(async move {
                match tray::init_tray(&tray_handle).await {
                    Ok(()) if silent_launch => {
                        let s = tray_handle.state::<AppState>();
                        let close_action = s.close_action.lock().map(|a| *a).unwrap_or_default();
                        if close_action == CloseAction::Light
                            && s.initial_placement_pending.load(Ordering::SeqCst)
                        {
                            if let Some(window) = tray_handle.get_webview_window("main") {
                                let _ = window.destroy();
                            }
                        }
                    }
                    Ok(()) => {}
                    Err(err) => {
                        tracing::warn!("System tray unavailable ({err}); showing main window");
                        if silent_launch {
                            show_or_recreate_main_window(&tray_handle);
                        }
                    }
                }
            });

            let start_handle = handle.clone();
            tauri::async_runtime::spawn(async move {
                let s = start_handle.state::<AppState>();
                if !core::manager::attach_core(&start_handle, &s).await && start_on_launch {
                    let _ = core::manager::start_core(&start_handle, &s).await;
                }
            });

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

            network::spawn_network_watcher(handle.clone());

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            // Core lifecycle & platform
            commands::core::get_core_status,
            commands::core::get_geodata_download,
            commands::core::start_core,
            commands::core::stop_core,
            commands::core::restart_core,
            commands::core::get_core_update,
            commands::core::update_core,
            commands::core::check_core_release,
            commands::core::change_core,
            commands::core::core_versions,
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
            commands::system::take_tun_privilege_request,
            commands::system::prepare_tun_privilege,
            commands::system::remove_tun_service,
            // Profiles & deep links
            commands::profile::list_profiles,
            commands::profile::create_subscription_profile,
            commands::profile::import_local_profile,
            commands::profile::import_local_profile_from_dialog,
            commands::profile::update_profile,
            commands::profile::refresh_profile_subscription,
            commands::profile::activate_profile,
            commands::profile::delete_profile,
            commands::profile::read_profile_yaml,
            commands::profile::write_profile_yaml,
            commands::profile::add_profile_nodes,
            commands::profile::duplicate_profile,
            commands::profile::export_profile_yaml,
            commands::profile::preview_compiled_profile,
            commands::profile::drain_pending_deep_links,
            // Settings, diagnostics, backup, window/tray
            commands::system::get_app_settings,
            commands::system::update_app_settings,
            commands::system::select_core_binary,
            commands::system::sync_outbound_mode,
            commands::system::sync_tray_proxies,
            commands::system::sync_autostart_entry,
            commands::system::set_window_theme,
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
            commands::system::open_dns_leak_docs,
            commands::system::export_backup,
            commands::system::import_backup,
            commands::system::test_webdav_connection,
            commands::system::webdav_list_backups,
            commands::system::webdav_upload_backup,
            commands::system::webdav_restore_backup,
            commands::system::get_network_environment,
            commands::system::get_node_health,
            commands::system::record_node_probes,
            commands::system::clear_node_health,
        ])
        .build(tauri::generate_context!())
        .expect("error while building Calibox desktop application");

    app.run(|app_handle, event| match event {
        RunEvent::ExitRequested {
            code: None, api, ..
        } => api.prevent_exit(),
        RunEvent::Exit => {
            if let Some(state) = app_handle.try_state::<AppState>() {
                state.quitting_flag.store(true, Ordering::SeqCst);
                state.bump_core_lifecycle();
                if !state.detached.load(Ordering::SeqCst) {
                    sysproxy::recover_stale_system_proxy(&state.paths);
                    platform::cleanup_verified_pid_file(&state.paths.core_pid_file());
                    let _ = std::fs::remove_file(state.paths.core_session_file());
                }
            }
        }
        _ => {}
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_deep_link_schemes_and_rejects_unsafe_target_urls() {
        let valid = parse_deep_link_url(
            "calibox://install-config?url=https%3A%2F%2Fexample.com%2Fsub.yaml&name=Main",
        )
        .expect("valid https subscription deep link");
        assert_eq!(valid.url, "https://example.com/sub.yaml");
        assert_eq!(valid.name.as_deref(), Some("Main"));
        assert_eq!(valid.raw_url, "calibox://import");

        assert!(parse_deep_link_url("clash://install-config?url=file:///etc/passwd").is_none());
        assert!(parse_deep_link_url("calibox://install-config?url=javascript:alert(1)").is_none());
        assert!(parse_deep_link_url("https://example.com/?url=https://a.test/s").is_none());

        let flclash = parse_deep_link_url(
            "  FLCLASH://install-config?url=http%3A%2F%2F127.0.0.1%3A8080%2Fsub%3Ftoken%3D1  ",
        )
        .expect("flclash compatibility deep link");
        assert_eq!(flclash.raw_url, "flclash://import");
        assert_eq!(flclash.url, "http://127.0.0.1:8080/sub?token=1");
        assert_eq!(flclash.name, None);

        let clash = parse_deep_link_url(
            "clash://install-config?url=https%3A%2F%2Fsub.example.org%2Fa&name=%20HK%20Pool%20",
        )
        .expect("clash compatibility deep link");
        assert_eq!(clash.raw_url, "clash://import");
        assert_eq!(clash.name.as_deref(), Some("HK Pool"));

        assert!(parse_deep_link_url("calibox://install-config?name=OnlyName").is_none());
        assert!(parse_deep_link_url("calibox://install-config?url=https://").is_none());
    }

    #[test]
    fn should_start_silently_honors_autostart_flags_unless_deep_link_present() {
        let empty: [&str; 0] = [];
        assert!(!should_start_silently(&empty));
        assert!(!should_start_silently(&["--unrelated"]));
        assert!(should_start_silently(&[AUTOSTART_ARG]));
        assert!(should_start_silently(&["--silent"]));
        assert!(should_start_silently(&["--minimized"]));
        assert!(should_start_silently(&[
            AUTOSTART_ARG,
            "https://example.com/not-a-deep-link"
        ]));
        assert!(!should_start_silently(&[
            AUTOSTART_ARG,
            "calibox://install-config?url=https%3A%2F%2Fexample.com%2Fsub.yaml"
        ]));
    }
}
