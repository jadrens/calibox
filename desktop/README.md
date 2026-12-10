# Calibox (Desktop)

Cross-platform desktop client (**Calibox**, directory `desktop/` of [jadrens/calibox](https://github.com/jadrens/calibox)) for [Mihomo](https://github.com/MetaCubeX/mihomo) built with **Tauri v2**, **Rust**, **React 19**, and **TypeScript**, combining a **Material 3** desktop interface inspired by **FlClash** with core conventions from the calibox Android app on **Linux**, **Windows**, and **macOS**.

## Features & Parity

- **Design System & AppShell**: Borderless Material 3 tonal elevation (`--surface-low` -> `--surface-3`), Light / Dark / System theme modes plus AMOLED `pureBlack`, 8 CIE L* accent presets plus arbitrary custom hex seed color picker, wide navigation sidebar with 1-click core Start/Stop + SysProxy/TUN badges, keyboard shortcuts (`Ctrl/Cmd + 1..7`, `Ctrl/Cmd + F` / `/`, `Ctrl/Cmd + R`, `Esc`), and bottom-centered toast notifications.
- **Overview (4-Column Bento Dashboard)**: Hero power/outbound/auto-probed privacy-maskable Exit IP card with ticking uptime timer, live `/traffic` and `/memory` sparkline speed cards, concentric System Proxy & TUN takeover tiles, Active Profile quick-switcher with subscription quota bar, copyable LAN endpoints, Connections & Proxy Groups summary, and Connectivity Matrix.
- **Proxies (FlClash Tab & List Modes)**: Toggleable Horizontal Group Tabs and Accordion List views, 3 node card densities (`comfortable`, `standard`, `minimal`), bottom-right Speedtest & Locate Active FAB dock, `GLOBAL.all` group ordering, `[tag]` group drawer folding, `{tag}` relay variant folding (strictly when the exact base node is visible) with `allowDirectLanding` filter, search, sort (`natural` / `name` / `latency`), hide unavailable, serialized switching with optional auto-close of stale connections, and Proxy Providers with quota/expiry display.
- **Profiles**: Multi-profile store (`profiles.json`, `<id>.yaml`, `.bak` backups), local YAML import, subscription download with custom headers (`clash.meta` default `User-Agent`) and download proxy (`direct` / `mihomo` / custom), `mihomo -t` validation, deep-link (`clash://` / `flclash://`) handling, and profile compiler.
- **Connections, Rules & Logs**: Active connections with per-connection speed, filtering, sorting, metadata inspection, and 1-click rule creation; searchable rules & rule-providers table + built-in DNS query tool; live WebSocket log stream + `mihomo.log` tail.
- **Master-Detail Settings & Cloud Sync**: 6-category split Settings (`General & System`, `Network & TUN`, `DNS, Sniffer & Overrides`, `Core & GEO`, `Backup & Cloud Sync`, `Appearance & Shortcuts`) with PAC script editor, structured DNS (`nameserver`, `fallback`, `fake-ip-filter`) & `sniffer.skip-domain` visual editors, compiled `config.yaml` preview modal, local JSON bundle backup/restore, and **WebDAV Cloud Sync** (connection test, upload, credential-safe restore).
- **Desktop System Integration**: System Tray with Show/Hide, Lightweight Mode (WebView destroy/recreate), Core Start/Stop, System Proxy, TUN, Outbound Mode, Profile switcher, **Proxy Group quick-switch submenu** with bidirectional UI sync, Copy Proxy Env, Autostart at login, and Single Instance lock.

## Prerequisites

- **Bun** `1.4+`
- **Rust** & **Cargo** (stable)
- **Python** `3` (downloads the pinned Mihomo sidecar)
- **Go** `1.24+` (optional, only when building the sidecar from source via `FORKED_MIHOMO`)
- **Linux system libraries** (Debian/Ubuntu):
  `libwebkit2gtk-4.1-dev`, `libappindicator3-dev`, `librsvg2-dev`, `patchelf`, `libssl-dev`

## Local Development

```sh
bun install
bun run tauri dev
```

Frontend checks:

```sh
bun run typecheck   # tsc --noEmit
bun run lint        # oxlint src
bun test            # unit tests
bun run build       # vite build -> dist/
```

Backend checks:

```sh
cargo check --manifest-path src-tauri/Cargo.toml
cargo test --manifest-path src-tauri/Cargo.toml
```

## Sidecar & Release Builds

`scripts/build-sidecar.sh` places the Mihomo core at `src-tauri/binaries/mihomo-<target-triple>`. By default it downloads the pinned release and checks its SHA-256; set `FORKED_MIHOMO=/path/to/mihomo` to build it from Go source instead.

```sh
./scripts/build-sidecar.sh
bun run tauri build --config src-tauri/tauri.sidecar.conf.json
```

### TUN Mode Elevation

- **Linux**: Grants `cap_net_admin,cap_net_bind_service=+eip` via `pkexec setcap` on the resolved Mihomo binary so TUN runs without running the UI as root.
- **Windows**: Requires Administrator privileges (UAC) to create the TUN adapter.
- **macOS**: Prompts via `osascript` administrator authorization to configure root ownership/`setuid` for `utun` creation.

### GitHub Actions

[`.github/workflows/desktop-windows.yml`](../.github/workflows/desktop-windows.yml) at the repository root type-checks and tests the frontend, then builds the Windows x64 MSI and NSIS installers and uploads them as the `calibox-windows-x64` artifact.

## License

MIT, like the rest of calibox. The bundled Mihomo core is GPL-3.0; its license ships with the installer. See the [repository README](../README.md#license).
