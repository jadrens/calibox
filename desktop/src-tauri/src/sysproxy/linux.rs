use std::path::Path;
use std::process::{Command, Stdio};

use crate::error::{AppError, AppResult};

const SCHEMA: &str = "org.gnome.system.proxy";

pub struct Sysproxy {
    pub enable: bool,
    pub host: String,
    pub port: u16,
    pub bypass: String,
}

fn host_command(program: &str) -> Command {
    let mut cmd = Command::new(program);
    cmd.stderr(Stdio::null());
    if let Some(dir) = std::env::var("APPDIR").ok().filter(|dir| !dir.is_empty()) {
        for (key, value) in std::env::vars_os() {
            let Some(value) = value.to_str().filter(|value| value.contains(&dir)) else {
                continue;
            };
            match without_dir(value, &dir) {
                Some(rest) => cmd.env(key, rest),
                None => cmd.env_remove(key),
            };
        }
    }
    cmd
}

fn without_dir(value: &str, dir: &str) -> Option<String> {
    let rest: Vec<_> = value
        .split(':')
        .filter(|part| !part.is_empty() && !Path::new(part).starts_with(dir))
        .collect();
    (!rest.is_empty()).then(|| rest.join(":"))
}

fn run(program: &str, args: &[&str]) -> bool {
    host_command(program)
        .args(args)
        .stdout(Stdio::null())
        .status()
        .is_ok_and(|status| status.success())
}

fn gset(schema: &str, key: &str, value: &str) -> bool {
    run("gsettings", &["set", schema, key, value])
}

fn gget(schema: &str, key: &str) -> Option<String> {
    let out = host_command("gsettings")
        .args(["get", schema, key])
        .output()
        .ok()
        .filter(|out| out.status.success())?;
    Some(
        String::from_utf8_lossy(&out.stdout)
            .trim()
            .trim_matches('\'')
            .to_string(),
    )
}

fn has_host_program(program: &str) -> bool {
    let raw_path = std::env::var("PATH").unwrap_or_default();
    let cleaned = match std::env::var("APPDIR").ok().filter(|d| !d.is_empty()) {
        Some(dir) => without_dir(&raw_path, &dir).unwrap_or_default(),
        None => raw_path,
    };
    has_program_in_path_str(program, &cleaned)
}

fn has_program_in_path_str(program: &str, path_var: &str) -> bool {
    use std::os::unix::fs::PermissionsExt;
    path_var
        .split(':')
        .filter(|dir| !dir.is_empty())
        .map(|dir| Path::new(dir).join(program))
        .any(|candidate| {
            std::fs::metadata(candidate)
                .is_ok_and(|m| m.is_file() && (m.permissions().mode() & 0o111) != 0)
        })
}

fn kde_set(entries: &[(&str, &str)]) -> bool {
    for bin in ["kwriteconfig6", "kwriteconfig5"] {
        if !has_host_program(bin) {
            continue;
        }
        let ok = entries.iter().all(|(key, value)| {
            run(
                bin,
                &[
                    "--file",
                    "kioslaverc",
                    "--group",
                    "Proxy Settings",
                    "--key",
                    key,
                    value,
                ],
            )
        });
        if ok {
            return true;
        }
    }
    false
}

fn ignore_hosts(bypass: &str) -> String {
    let hosts: Vec<_> = bypass
        .split(',')
        .map(|host| host.trim().trim_matches(['\'', '"']))
        .filter(|host| !host.is_empty())
        .map(|host| format!("'{host}'"))
        .collect();
    format!("[{}]", hosts.join(", "))
}

pub fn read_gsettings(key: &str) -> Option<String> {
    gget(SCHEMA, key)
}

pub fn set_auto_proxy(pac_url: Option<&str>) {
    let mode = if pac_url.is_some() { "auto" } else { "none" };
    gset(SCHEMA, "autoconfig-url", pac_url.unwrap_or(""));
    gset(SCHEMA, "mode", mode);
    match pac_url {
        Some(url) => kde_set(&[("Proxy Config Script", url), ("ProxyType", "2")]),
        None => kde_set(&[("ProxyType", "0")]),
    };
}

impl Sysproxy {
    pub fn get_system_proxy() -> AppResult<Self> {
        let mode = read_gsettings("mode")
            .ok_or_else(|| AppError::SysProxy("gsettings is not available".to_string()))?;
        if mode != "manual" {
            return Ok(Self {
                enable: false,
                host: String::new(),
                port: 0,
                bypass: String::new(),
            });
        }
        let (host, port) = ["https", "http", "socks"]
            .iter()
            .find_map(|service| {
                let schema = format!("{SCHEMA}.{service}");
                let host = gget(&schema, "host").filter(|host| !host.is_empty())?;
                Some((host, gget(&schema, "port")?.parse().unwrap_or(0)))
            })
            .unwrap_or_default();
        let bypass = read_gsettings("ignore-hosts")
            .unwrap_or_default()
            .trim_start_matches("@as ")
            .trim_matches(['[', ']'])
            .split(',')
            .map(|host| host.trim().trim_matches('\''))
            .collect::<Vec<_>>()
            .join(",");
        Ok(Self {
            enable: mode == "manual",
            host,
            port,
            bypass,
        })
    }

    pub fn set_system_proxy(&self) -> AppResult<()> {
        if !self.enable {
            let gnome = gset(SCHEMA, "mode", "none");
            let kde = kde_set(&[("ProxyType", "0")]);
            return applied(gnome || kde);
        }
        let port = self.port.to_string();
        let gnome = ["http", "https", "socks"].iter().all(|service| {
            let schema = format!("{SCHEMA}.{service}");
            gset(&schema, "host", &self.host) && gset(&schema, "port", &port)
        }) && gset(SCHEMA, "ignore-hosts", &ignore_hosts(&self.bypass))
            && gset(SCHEMA, "mode", "manual");
        let http = format!("http://{} {port}", self.host);
        let socks = format!("socks://{} {port}", self.host);
        let kde = kde_set(&[
            ("httpProxy", &http),
            ("httpsProxy", &http),
            ("socksProxy", &socks),
            ("NoProxyFor", &self.bypass),
            ("ProxyType", "1"),
        ]);
        applied(gnome || kde)
    }
}

fn applied(ok: bool) -> AppResult<()> {
    if ok {
        Ok(())
    } else {
        Err(AppError::SysProxy(
            "Neither gsettings nor kwriteconfig could change the desktop proxy".to_string(),
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn appimage_paths_are_removed_from_host_environment() {
        let dir = "/tmp/.mount_app";
        assert_eq!(without_dir("/tmp/.mount_app//usr/lib/gio", dir), None);
        assert_eq!(
            without_dir("/tmp/.mount_app/usr/share:/usr/share:", dir).as_deref(),
            Some("/usr/share")
        );
    }

    #[test]
    fn bypass_list_becomes_a_gsettings_array() {
        assert_eq!(
            ignore_hosts("localhost, 127.0.0.1,'::1',"),
            "['localhost', '127.0.0.1', '::1']"
        );
    }

    #[test]
    fn host_program_lookup_checks_executable_bit_in_path_entries() {
        use std::os::unix::fs::PermissionsExt;
        let dir = std::env::temp_dir().join(format!("calibox-kde-path-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let non_exec = dir.join("kwriteconfig6");
        std::fs::write(&non_exec, b"#!/bin/sh\n").unwrap();
        std::fs::set_permissions(&non_exec, std::fs::Permissions::from_mode(0o644)).unwrap();

        let path_str = dir.to_string_lossy().to_string();
        assert!(!has_program_in_path_str("kwriteconfig6", &path_str));
        assert!(!has_program_in_path_str("kwriteconfig5", &path_str));

        std::fs::set_permissions(&non_exec, std::fs::Permissions::from_mode(0o755)).unwrap();
        assert!(has_program_in_path_str("kwriteconfig6", &path_str));

        let _ = std::fs::remove_dir_all(&dir);
    }
}
