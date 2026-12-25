# Calibox Desktop

Pure **Calibox** desktop client built with **Tauri v2 (Rust)** + **React 19** + **Material 3 Bento UI**.

Directly manages the native `calibox-core` binary with full `calibox-core/dashboard` feature parity:

- **Overview**: core power & mode switch, live traffic/memory sparklines, System Proxy (manual + PAC), TUN takeover & Linux capability status, Exit IP probe, LAN endpoints, privilege warnings, connectivity matrix.
- **Proxies & Dialers**: Tab/List views, 3 card densities, `[tag]` group drawer folding, `{tag}` relay variant folding, delay tests, URLTest/Fallback unpin, per-node Dialer override modal & dedicated Dialers view.
- **Profiles**: multi-profile store, subscription download & auto-update, local import, Clash/Xray/sing-box auto-conversion via `calibox-core convert`, YAML validation (`calibox-core --check`), compiled `runtime.yaml` preview, deep links (`calibox://`, `clash://`, `flclash://`).
- **Rules**: active static rules, dynamic route rules CRUD with named SLOTs, built-in DNS query debugger & cache flush.
- **Connections**: live WebSocket stream, speed/process/sniffHost/chain inspection, close single/all, 1-click dynamic route rule creation.
- **Capture & MITM**: live capture/MITM toggles, WS exchange & frame stream, request detail/headers/body/rewrite diff, dynamic MITM hosts & rewrite rules CRUD, CA certificate info/export/regeneration.
- **Stats & Users**: traffic breakdowns (outbounds, inbounds, apps, users, domains) with reset, inbound user quota & session monitoring.
- **Logs**: live `/logs` stream + `calibox-core.log` file tail.
- **Settings**: General/Tray/Lightweight/Autostart, Network/SysProxy/PAC/TUN elevation, Core runtime config & persisted overrides, Upgrade/GEO maintenance, Local & WebDAV backup, M3 CIE L* theme & shortcuts.

## Platform Support

- **Linux**: full support (`getcap` / `pkexec setcap` for TUN & eBPF capabilities, graceful `SIGTERM`, `ip` LAN discovery, clipboard helpers).
- **Windows**: clean platform abstraction layer under `src-tauri/src/platform/windows.rs`, ready for `calibox-core.exe` once Windows core support lands.

## Development

```bash
bun install
bun run dev          # Frontend dev server (port 1420)
bun run typecheck    # TypeScript check
bun run lint         # oxlint check
bun test             # Frontend unit tests
bun run build        # Production web bundle -> dist/
bun run tauri dev    # Launch Tauri desktop window
```

Use `bash scripts/build-sidecar.sh` to build or copy `calibox-core` into `src-tauri/binaries/` (uses `systemd-run --user --scope` resource limits on Linux).
