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

文件名带 `-noncommercial` 的包另含 tsubasa 协议，**不可用于商业用途**；不需要 tsubasa 就选不带的。电脑上换另一种包时，先卸载原来的，设置会保留。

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

## 许可证

- calibox（`android/` 和 `desktop/`）：[MITNC-1.1](LICENSE)，全称 MIT + No Capture License。源码公开，但不属于 OSI 认可的开源许可证，其中列出了不获授权的对象。
- 安装包内的 [calibox-core](https://github.com/jadrens/calibox-core) 是独立运行的程序，采用 GPL-3.0-or-later；带 `-noncommercial` 的包中，tsubasa 部分采用 [PolyForm Noncommercial](https://polyformproject.org/licenses/noncommercial/1.0.0)。
- 第三方组件遵循各自的许可证。
