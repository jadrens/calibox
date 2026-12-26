# Calibox Desktop

Cross-platform desktop client for **`calibox-core`** on **Windows (x86_64)** and **Linux (x86_64)**, built with **Tauri v2 (Rust)** and **React 19**.

## Features

- **Overview**: Core power & outbound mode (`Rule` / `Global` / `Direct`), live traffic sparklines, System Proxy (`Manual` & `PAC` with automatic withdrawal on core stop or unexpected exit), Virtual Adapter (`TUN`), Exit IP probe, LAN endpoints, human-readable runtime notices, and multi-target connectivity check.
- **Proxies & Dialers**: Policy groups ordered by `GLOBAL.all`, Tab & List layouts, 3 card densities, `[tag]` group folding, `{tag}` relay variant folding, group/node latency testing, URLTest/Fallback unpin, per-node dialer override, and dedicated Dialers panel.
- **Profiles**: Subscription download & scheduled auto-update, local YAML import, automatic Clash / Xray / sing-box conversion (`calibox-core convert --from auto`), `calibox-core --check` validation, secret-redacted compiled `runtime.yaml` preview, and user-confirmed deep-link imports (`calibox://`, `clash://`, `flclash://`).
- **Rules & DNS**: Active route rules viewer, dynamic route rules CRUD with named slots, built-in DNS query tool, and DNS cache flush.
- **Connections**: Live WebSocket connection table with responsive column prioritization, per-connection speed/traffic/duration, detail inspection modal, one-click dynamic route rule creation, and confirmed close-all.
- **Capture & HTTPS MITM**: Live HTTP/HTTPS capture & MITM toggles, request/response/rewrite-diff/frames inspector, dynamic decrypted hosts & rewrite rules CRUD, and Root CA management.
- **Stats, Users & Logs**: Traffic breakdowns across outbounds, inbounds, applications, inbound users, and domains; user quota usage bars; live `/logs` stream and log file viewer.
- **Settings**: Language (`简体中文` / `English`), autostart, tray & lightweight mode, TUN & proxy settings, core overrides, GeoIP/GeoSite maintenance, local & WebDAV backup, and theme appearance.

## Platform Support

### Windows (`x86_64`)

- Full native Windows support powered by `calibox-core.exe`:
  - **System Proxy & Standard Routing**: Runs without Administrator privileges (`proxy.system-proxy`, `forward-icmp: direct` / adapter alias, `IN-INTERFACE`, `direct-lab` `tcp-oob`, per-process routing for current user, `perf.win`).
  - **Virtual Adapter (TUN)**: Uses official Wintun `0.14.1` amd64 `wintun.dll` (bundled alongside `calibox-core.exe` and verified by SHA-256 before loading) with `stack: smoltcp`, `iphlpapi` routes, and dynamic WFP DNS leak protection. (`stack: mixed` and `stack: system` are Linux/Android-only and hidden on Windows.)
  - **Fake-TCP & `syn-bait`**: Bundles unmodified `WinDivert.dll` and `WinDivert64.sys` (`WinDivert 2.2.2`) next to `calibox-core.exe` for `adtp-ftcp` and `direct-lab` `syn-bait`.
  - **Core-Only UAC Elevation**: The desktop UI always runs as a standard user. When Administrator privileges are needed (such as TUN or WinDivert), Calibox installs verified copies of `calibox-core.exe`, `wintun.dll`, WinDivert, and licenses into a dedicated `Program Files\Calibox Service` directory (or reuses a permission-verified `Program Files` installation directory without ever altering user directory permissions), locks ownership to `Administrators` with verified admin-only write ACLs and a dedicated `service-data` subdirectory, and allows clean one-click removal via **Settings → Remove Background Service** or uninstallation.
  - **Crash & Stop Safety**: OS system proxy settings are snapshotted before activation, withdrawn automatically whenever the core stops or exits, and guarded by an independent `--sysproxy-guard` watchdog process if the UI terminates abnormally.
- **Windows SmartScreen Notice**: Unsigned Windows builds (`-setup.exe` and `-portable.zip`) will trigger a Windows Defender SmartScreen prompt (*"Windows protected your PC"*) on first launch because they do not carry an EV/OV Authenticode signature. Verify the file's SHA-256 against `SHA256SUMS`, then click **More info → Run anyway** (or build with Authenticode signing variables configured).

### Linux (`x86_64`)

- Supports `.deb`, `.rpm`, and `.AppImage` distributions.
- **Capability Elevation (`setcap`)**: Grants `cap_net_admin,cap_net_bind_service,cap_net_raw` to `calibox-core` via `pkexec`. The `.deb` and `.rpm` packages keep the core in `/usr/lib/calibox/`. For an `.AppImage`, Calibox puts a root-owned copy in `~/.local/share/dev.calibox.desktop/core/`, checks its SHA-256 before granting capabilities and on every launch, and writes nothing to system directories. The UI never runs as `root`; starting it with `sudo` is refused.
- **Autostart & Tray**: Automatically rewrites ephemeral `/tmp/.mount_*` paths in `~/.config/autostart/*.desktop` to `$APPIMAGE`.

## Development

```bash
bun install
bun run dev          # Start Vite dev server
bun run typecheck    # TypeScript check
bun run lint         # oxlint check
bun test             # Frontend unit tests
bun run build        # Production web bundle -> dist/
```

Backend tests:

```bash
cargo test --manifest-path src-tauri/Cargo.toml
```

## Building Release Packages

`package.json` (`"version"`) is the single version source of truth across the frontend, `Cargo.toml` (`build.rs` check), `tauri.conf.json`, and release artifact filenames.

Both local builds and GitHub Actions CI use `scripts/build-release.sh` and output artifacts plus `SHA256SUMS` to `dist-release/`:

```bash
# Build Linux packages (deb, rpm, and AppImage when linuxdeploy/FUSE is available)
bash scripts/build-release.sh --platform linux --arch x86_64 --core-dir ../calibox-core

# Bundle a static core that does not depend on the build host's glibc version
CALIBOX_CORE_TARGET=x86_64-unknown-linux-musl \
  bash scripts/build-release.sh --platform linux --arch x86_64 --core-dir ../calibox-core

# Reuse an already-compiled calibox-core binary
bash scripts/build-release.sh --platform linux --arch x86_64 --core-dir ../calibox-core --use-existing-core

# Build Windows NSIS installer + portable zip (run on Windows x86_64 with MSVC + NASM + Python 3)
bash scripts/build-release.sh --platform windows --arch x86_64 --core-dir ../calibox-core
```

### Optional Release Signing Environment Variables

Builds succeed unsigned when no signing variables are set. When signing is configured, pass secrets exclusively via environment variables:

- `TAURI_SIGNING_PRIVATE_KEY` and optional `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`: Tauri bundle signing key.
- `WINDOWS_CERTIFICATE` and `WINDOWS_CERTIFICATE_PASSWORD` (or `WINDOWS_CERTIFICATE_THUMBPRINT`): Windows Authenticode signing certificate.
- Pass `--require-signing` to `scripts/build-release.sh` to fail fast if required signing environment variables are missing.

## License

Calibox Desktop and `calibox-core` are licensed under **GPL-3.0-or-later** (`LICENSE`). See `THIRD-PARTY-NOTICES.md` and bundled `licenses/` for WinDivert and Wintun license terms.
