<p align="center">
  <img src="../assets/calibox-icon.svg" width="112" height="112" alt="calibox 启动器图标">
</p>
<h1 align="center">calibox</h1>
<p align="center"><strong>支持 Android（免 Root 与 Root 模式）和 Windows 的 Mihomo 客户端。</strong></p>
<p align="center">
  <a href="https://github.com/jadrens/calibox/releases"><img src="https://img.shields.io/badge/GitHub-Releases-24292f" alt="GitHub 发布页"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/android.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/android.yml/badge.svg?branch=main" alt="Android 构建"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/desktop-windows.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/desktop-windows.yml/badge.svg?branch=main" alt="Windows 构建"></a>
  <a href="#下载与安装"><img src="https://img.shields.io/badge/Android-8%2B%20%7C%20arm64--v8a-3DDC84" alt="Android 8.0 及以上，arm64-v8a"></a>
  <a href="#windows-桌面客户端"><img src="https://img.shields.io/badge/Windows-x64-0078D4" alt="Windows x64"></a>
  <a href="#许可证"><img src="https://img.shields.io/badge/License-MIT-blue" alt="calibox：MIT"></a>
  <a href="#许可证"><img src="https://img.shields.io/badge/Mihomo%20core-GPL--3.0-blue" alt="Mihomo 内核：GPL-3.0"></a>
</p>
<p align="center"><a href="../../README.md">English</a> · <a href="technical-reference.md">技术参考</a></p>

calibox 将 Mihomo 内核与原生管理面板集成在一个 App 中，方便管理订阅和配置、切换节点、查看流量。未 Root 的设备可使用 Android VPN；已 Root 的设备可由内置的 `mihomod` 守护进程管理内核。

## 功能

- **两种运行模式：**免 Root 模式使用 Android `VpnService`，支持按应用分流；Root 模式可在 App 内部署内核和守护进程，由守护进程管理服务。
- **配置与订阅：**支持导入本地 YAML 或添加订阅链接，保存多份配置，为每个订阅单独设置请求头和下载代理；新内容校验通过后才会替换配置。
- **原生面板：**切换节点、测试延迟、查看实时流量、查看或关闭连接，以及筛选日志。
- **系统集成：**可从 App、通知、快捷设置磁贴或桌面小组件控制服务。界面支持简体中文和英语。

## 下载与安装

设备须运行 **Android 8.0（API 26）或更高版本**，并支持 **arm64-v8a**。

1. 到 [GitHub Releases](https://github.com/jadrens/calibox/releases) 查看是否有发布版 APK。若暂未发布，可从 [Android 构建记录](https://github.com/jadrens/calibox/actions/workflows/android.yml) 中选择一次成功的构建，下载 `mihomod-arm64` 产物并解压出 `mihomod-bridge.apk`。下载构建产物需登录 GitHub，产物也可能过期；你也可以[从源码构建](#从源码构建)。
2. 打开 APK 安装；若系统提示，请允许当前来源安装应用。覆盖升级要求 APK 使用与已安装版本相同的签名。若要通过卸载切换签名，请先备份配置。
3. 在 **设置 → 服务** 中选择 **VPN（免 root）** 或 **Root（mihomod）**。使用 Root 模式时，授予 Root 权限并点击 **安装 / 更新内核与守护进程**。
4. 在 **仪表盘 → 配置** 中导入 YAML 文件或添加订阅链接。在 **概览** 启动服务；使用 VPN 模式时，按系统提示授予 VPN 权限。

## 从源码构建

[Android 构建流程](../../.github/workflows/android.yml) 使用 JDK 21、Python 3.12、Go 1.27.3、Android SDK Platform 35、Build Tools 36.0.0 和 NDK 30.0.16248370。还需安装 CMake 和 Ninja，并确保两者都在 `PATH` 中。首次构建需要联网。

```sh
git clone https://github.com/jadrens/calibox.git
cd calibox
sdkmanager 'platforms;android-35' 'build-tools;36.0.0' 'ndk;30.0.16248370'
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/30.0.16248370"
./build.sh
```

运行上述命令前，请将 `ANDROID_HOME` 设置为 Android SDK 目录。构建脚本会准备并校验[固定版本的 Mihomo 源码](../../payload.lock.json)，加入 calibox 的桥接代码，编译原生组件，最后打包并验证调试 APK，输出到 `dist/mihomod-bridge.apk`。设备连接电脑并启用 USB 调试后，可运行 `adb install -r dist/mihomod-bridge.apk` 安装。

如需构建签名版，请设置 `MIHOMOD_KEYSTORE`、`MIHOMOD_STORE_PASSWORD`、`MIHOMOD_KEY_ALIAS` 和 `MIHOMOD_KEY_PASSWORD`，再运行 `./build.sh release`。输出文件为 `dist/mihomod-bridge-release.apk`。

```sh
bash tests/run.sh
./android/gradlew -p android :app:lintDebug --no-daemon
```

宿主机测试需要将 Kotlin 2.2.10 编译器（`kotlinc`）加入 `PATH`。请先运行 `./build.sh` 生成 APK 所需文件，再运行 Gradle Lint。守护进程配置、配置文件存储与迁移、自定义内核构建等说明见[技术参考](technical-reference.md)。

## Windows 桌面客户端

[`desktop/`](../../desktop/) 是 calibox 桌面客户端，使用 Tauri 2、Rust、React 和 TypeScript 构建。它以 sidecar 方式运行同一个 Mihomo 内核，并提供系统托盘、系统代理与 TUN 开关、配置管理、连接、日志和 WebDAV 备份。

- **下载：**在 [Windows 构建记录](https://github.com/jadrens/calibox/actions/workflows/desktop-windows.yml) 中选择一次成功的构建，下载 `calibox-windows-x64` 产物，里面有 MSI 和 NSIS 安装包。TUN 模式需要管理员权限。
- **构建：**安装 Bun 1.4+、Rust stable 和 Python 3，然后运行：

```sh
cd desktop
bun install
bash scripts/build-sidecar.sh x86_64-pc-windows-msvc
bun run tauri build --target x86_64-pc-windows-msvc --config src-tauri/tauri.sidecar.conf.json --bundles msi,nsis
```

`build-sidecar.sh` 会下载固定版本的 Mihomo 发布文件并校验 SHA-256；如需用 Go 从源码编译内核，请把 `FORKED_MIHOMO` 设为 Mihomo 源码目录。开发命令见 [`desktop/README.md`](../../desktop/README.md)。

## 技术栈与致谢

- [`android/`](../../android/)：Kotlin 原生界面与 Android `VpnService`。
- [`daemon/`](../../daemon/)：C++ 服务守护进程与 VPN 启动器，使用 CMake 和 Android NDK 构建。
- [`desktop/`](../../desktop/)：Tauri 2 桌面客户端（Rust 后端，React 与 TypeScript 界面）。
- [`tools/core/`](../../tools/core/)：为内置 Mihomo 内核（基于 [jadrens/mihomo](https://github.com/jadrens/mihomo) 分支 `Alpha` 构建）提供的 Go 桥接代码。
- 部分界面设计参考了 [FlClash](https://github.com/chen08209/FlClash) 和 [LibChecker](https://github.com/LibChecker/LibChecker)。页首的猫盒图案来自 calibox 的 [Android 启动器图标](../../android/app/src/main/res/drawable/ic_launcher_foreground.xml)。

## 许可证

- 内置 [Mihomo 内核采用 GPL-3.0 许可证](../../android/app/src/main/assets/licenses/mihomo-GPL-3.0.txt)。
- 本仓库其余 calibox 自有代码（包括 Android App 和桌面客户端）均采用 [MIT 许可证](../../LICENSE)。第三方组件保留各自的许可证，详见[第三方声明与许可证](../../android/app/src/main/assets/licenses/)。
