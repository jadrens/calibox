<p align="center">
  <img src="docs/assets/calibox-icon.svg" width="112" height="112" alt="calibox 启动器图标">
</p>
<h1 align="center">calibox</h1>
<p align="center"><strong>支持免 Root VPN 与 Root 守护进程模式的 calibox-core 原生 Android 客户端。</strong></p>
<p align="center">
  <a href="https://github.com/jadrens/calibox/releases"><img src="https://img.shields.io/badge/GitHub-Releases-24292f" alt="GitHub Releases"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/android.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/android.yml/badge.svg?branch=main" alt="Android build"></a>
  <a href="#下载与安装"><img src="https://img.shields.io/badge/Android-8%2B%20%7C%20arm64%20%7C%20x86__64-3DDC84" alt="Android 8.0 及以上，arm64 与 x86_64"></a>
  <a href="https://github.com/jadrens/calibox-core"><img src="https://img.shields.io/badge/Core-calibox--core-DEA584?logo=rust&logoColor=white" alt="calibox-core"></a>
  <a href="#许可证"><img src="https://img.shields.io/badge/License-MITNC--1.1-red" alt="calibox: MITNC-1.1"></a>
</p>
<p align="center"><a href="docs/en/README.md">English</a> · <a href="docs/zh/technical-reference.md">技术参考</a></p>

calibox 将 Rust 编写的 [calibox-core](https://github.com/jadrens/calibox-core) 内核与原生 Android 管理面板集成在同一个 App 中，用于管理订阅与配置、切换节点、查看实时流量、抓包与统计。未 Root 设备可使用 Android `VpnService` 免 Root 运行；已 Root 设备可由内置的 `caliboxd` 守护进程在 `/data/adb/calibox` 中以 Root 身份托管内核。

## 功能特性

- **双运行模式：**
  - **VPN（免 root）：**基于 Android `VpnService`，支持按应用分流与系统“始终开启的 VPN”。
  - **Root（caliboxd）：**从 App 内部署内核与 `caliboxd` 守护进程到 `/data/adb/calibox`，由守护进程监督与拉起。
- **配置与订阅：**支持导入本地 YAML、扫码导入和订阅链接，也可粘贴 `vless://` 等分享链接添加节点（会清除配置中的注释），管理多份配置并支持自动更新；可为每个订阅单独配置请求头和下载代理，支持 WebDAV 备份，并在新内容校验通过后才替换当前配置。
- **原生管理面板：**节点切换、延迟测试、运行时覆写、实时流量图表、活跃连接查看与关闭、前置跳板切换、动态分流规则编辑、入站用户流量与配额，以及日志筛选。
- **抓包与流量统计：**内置 HTTP/HTTPS 抓包查看（概览/头、报文体、重写对比、数据帧）与按应用/维度统计面板。
- **Android 系统集成：**支持从 App、通知栏、快捷设置磁贴与桌面小组件控制服务；内置 STUN 与出口 IP 检测；界面支持简体中文和英文。

## 下载与安装

设备需运行 **Android 8.0（API 26）或更高版本**，处理器为 **arm64-v8a** 或 **x86_64**。

1. 前往 [GitHub Releases](https://github.com/jadrens/calibox/releases) 下载 APK，或[从源码构建](#从源码构建)。
2. 安装 APK；若系统提示，请允许当前来源安装应用。覆盖升级要求 APK 使用与已安装版本相同的签名；如需卸载后更换签名，请先备份配置。
3. 在 **设置 → 服务** 中选择 **VPN（免 root）** 或 **Root（caliboxd）**。使用 Root 模式时，授予 Root 权限并执行安装/更新内核与守护进程。
4. 在 **仪表盘 → 配置** 中导入 YAML 文件、扫码或添加订阅链接，然后在 **概览** 启动服务；VPN 模式下按系统提示授予 VPN 权限。

## 从源码构建

构建需要 JDK 21、Python 3.12、带 `aarch64-linux-android` target 的 Rust 工具链、Android SDK Platform 35、Build Tools 36.0.0、Android NDK、CMake 与 Ninja，并将它们加入 `PATH`。首次构建需要联网。

[tools/build_core.py](tools/build_core.py) 默认从本仓库旁边的 `calibox-core` 目录读取 Rust 内核源码；如需指定其他路径，可先单独运行 `python3 tools/build_core.py --source <calibox-core路径>`：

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

`./build.sh` 会准备载荷、编译 `caliboxd` 与 `calibox-vpn-exec` 原生组件，并打包校验调试版 APK，输出到 `dist/calibox.apk`。连接开启 USB 调试的设备后可执行 `adb install -r dist/calibox.apk` 安装。

如需构建签名版，请设置 `CALIBOX_KEYSTORE`、`CALIBOX_STORE_PASSWORD`、`CALIBOX_KEY_ALIAS` 和 `CALIBOX_KEY_PASSWORD` 后运行 `./build.sh release`，输出到 `dist/calibox-release.apk`。

```sh
bash tests/run.sh
./android/gradlew -p android :app:lintDebug --no-daemon
```

运行宿主机测试需在 `PATH` 中提供 Kotlin 编译器（`kotlinc`）；请先运行 `./build.sh` 生成 APK 载荷后再执行 Gradle Lint。更多关于守护进程配置、存储迁移与历史说明，请见[技术参考](docs/zh/technical-reference.md)。

## 技术栈与致谢

- [`android/`](android/)：原生 Kotlin 界面与 Android `VpnService`。
- [`daemon/`](daemon/)：C++ 守护进程 `caliboxd` 与 VPN 启动器 `calibox-vpn-exec`，使用 CMake 与 Android NDK 构建。
- [`tools/`](tools/)：载荷准备、APK 校验以及 [jadrens/calibox-core](https://github.com/jadrens/calibox-core) Android 内核交叉编译脚本。
- 部分界面设计参考了 [FlClash](https://github.com/chen08209/FlClash) 和 [LibChecker](https://github.com/LibChecker/LibChecker)。页首猫盒图标来自本项目的 [Android 启动器图标](android/app/src/main/res/drawable/ic_launcher_foreground.xml)。

## 许可证

- 本仓库中的 calibox 代码采用 [MITNC-1.1 许可证](../LICENSE)。
- 第三方组件保留各自原有许可证，详见[第三方声明与许可证](android/app/src/main/assets/licenses/)。
- 内置的 [calibox-core](https://github.com/jadrens/calibox-core) 内核是独立程序，采用 GPL-3.0-or-later。
