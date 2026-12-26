# Calibox

Android and desktop clients for [calibox-core](https://github.com/jadrens/calibox-core). [中文](README.md)

| Directory | Platforms | Built with | Documentation |
|---|---|---|---|
| [`android/`](android/) | Android 8.0+, arm64-v8a | Kotlin, C++ | [English](android/docs/en/README.md) · [中文](android/README.md) |
| [`desktop/`](desktop/) | Windows and Linux, x86_64 | Tauri 2, Rust, React | [English](desktop/README.md) |

## Building from source

Keep the core repository next to this one:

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

See each directory's README for required tools and other options.

## License

- `android/`: [MIT](android/LICENSE)
- `desktop/`: [GPL-3.0-or-later](desktop/LICENSE)
- calibox-core and third-party components keep their own licenses.
