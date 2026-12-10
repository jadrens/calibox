<p align="center">
  <img src="docs/assets/calibox-icon.svg" width="112" height="112" alt="calibox launcher icon">
</p>
<h1 align="center">calibox</h1>
<p align="center"><strong>A Mihomo client for Android (with or without root) and Windows.</strong></p>
<p align="center">
  <a href="https://github.com/jadrens/calibox/releases"><img src="https://img.shields.io/badge/GitHub-Releases-24292f" alt="GitHub Releases"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/android.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/android.yml/badge.svg?branch=main" alt="Android build"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/desktop-windows.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/desktop-windows.yml/badge.svg?branch=main" alt="Windows build"></a>
  <a href="#download-and-install"><img src="https://img.shields.io/badge/Android-8%2B%20%7C%20arm64--v8a-3DDC84" alt="Android 8.0 and newer, arm64-v8a"></a>
  <a href="#windows-desktop-client"><img src="https://img.shields.io/badge/Windows-x64-0078D4" alt="Windows x64"></a>
  <a href="#license"><img src="https://img.shields.io/badge/License-MIT-blue" alt="calibox: MIT"></a>
  <a href="#license"><img src="https://img.shields.io/badge/Mihomo%20core-GPL--3.0-blue" alt="Mihomo core: GPL-3.0"></a>
</p>
<p align="center"><a href="docs/zh/README.md">简体中文</a> · <a href="docs/technical-reference.md">Technical reference</a></p>

calibox pairs the Mihomo core with a native dashboard for managing profiles, switching proxies, and seeing what your connection is doing. Use Android's VPN on an unrooted device, or let the bundled `mihomod` daemon manage the core on a rooted device.

## Features

- **Two run modes:** VPN mode uses Android's `VpnService` and supports per-app routing. Root mode deploys the core and daemon from the app and uses the daemon to supervise them.
- **Profiles and subscriptions:** Import local YAML or load subscription URLs. Keep multiple profiles, configure request headers and a download proxy per subscription, and validate new content before replacing a profile.
- **Native dashboard:** Switch nodes, test latency, monitor live traffic, inspect or close active connections, and filter logs.
- **Android integration:** Control the service from the app, notification, Quick Settings tile, or home-screen widget. The UI is available in English and Simplified Chinese.

## Download and install

Requires **Android 8.0 (API 26) or later** on an **arm64-v8a** device.

1. Check [GitHub Releases](https://github.com/jadrens/calibox/releases) for a release APK. If none is available, download the `mihomod-arm64` artifact from a successful [Android workflow run](https://github.com/jadrens/calibox/actions/workflows/android.yml) and extract `mihomod-bridge.apk`. Workflow artifacts require signing in to GitHub and can expire. You can also [build from source](#build-from-source).
2. Open the APK to install it and allow installation from that source if Android prompts you. If updating an existing install, use an APK signed with the same key. Back up your profiles before uninstalling to switch signing keys.
3. Under **Settings → Service**, choose **VPN (no root)** or **Root (mihomod)**. In Root mode, grant root and select **Install / update kernel and daemon**.
4. Under **Dashboard → Profile**, import a YAML file or add a subscription URL. Start from **Overview** and approve Android's VPN request if you selected VPN mode.

## Build from source

The [Android workflow](.github/workflows/android.yml) uses JDK 21, Python 3.12, Go 1.27.3, Android SDK Platform 35, Build Tools 36.0.0, and NDK 30.0.16248370. Install CMake and Ninja as well, and make them available on your `PATH`. The first build needs network access.

```sh
git clone https://github.com/jadrens/calibox.git
cd calibox
sdkmanager 'platforms;android-35' 'build-tools;36.0.0' 'ndk;30.0.16248370'
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/30.0.16248370"
./build.sh
```

Set `ANDROID_HOME` to your Android SDK directory before running these commands. The build prepares the [pinned Mihomo source](payload.lock.json) with calibox's bridge, compiles the native components, and verifies the debug APK at `dist/mihomod-bridge.apk`. To install on a connected device with USB debugging enabled: `adb install -r dist/mihomod-bridge.apk`.

For a signed build, set `MIHOMOD_KEYSTORE`, `MIHOMOD_STORE_PASSWORD`, `MIHOMOD_KEY_ALIAS`, and `MIHOMOD_KEY_PASSWORD`, then run `./build.sh release`. Its output is `dist/mihomod-bridge-release.apk`.

```sh
bash tests/run.sh
./android/gradlew -p android :app:lintDebug --no-daemon
```

For the host tests, put the Kotlin 2.2.10 compiler (`kotlinc`) on your `PATH`. Run the Gradle lint command after generating the APK payload with `./build.sh`. For daemon configuration, profile storage and migration, and custom core builds, see the [technical reference](docs/technical-reference.md).

## Windows desktop client

[`desktop/`](desktop/) holds the calibox desktop client, built with Tauri 2, Rust, React and TypeScript. It runs the same Mihomo core as a sidecar and adds a system tray, system proxy and TUN switches, profiles, connections, logs and WebDAV backup.

- **Download:** open a successful [Windows workflow run](https://github.com/jadrens/calibox/actions/workflows/desktop-windows.yml) and download the `calibox-windows-x64` artifact, which contains the MSI and NSIS installers. TUN mode needs Administrator rights.
- **Build:** install Bun 1.4+, Rust stable and Python 3, then run:

```sh
cd desktop
bun install
bash scripts/build-sidecar.sh x86_64-pc-windows-msvc
bun run tauri build --target x86_64-pc-windows-msvc --config src-tauri/tauri.sidecar.conf.json --bundles msi,nsis
```

`build-sidecar.sh` downloads the pinned Mihomo release and checks its SHA-256. Set `FORKED_MIHOMO` to a Mihomo source directory to build the core with Go instead. See [`desktop/README.md`](desktop/README.md) for development commands.

## Technology and credits

- [`android/`](android/): native Kotlin UI and Android `VpnService`.
- [`daemon/`](daemon/): C++ service supervisor and VPN launcher, built with CMake and the Android NDK.
- [`desktop/`](desktop/): Tauri 2 desktop client (Rust backend, React and TypeScript UI).
- [`tools/core/`](tools/core/): Go bridge for the bundled Mihomo core, built from the [jadrens/mihomo](https://github.com/jadrens/mihomo) fork (`Alpha` branch).
- [FlClash](https://github.com/chen08209/FlClash) and [LibChecker](https://github.com/LibChecker/LibChecker) inspired parts of the interface. The cat-in-a-box artwork above comes from calibox's [Android launcher icon](android/app/src/main/res/drawable/ic_launcher_foreground.xml).

## License

- The bundled [Mihomo core is licensed under GPL-3.0](android/app/src/main/assets/licenses/mihomo-GPL-3.0.txt).
- All other calibox code in this repository, including the Android app and the desktop client, is licensed under the [MIT License](LICENSE). Third-party components retain their own licenses; see the [third-party notices and licenses](android/app/src/main/assets/licenses/).
