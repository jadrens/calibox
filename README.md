# Calibox (Desktop)

Cross-platform desktop client (**Calibox**, directory `mihomo-desktop/`) for [Mihomo](https://github.com/MetaCubeX/mihomo) built with **Tauri v2**, **Rust**, **React 19**, and **TypeScript**, porting the core experience and conventions of `mihomo-android` to **Linux**, **Windows**, and **macOS**.

## Features & Parity

- **Overview**: Service lifecycle control (Start / Stop / Restart), live `/traffic` and `/memory` WebSocket streams with smooth Bézier chart, active connection & total traffic tiles, System Proxy toggle, TUN mode toggle, Outbound Mode (`rule` / `global` / `direct`), and core/controller status.
- **Proxies**: `GLOBAL.all` group ordering, `[tag]` group drawer folding, `{tag}` relay variant folding (strictly when the exact base node is visible) with `allowDirectLanding` filter, group type badges (`URLTest` / `Fallback` / `LoadBalance` / `Relay`), brand/flag icons, `auto` / `list` / `grid` layouts, search, sort (`natural` / `name` / `latency`), hide unavailable, manual single/group delay testing, serialized switching with optional auto-close of stale connections, and Proxy Providers with quota/expiry display.
- **Profiles**: Multi-profile store (`profiles.json`, `<id>.yaml`, `.bak` backups), local YAML import, subscription download with custom headers (default `User-Agent: clash.meta`) and download proxy (`direct` / `mihomo` / custom), `mihomo -t` validation, and optional compatibility-defaults + `geox-url` compiler.
- **Connections & Logs**: 1s-polled active connections with per-connection speed, filtering, sorting, metadata inspection, and single/bulk closing; live WebSocket log stream (`debug`/`info`/`warning`/`error`) + `mihomo.log` tail.
- **Desktop System Integration**: System Tray (Show/Hide, Core Start/Stop, System Proxy, TUN, Outbound Mode, Quit), close-to-tray, Autostart at login, Single Instance lock, Light/Dark/System theme with 8 CIE L* accent presets, and `en`/`zh` i18n.

## Prerequisites

- **Bun** `1.4+`
- **Rust** & **Cargo** (stable)
- **Go** `1.24+` (optional, for building the `../forked/mihomo` sidecar)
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
bun run build       # vite build -> dist/
```

Backend checks:

```sh
cargo check --manifest-path src-tauri/Cargo.toml
cargo test --manifest-path src-tauri/Cargo.toml
```

## Sidecar & Release Builds

To build the patched `../forked/mihomo` binary (or copy system `mihomo` on Linux) into `src-tauri/binaries/mihomo-<target-triple>`:

```sh
./scripts/build-sidecar.sh
bun run tauri build --config src-tauri/tauri.sidecar.conf.json
```

### TUN Mode Elevation

- **Linux**: Grants `cap_net_admin,cap_net_bind_service=+eip` via `pkexec setcap` on the resolved Mihomo binary so TUN runs without running the UI as root.
- **Windows**: Requires Administrator privileges (UAC) to create the TUN adapter.
- **macOS**: Prompts via `osascript` administrator authorization to configure root ownership/`setuid` for `utun` creation.

### GitHub Actions Release Matrix

`.github/workflows/release.yml` builds native bundles on tag pushes (`v*`) or manual dispatch across:
- `ubuntu-22.04` (`x86_64-unknown-linux-gnu`)
- `windows-latest` (`x86_64-pc-windows-msvc`)
- `macos-latest` (`aarch64-apple-darwin` & `x86_64-apple-darwin`)
