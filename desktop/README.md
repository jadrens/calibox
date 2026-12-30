# Calibox Desktop

Cross-platform desktop client for **`calibox-core`** on **Windows** and **Linux** (x86_64 and arm64), built with **Tauri v2 (Rust)** and **React 19**.

## Features

- **Sidebar**: Start, stop and retry, system proxy, TUN and `Rule` / `Global` / `Direct` stay visible on every page. If the core fails to start or exits unexpectedly after automatic retry attempts, Home shows the reason and you can retry right away.
- **Home**: Live traffic, policy groups, runtime notices, exit IP and connectivity check, proxy addresses.
- **Nodes**: Expandable group cards in two columns, node tiles with flags, `[tag]` group drawers, `{tag}` relay folding, latency tests, per-node front hops.
- **Profiles**: Subscriptions with scheduled updates, local files, automatic Clash / Xray / sing-box conversion, nodes from pasted share links such as `vless://` (this removes the comments of the profile), validation, preview of the compiled profile with secrets removed, and `calibox://`, `clash://`, `flclash://` links that ask before importing.
- **Connections, Rules, Logs, Statistics**: Sortable live connections, active and added route rules, DNS query, live and file logs (with automatic 10 MiB live rotation), traffic by node, app, domain, inbound and user.
- **Capture**: HTTP/HTTPS capture and decryption, rewrite rules, root CA.
- **Settings**: Language, silent login autostart to the tray, system proxy (address and port, or PAC), TUN, core options, geodata, local and WebDAV backup, theme.

## Leaving the Window

Choose what the close button does under **Settings → General**. The same actions are in the tray menu and at the bottom of the sidebar.

| Mode | Window | Desktop app | Core |
|------|--------|-------------|------|
| Hide to tray | Kept in memory | Running | Running |
| Light mode (default) | Closed, its memory is freed | Running in the tray | Running |
| Detached mode | Closed | Fully quits | Running |
| Quit | Closed | Fully quits | Stopped |

After detached mode, opening the app again takes over the running core. While detached, subscriptions are not updated, PAC is replaced by address and port, and the system proxy stays set after a reboot until the app is opened.

## Platform Support

### Windows

- Full native Windows support powered by `calibox-core.exe`:
  - **System Proxy & Standard Routing**: Runs without Administrator privileges (`proxy.system-proxy`, `forward-icmp: direct` / adapter alias, `IN-INTERFACE`, `direct-lab` `tcp-oob`, per-process routing for current user, `perf.win`).
  - **Virtual Adapter (TUN)**: Uses official Wintun `0.14.1` amd64 `wintun.dll` (bundled alongside `calibox-core.exe` and verified by SHA-256 before loading) with `stack: smoltcp`, `iphlpapi` routes, and dynamic WFP DNS leak protection. (`stack: mixed` and `stack: system` are Linux/Android-only and hidden on Windows.)
  - **Fake-TCP & `syn-bait`**: Bundles unmodified `WinDivert.dll` and `WinDivert64.sys` (`WinDivert 2.2.2`) next to `calibox-core.exe` for `adtp-ftcp` and `direct-lab` `syn-bait`.
  - **Core-Only UAC Elevation**: The desktop UI always runs as a standard user. When Administrator privileges are needed (such as TUN or WinDivert), Calibox installs verified copies of `calibox-core.exe`, `wintun.dll`, WinDivert, and licenses into a dedicated `Program Files\Calibox Service` directory (or reuses a permission-verified `Program Files` installation directory without ever altering user directory permissions), locks ownership to `Administrators` with verified admin-only write ACLs and a dedicated `service-data` subdirectory, and allows clean one-click removal via **Settings → Remove Background Service** or uninstallation.
  - **Crash & Stop Safety**: OS system proxy settings are snapshotted before activation, withdrawn automatically whenever the core stops or exits unexpectedly, and guarded by an independent `--sysproxy-guard` watchdog process if the UI terminates abnormally. Unexpected core exits automatically retry with stepped backoff and surface the error if retries are exhausted.
- **Windows SmartScreen Notice**: Unsigned Windows builds (`-setup.exe` and `-portable.zip`) will trigger a Windows Defender SmartScreen prompt (*"Windows protected your PC"*) on first launch because they do not carry an EV/OV Authenticode signature. Verify the file's SHA-256 against `SHA256SUMS`, then click **More info → Run anyway** (or build with Authenticode signing variables configured).

### Linux

- Supports `.deb`, `.rpm`, and `.AppImage` distributions.
- **Capability Elevation (`setcap`)**: Grants `cap_net_admin,cap_net_bind_service,cap_net_raw` to `calibox-core` via `pkexec`. The `.deb` and `.rpm` packages keep the core in `/usr/lib/calibox/`. For an `.AppImage`, Calibox puts a root-owned copy in `~/.local/share/dev.calibox.desktop/core/`, checks its SHA-256 before granting capabilities and on every launch, and writes nothing to system directories. The UI never runs as `root`; starting it with `sudo` is refused.
- **Autostart & Tray**: Login autostart launches silently into the system tray (`--autostart`) without flashing the window, and automatically rewrites ephemeral `/tmp/.mount_*` paths in `~/.config/autostart/*.desktop` to `$APPIMAGE`.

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

`package.json` (`"version"`) sets the package version and must match `Cargo.toml` (`build.rs` check). Release file names use the repository `VERSION` file, for example `alpha-0.1.0`, whose number must match `package.json`.

Run these from `desktop/`. Both local builds and GitHub Actions use `scripts/build-release.sh` and output artifacts plus `SHA256SUMS` to `dist-release/`:

```bash
# Build Linux packages (deb, rpm, and AppImage when linuxdeploy/FUSE is available)
bash scripts/build-release.sh --platform linux --arch x86_64 --core-dir ../../calibox-core

# Bundle a static core that does not depend on the build host's glibc version
CALIBOX_CORE_TARGET=x86_64-unknown-linux-musl \
  bash scripts/build-release.sh --platform linux --arch x86_64 --core-dir ../../calibox-core

# Reuse an already-compiled calibox-core binary
bash scripts/build-release.sh --platform linux --arch x86_64 --core-dir ../../calibox-core --use-existing-core

# Build Windows installer + portable zip (run on Windows x86_64 with MSVC + NASM + Python 3 + Inno Setup 7, see tools/install-inno-setup.ps1)
bash scripts/build-release.sh --platform windows --arch x86_64 --core-dir ../../calibox-core

# Use a published core (--arch x86_64 or arm64), as the releases do
python3 ../tools/fetch-core.py linux-arm64 /tmp/core
bash scripts/build-release.sh --platform linux --arch arm64 --core-package /tmp/core
```

### Optional Release Signing Environment Variables

Builds succeed unsigned when no signing variables are set. When signing is configured, pass secrets exclusively via environment variables:

- `TAURI_SIGNING_PRIVATE_KEY` and optional `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`: Tauri bundle signing key.
- `WINDOWS_CERTIFICATE` and `WINDOWS_CERTIFICATE_PASSWORD` (or `WINDOWS_CERTIFICATE_THUMBPRINT`): Windows Authenticode signing certificate.
- Pass `--require-signing` to `scripts/build-release.sh` to fail fast if required signing environment variables are missing.

## License

Calibox Desktop is licensed under [MITNC-1.1](../LICENSE). `calibox-core` in the packages is a separate program under **GPL-3.0-or-later**. See `THIRD-PARTY-NOTICES.md` and bundled `licenses/` for WinDivert and Wintun license terms.
