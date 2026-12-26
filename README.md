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
| [`android/`](android/) | Android 8.0+，arm64-v8a | Kotlin、C++ | [中文](android/README.md) · [English](android/docs/en/README.md) |
| [`desktop/`](desktop/) | Windows、Linux，x86_64 | Tauri 2、Rust、React | [English](desktop/README.md) |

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

- `android/`：[MIT](android/LICENSE)
- `desktop/`：[GPL-3.0-or-later](desktop/LICENSE)
- calibox-core 与第三方组件遵循各自的许可证。
