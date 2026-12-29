# Calibox

Android and desktop clients for [calibox-core](https://github.com/jadrens/calibox-core). [中文](README.md)

| Directory | Platforms | Built with | Documentation |
|---|---|---|---|
| [`android/`](android/) | Android 8.0+, arm64 and x86_64 | Kotlin, C++ | [English](android/docs/en/README.md) · [中文](android/README.md) |
| [`desktop/`](desktop/) | Windows and Linux, x86_64 and arm64 | Tauri 2, Rust, React | [English](desktop/README.md) |

## Downloads

| System | Processor | File |
|---|---|---|
| Ubuntu 22.04+, Debian 12+ | x86_64, arm64 | `.deb` |
| Fedora, openSUSE | x86_64, arm64 | `.rpm` |
| Other Linux (glibc 2.35+) | x86_64, arm64 | `.AppImage` |
| Windows 10/11 | x86_64, arm64 | `-setup.exe`, or `-portable.zip` without installation |
| Android 8.0+ | arm64, x86_64 | `.apk` |

Packages with `-noncommercial` in their name also contain the tsubasa protocol and **must not be used commercially**. Take the others unless you need tsubasa. On a computer, remove one kind before you install the other. Your settings stay.

The files are on the [Releases](https://github.com/jadrens/calibox/releases) page. Check them with `SHA256SUMS`, or run `gh attestation verify <file> -R jadrens/calibox` to confirm that this repository built them.

The Windows files are not signed, so SmartScreen warns on first start. `adtp-ftcp` and `syn-bait` do not work on Windows arm64, because WinDivert has no arm64 driver.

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

- calibox (`android/` and `desktop/`): [MITNC-1.1](LICENSE), the MIT + No Capture License. The source is available, but this is not an OSI-approved open source license: it names parties that get no rights.
- [calibox-core](https://github.com/jadrens/calibox-core) in the packages is a separate program under GPL-3.0-or-later. In packages with `-noncommercial`, the tsubasa part is under [PolyForm Noncommercial](https://polyformproject.org/licenses/noncommercial/1.0.0).
- Third-party components keep their own licenses.
