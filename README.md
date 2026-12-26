<p align="center">
  <img src="android/docs/assets/calibox-icon.svg" width="112" height="112" alt="Calibox">
</p>
<h1 align="center">Calibox</h1>
<p align="center"><strong><a href="https://github.com/jadrens/calibox-core">calibox-core</a> 的 Android 与桌面客户端。</strong></p>
<p align="center">
  <a href="https://github.com/jadrens/calibox/actions/workflows/android.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/android.yml/badge.svg?branch=main" alt="Android"></a>
  <a href="https://github.com/jadrens/calibox/actions/workflows/desktop.yml"><img src="https://github.com/jadrens/calibox/actions/workflows/desktop.yml/badge.svg?branch=main" alt="Desktop"></a>
</p>
<p align="center"><a href="README.en.md">English</a></p>

| 目录 | 平台 | 技术 | 说明 |
|---|---|---|---|
| [`android/`](android/) | Android 8.0+，arm64、x86_64 | Kotlin、C++ | [中文](android/README.md) · [English](android/docs/en/README.md) |
| [`desktop/`](desktop/) | Windows、Linux，x86_64、arm64 | Tauri 2、Rust、React | [English](desktop/README.md) |

## 下载

| 系统 | 处理器 | 文件 |
|---|---|---|
| Ubuntu 22.04+、Debian 12+ | x86_64、arm64 | `.deb` |
| Fedora、openSUSE | x86_64、arm64 | `.rpm` |
| 其他 Linux（glibc 2.35+） | x86_64、arm64 | `.AppImage` |
| Windows 10/11 | x86_64、arm64 | `-setup.exe`，或免安装的 `-portable.zip` |
| Android 8.0+ | arm64、x86_64 | `.apk` |

文件在 [Releases](https://github.com/jadrens/calibox/releases) 页面。`SHA256SUMS` 用于校验，也可以用 `gh attestation verify <文件> -R jadrens/calibox` 确认文件由本仓库构建。

Windows 安装包没有签名，首次运行会出现 SmartScreen 提示。Windows arm64 不支持 `adtp-ftcp` 和 `syn-bait`，因为 WinDivert 没有 arm64 驱动。

## 从源码构建

把内核仓库放在本仓库旁边：

```sh
git clone https://github.com/jadrens/calibox-core.git
git clone https://github.com/jadrens/calibox.git
cd calibox
```

```sh
cd android && ./build.sh
```

```sh
cd desktop && bun install && bash scripts/build-release.sh --platform linux --arch x86_64
```

所需工具与其他选项见各目录的 README。

## 发布

1. 先发布 calibox-core，把它的 `SHA256SUMS` 复制到 `core.sha256`。
2. 修改 `VERSION`，数字部分要与 `desktop/package.json` 和 `desktop/src-tauri/Cargo.toml` 一致。
3. 推送与 `VERSION` 同名的标签。[release.yml](.github/workflows/release.yml) 会构建并测试全部安装包，全部通过后发布。

## 许可证

- calibox（`android/` 和 `desktop/`）：[MITNC-1.1](LICENSE)，全称 MIT + No Capture License。源码公开，但不属于 OSI 认可的开源许可证，其中列出了不获授权的对象。
- 安装包内的 [calibox-core](https://github.com/jadrens/calibox-core) 是独立运行的程序，采用 GPL-3.0-or-later。
- 第三方组件遵循各自的许可证。
