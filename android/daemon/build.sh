#!/usr/bin/env bash
set -euo pipefail

native_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
project_root="$(cd -- "$native_root/.." && pwd)"
ndk_root="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk_root" && -f /opt/android-ndk/build/cmake/android.toolchain.cmake ]]; then
    ndk_root=/opt/android-ndk
fi

if [[ -z "$ndk_root" ]]; then
    printf '请安装 Android NDK，或设置 ANDROID_NDK_HOME（或 ANDROID_NDK_ROOT）为 NDK 目录。\n' >&2
    exit 1
fi

toolchain="$ndk_root/build/cmake/android.toolchain.cmake"
if [[ ! -f "$toolchain" ]]; then
    printf '找不到 Android NDK CMake 工具链：%s\n' "$toolchain" >&2
    exit 1
fi

ndk_readelf=''
for candidate in "$ndk_root"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
    if [[ -x "$candidate" ]]; then
        ndk_readelf="$candidate"
        break
    fi
done
if [[ -z "$ndk_readelf" ]]; then
    printf 'Android NDK 中找不到可执行的 llvm-readelf。\n' >&2
    exit 1
fi

build_dir="$native_root/build/arm64-v8a"
mkdir -p "$project_root/dist"

cmake -S "$native_root" -B "$build_dir" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$toolchain" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release

# caliboxd runs as root from /data/adb/calibox; calibox-vpn-exec is bundled into the APK for VPN mode.
cmake --build "$build_dir" --target caliboxd calibox-vpn-exec --parallel 12

for target in caliboxd calibox-vpn-exec; do
    artifact="$build_dir/$target"
    destination="$project_root/dist/$target"
    if [[ ! -f "$artifact" ]]; then
        printf '构建完成但没有找到产物：%s\n' "$artifact" >&2
        exit 1
    fi

    elf_header="$(LC_ALL=C "$ndk_readelf" -h "$artifact")"
    elf_program="$(LC_ALL=C "$ndk_readelf" -l "$artifact")"
    if [[ ! "$elf_header" =~ Machine:[[:space:]]*AArch64 ]] ||
       [[ "$elf_program" != *'/system/bin/linker64'* ]]; then
        printf '产物不是 Android ARMv8-A (AArch64) 可执行文件；不会写入 dist/%s。\n' "$target" >&2
        exit 1
    fi

    staged="$build_dir/$target.staged"
    install -m 755 "$artifact" "$staged"
    mv -f "$staged" "$destination"
    printf '已生成 %s（Android arm64-v8a，Bionic）。\n' "$destination"
done
