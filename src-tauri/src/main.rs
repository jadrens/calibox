#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    if let Some(code) = calibox_desktop_lib::handle_early_cli_args() {
        std::process::exit(code);
    }
    calibox_desktop_lib::run();
}
