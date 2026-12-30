<p align="center">
  <img src="../assets/calibox-icon.svg" width="112" height="112" alt="calibox launcher icon">
</p>
<h1 align="center">calibox</h1>
<p align="center"><strong>A native Android client for calibox-core, with no-root VPN and root daemon modes.</strong></p>
<p align="center">
  <a href="https://github.com/jadrens/calibox/releases"><img src="https://img.shields.io/badge/GitHub-Releases-24292f" alt="GitHub Releases"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/android.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/android.yml/badge.svg?branch=main" alt="Android build"></a>
  <a href="#download-and-install"><img src="https://img.shields.io/badge/Android-8%2B%20%7C%20arm64%20%7C%20x86__64-3DDC84" alt="Android 8.0 and newer, arm64 and x86_64"></a>
  <a href="https://github.com/jadrens/calibox-core"><img src="https://img.shields.io/badge/Core-calibox--core-DEA584?logo=rust&logoColor=white" alt="calibox-core"></a>
  <a href="#license"><img src="https://img.shields.io/badge/License-MITNC--1.1-red" alt="calibox: MITNC-1.1"></a>
</p>
<p align="center"><a href="../../README.md">简体中文</a> · <a href="../technical-reference.md">Technical reference</a></p>

calibox pairs the Rust [calibox-core](https://github.com/jadrens/calibox-core) engine with a native Android dashboard for managing profiles, switching nodes, monitoring live traffic, inspecting captures, and viewing statistics. Run without root via Android's `VpnService`, or let the bundled `caliboxd` daemon supervise the core under `/data/adb/calibox` on a rooted device.

## Features

- **Two run modes:**
  - **VPN (no root):** uses Android's `VpnService`, supports per-app routing and system Always-on VPN.
  - **Root (caliboxd):** deploys the core and `caliboxd` daemon to `/data/adb/calibox` from the app and supervises them as root.
- **Profiles and subscriptions:** import local YAML, scan QR codes, paste share links such as `vless://` to add nodes (this removes the comments of the profile), or add subscription URLs with automatic updates, per-subscription headers and download proxy, WebDAV backup, and validation before replacing an active profile.
- **Native dashboard:** switch nodes, test latency, apply runtime overrides, monitor live traffic charts, inspect or close active connections, change dialer hops, edit dynamic routing rules, see inbound users' traffic and quota, and filter logs.
- **Capture and statistics:** built-in HTTP/HTTPS capture inspection (overview/headers, body, rewrite diff, frames) and traffic statistics views.
- **Android integration:** control the service from the app, notification, Quick Settings tile, or home-screen widget; includes STUN and exit IP checks. UI is available in Simplified Chinese and English.

## Download and install

Requires **Android 8.0 (API 26) or later** on an **arm64-v8a** or **x86_64** device.

1. Download an APK from [GitHub Releases](https://github.com/jadrens/calibox/releases), or [build from source](#build-from-source).
2. Install the APK and allow installation from that source if prompted. Updates require the same signing key; back up your profiles before uninstalling to switch keys.
3. Under **Settings → Service**, choose **VPN (no root)** or **Root (caliboxd)**. In Root mode, grant root and install/update the core and daemon.
4. Under **Dashboard → Profile**, import a YAML file, scan a QR code, or add a subscription URL, then start from **Overview** and approve Android's VPN prompt if using VPN mode.

## Build from source

Building requires JDK 21, Python 3.12, Rust with the `aarch64-linux-android` target, Android SDK Platform 35, Build Tools 36.0.0, Android NDK, CMake, and Ninja on your `PATH`. The first build requires network access.

[`tools/build_core.py`](../../tools/build_core.py) expects the `calibox-core` checkout next to this repository by default; pass `--source` to point it elsewhere:

```sh
git clone https://github.com/jadrens/calibox-core.git
git clone https://github.com/jadrens/calibox.git
cd calibox/android
sdkmanager 'platforms;android-35' 'build-tools;36.0.0'
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/<version>"
python3 tools/build_core.py --source ../../calibox-core
./build.sh
```

`./build.sh` prepares the payload, compiles `caliboxd` and `calibox-vpn-exec`, and packages and verifies the debug APK at `dist/calibox.apk`. Install it on a device with USB debugging enabled via `adb install -r dist/calibox.apk`.

For a signed release build, set `CALIBOX_KEYSTORE`, `CALIBOX_STORE_PASSWORD`, `CALIBOX_KEY_ALIAS`, and `CALIBOX_KEY_PASSWORD`, then run `./build.sh release` (outputs `dist/calibox-release.apk`).

```sh
bash tests/run.sh
./android/gradlew -p android :app:lintDebug --no-daemon
```

Host tests require the Kotlin compiler (`kotlinc`) on your `PATH`. Run `./build.sh` first so the APK payload exists before running Gradle lint. See the [technical reference](../technical-reference.md) for daemon configuration, storage migration, and historical notes.

## Technology and credits

- [`android/`](../../android/): native Kotlin UI and Android `VpnService`.
- [`daemon/`](../../daemon/): C++ daemon `caliboxd` and VPN launcher `calibox-vpn-exec`, built with CMake and the Android NDK.
- [`tools/`](../../tools/): payload staging, APK verification, and the [jadrens/calibox-core](https://github.com/jadrens/calibox-core) Android cross-build script.
- [FlClash](https://github.com/chen08209/FlClash) and [LibChecker](https://github.com/LibChecker/LibChecker) inspired parts of the interface. The cat-in-a-box artwork comes from calibox's [Android launcher icon](../../android/app/src/main/res/drawable/ic_launcher_foreground.xml).

## License

- calibox code in this repository is licensed under [MITNC-1.1](../../../LICENSE).
- Third-party components retain their own licenses; see the [third-party notices and licenses](../../android/app/src/main/assets/licenses/).
- The bundled [calibox-core](https://github.com/jadrens/calibox-core) binary follows its upstream repository licensing terms.
