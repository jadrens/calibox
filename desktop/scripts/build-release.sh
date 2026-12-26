#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ -z "${CALIBOX_CORE_DIR:-}" ]]; then
  for candidate in \
    "${ROOT_DIR}/../calibox-core" \
    "${ROOT_DIR}/../../calibox-core" \
    "${ROOT_DIR}/../../../calibox-core/worktree/main-merge" \
    "${ROOT_DIR}/../../../calibox-core"; do
    if [[ -f "${candidate}/Cargo.toml" ]]; then
      CALIBOX_CORE_DIR="${candidate}"
      break
    fi
  done
fi
CORE_DIR="${CALIBOX_CORE_DIR:-${ROOT_DIR}/../../calibox-core}"
DIST_RELEASE_DIR="${ROOT_DIR}/dist-release"
LICENSES_DIR="${ROOT_DIR}/src-tauri/resources/licenses"
WIN_DRIVER_DIR="${ROOT_DIR}/src-tauri/resources/windows-driver"
CARGO_JOBS="${CARGO_BUILD_JOBS:-2}"

PLATFORM=""
ARCH="x86_64"
CORE_PACKAGE=""
USE_EXISTING_CORE=0
REQUIRE_SIGNING=0
STRICT_APPIMAGE=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --platform)
      PLATFORM="$2"
      shift 2
      ;;
    --arch)
      ARCH="$2"
      shift 2
      ;;
    --core-dir)
      CORE_DIR="$2"
      shift 2
      ;;
    --core-package)
      CORE_PACKAGE="$2"
      shift 2
      ;;
    --use-existing-core)
      USE_EXISTING_CORE=1
      shift
      ;;
    --require-signing)
      REQUIRE_SIGNING=1
      shift
      ;;
    --strict-appimage)
      STRICT_APPIMAGE=1
      shift
      ;;
    -h|--help)
      cat <<'EOF'
Usage: bash scripts/build-release.sh [options]

Options:
  --platform <linux|windows|windows-portable>  Target platform (defaults to current host OS)
  --arch <x86_64|arm64>                        Target architecture (default: x86_64)
  --core-dir <path>                            Path to calibox-core checkout
  --core-package <path>                        Unpacked calibox-core release for the target, instead of building the core
  --use-existing-core                          Reuse prebuilt calibox-core binary if present
  --require-signing                            Fail if release signing environment variables are absent
  --strict-appimage                            Fail on Linux if AppImage bundling fails
EOF
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 1
      ;;
  esac
done

if [[ -z "${PLATFORM}" ]]; then
  case "$(uname -s)" in
    Linux*) PLATFORM="linux" ;;
    MINGW*|MSYS*|CYGWIN*|Windows_NT*) PLATFORM="windows" ;;
    *)
      echo "Unsupported host OS; specify --platform linux|windows|windows-portable" >&2
      exit 1
      ;;
  esac
fi

case "${ARCH}" in
  x86_64) CPU=x86_64 ;;
  arm64) CPU=aarch64 ;;
  *)
    echo "Unsupported --arch: ${ARCH}" >&2
    exit 1
    ;;
esac

PYTHON_BIN="python3"
if ! command -v "${PYTHON_BIN}" >/dev/null 2>&1; then
  PYTHON_BIN="python"
fi

# 1. Single version source check (package.json is canonical)
VERSION="$("${PYTHON_BIN}" -c '
import json, pathlib, re, sys
root = pathlib.Path(sys.argv[1])
pkg_ver = json.loads((root / "package.json").read_text(encoding="utf-8"))["version"].strip()
cargo_txt = (root / "src-tauri" / "Cargo.toml").read_text(encoding="utf-8")
m = re.search(r"^version\s*=\s*\"([^\"]+)\"", cargo_txt, re.M)
if not m or m.group(1).strip() != pkg_ver:
    sys.exit(f"Version mismatch between package.json ({pkg_ver}) and src-tauri/Cargo.toml")
release = (root.parent / "VERSION").read_text(encoding="utf-8").strip()
if release.split("-", 1)[-1] != pkg_ver:
    sys.exit(f"VERSION ({release}) does not match package.json ({pkg_ver})")
print(release)
' "${ROOT_DIR}")"

echo "=== Calibox Desktop ${VERSION} release build (${PLATFORM}/${ARCH}) ==="

# 2. Signing environment validation (never reads/prints secret values)
validate_signing_env() {
  if [[ -n "${TAURI_SIGNING_PRIVATE_KEY_PASSWORD:-}" && -z "${TAURI_SIGNING_PRIVATE_KEY:-}" ]]; then
    echo "Error: TAURI_SIGNING_PRIVATE_KEY_PASSWORD is set, but TAURI_SIGNING_PRIVATE_KEY is missing." >&2
    exit 1
  fi
  if [[ "${PLATFORM}" == windows* ]]; then
    if [[ -n "${WINDOWS_CERTIFICATE:-}" && -z "${WINDOWS_CERTIFICATE_PASSWORD:-}" ]]; then
      echo "Error: WINDOWS_CERTIFICATE is set, but WINDOWS_CERTIFICATE_PASSWORD is missing." >&2
      exit 1
    fi
    if [[ -z "${WINDOWS_CERTIFICATE:-}" && -n "${WINDOWS_CERTIFICATE_PASSWORD:-}" ]]; then
      echo "Error: WINDOWS_CERTIFICATE_PASSWORD is set, but WINDOWS_CERTIFICATE is missing." >&2
      exit 1
    fi
  fi
  if [[ "${REQUIRE_SIGNING}" -eq 1 ]]; then
    if [[ -z "${TAURI_SIGNING_PRIVATE_KEY:-}" ]]; then
      echo "Error: --require-signing specified, but TAURI_SIGNING_PRIVATE_KEY is not set in environment." >&2
      exit 1
    fi
    if [[ "${PLATFORM}" == windows* && -z "${WINDOWS_CERTIFICATE:-}" && -z "${WINDOWS_CERTIFICATE_THUMBPRINT:-}" ]]; then
      echo "Error: --require-signing specified on Windows, but neither WINDOWS_CERTIFICATE nor WINDOWS_CERTIFICATE_THUMBPRINT is set." >&2
      exit 1
    fi
  fi
}

validate_signing_env

run_bounded() {
  if [[ -z "${CI:-}" ]] && command -v systemd-run >/dev/null 2>&1 && [[ "$(uname -s)" == "Linux" ]]; then
    systemd-run --user --scope -p CPUQuota=1280% -p MemoryHigh=75% -p MemoryMax=80% \
      nice -n 10 "$@"
  elif command -v nice >/dev/null 2>&1; then
    nice -n 10 "$@"
  else
    "$@"
  fi
}

if [[ "$(uname -s)" == "Linux" ]]; then
  CARGO_HOME_DIR="${CARGO_HOME:-${HOME}/.cargo}"
  export RUSTFLAGS="${RUSTFLAGS:-} --remap-path-prefix=${HOME}=/build --remap-path-prefix=${CARGO_HOME_DIR}=/cargo"
  export CFLAGS="${CFLAGS:-} -ffile-prefix-map=${HOME}=/build"
  export CXXFLAGS="${CXXFLAGS:-} -ffile-prefix-map=${HOME}=/build"
fi

repack_appimage_with_static_core() {
  local appimage_dir="${BUNDLE_DIR}/appimage"
  local image app_dir plugin
  image="$(find "${appimage_dir}" -maxdepth 1 -type f -name '*.AppImage' | head -n 1)"
  app_dir="$(find "${appimage_dir}" -maxdepth 1 -type d -name '*.AppDir' | head -n 1)"
  plugin="$(find "${XDG_CACHE_HOME:-${HOME}/.cache}/tauri" -type f -name 'linuxdeploy-plugin-appimage*.AppImage' | head -n 1)"
  if [[ -z "${image}" || -z "${app_dir}" || -z "${plugin}" ]]; then
    echo "Error: cannot repack the AppImage with the static core" >&2
    exit 1
  fi
  install -m 755 "${ROOT_DIR}/src-tauri/binaries/calibox-core-${TARGET_TRIPLE}" "${app_dir}/usr/lib/calibox/calibox-core"
  rm -f "${image}"
  APPIMAGE_EXTRACT_AND_RUN=1 NO_STRIP=true ARCH="${CPU}" LDAI_OUTPUT="${image}" OUTPUT="${image}" \
    run_bounded "${plugin}" --appdir "${app_dir}"
}

# 3. Stage licenses from repository & calibox-core
mkdir -p "${LICENSES_DIR}" "${DIST_RELEASE_DIR}"
if [[ -f "${ROOT_DIR}/LICENSE" ]]; then
  cp "${ROOT_DIR}/LICENSE" "${LICENSES_DIR}/LICENSE.txt"
elif [[ -f "${CORE_DIR}/LICENSE" ]]; then
  cp "${CORE_DIR}/LICENSE" "${LICENSES_DIR}/LICENSE.txt"
else
  echo "Error: LICENSE file not found in repository or ${CORE_DIR}" >&2
  exit 1
fi

if [[ -n "${CORE_PACKAGE}" ]]; then
  cp "${CORE_PACKAGE}"/NOTICE* "${LICENSES_DIR}/NOTICE.txt"
elif [[ -f "${CORE_DIR}/NOTICE" ]]; then
  cp "${CORE_DIR}/NOTICE" "${LICENSES_DIR}/NOTICE.txt"
else
  echo "Error: calibox-core NOTICE file not found at ${CORE_DIR}/NOTICE" >&2
  exit 1
fi

cp "${ROOT_DIR}/THIRD-PARTY-NOTICES.md" "${LICENSES_DIR}/THIRD-PARTY-NOTICES.md"

build_core() {
  if [[ -n "${CORE_PACKAGE}" ]]; then
    local ext=""
    [[ "${PLATFORM}" == linux ]] || ext=".exe"
    mkdir -p "${ROOT_DIR}/src-tauri/binaries"
    install -m 755 "${CORE_PACKAGE}/calibox-core${ext}" "${ROOT_DIR}/src-tauri/binaries/calibox-core-${TARGET_TRIPLE}${ext}"
    return
  fi
  local args=("${TARGET_TRIPLE}")
  [[ "${USE_EXISTING_CORE}" -eq 0 ]] || args+=("--use-existing")
  CALIBOX_CORE_DIR="${CORE_DIR}" CARGO_BUILD_JOBS="${CARGO_JOBS}" \
    bash "${ROOT_DIR}/scripts/build-sidecar.sh" "${args[@]}"
}

update_sha256sums() {
  "${PYTHON_BIN}" -c '
import hashlib, pathlib, sys
dist = pathlib.Path(sys.argv[1])
lines = []
for p in sorted(dist.iterdir()):
    if p.is_file() and p.name != "SHA256SUMS":
        h = hashlib.sha256(p.read_bytes()).hexdigest()
        lines.append(f"{h}  {p.name}")
(dist / "SHA256SUMS").write_text("\n".join(lines) + "\n", encoding="utf-8")
' "${DIST_RELEASE_DIR}"
}

# 4. Build frontend bundle first (serial execution to respect low-RAM hosts)
cd "${ROOT_DIR}"
run_bounded bun run build

if [[ "${PLATFORM}" == "linux" ]]; then
  TARGET_TRIPLE="${CPU}-unknown-linux-gnu"
  build_core

  export CARGO_BUILD_JOBS="${CARGO_JOBS}"
  CORE_FILES="{\"/usr/lib/calibox/calibox-core\":\"binaries/calibox-core-${TARGET_TRIPLE}\"}"
  CORE_CONFIG="{\"bundle\":{\"linux\":{\"deb\":{\"files\":${CORE_FILES}},\"rpm\":{\"files\":${CORE_FILES}},\"appimage\":{\"files\":${CORE_FILES}}}}}"
  # Build deb and rpm first (no external FUSE/network tool downloads required)
  run_bounded bunx tauri build \
    --target "${TARGET_TRIPLE}" \
    --bundles deb,rpm \
    --config src-tauri/bundle.linux.json \
    --config "${CORE_CONFIG}" \
    --config '{"build":{"beforeBuildCommand":""}}'

  BUNDLE_DIR="${ROOT_DIR}/src-tauri/target/${TARGET_TRIPLE}/release/bundle"
  DEB_SRC="$(find "${BUNDLE_DIR}/deb" -maxdepth 1 -type f -name '*.deb' | head -n 1)"
  RPM_SRC="$(find "${BUNDLE_DIR}/rpm" -maxdepth 1 -type f -name '*.rpm' | head -n 1)"
  if [[ -z "${DEB_SRC}" || -z "${RPM_SRC}" ]]; then
    echo "Error: expected .deb and .rpm bundles under ${BUNDLE_DIR}" >&2
    exit 1
  fi
  cp "${DEB_SRC}" "${DIST_RELEASE_DIR}/calibox-${VERSION}-linux-${ARCH}.deb"
  cp "${RPM_SRC}" "${DIST_RELEASE_DIR}/calibox-${VERSION}-linux-${ARCH}.rpm"

  # Build AppImage (reuses compiled binary; requires linuxdeploy + FUSE or APPIMAGE_EXTRACT_AND_RUN=1)
  if [[ "${SKIP_APPIMAGE:-0}" != "1" ]]; then
    if APPIMAGE_EXTRACT_AND_RUN=1 NO_STRIP=true run_bounded bunx tauri build \
      --target "${TARGET_TRIPLE}" \
      --bundles appimage \
      --config src-tauri/bundle.linux.json \
      --config "${CORE_CONFIG}" \
      --config '{"build":{"beforeBuildCommand":""}}'; then
      if [[ -n "${CORE_PACKAGE}" || "${CALIBOX_CORE_TARGET:-}" == *-musl ]]; then
        repack_appimage_with_static_core
      fi
      APPIMAGE_SRC="$(find "${BUNDLE_DIR}/appimage" -maxdepth 1 -type f -name '*.AppImage' | head -n 1)"
      if [[ -n "${APPIMAGE_SRC}" ]]; then
        cp --remove-destination "${APPIMAGE_SRC}" "${DIST_RELEASE_DIR}/calibox-${VERSION}-linux-${ARCH}.AppImage"
        chmod +x "${DIST_RELEASE_DIR}/calibox-${VERSION}-linux-${ARCH}.AppImage"
      fi
    elif [[ "${STRICT_APPIMAGE}" -eq 1 ]]; then
      echo "Error: AppImage bundling failed and --strict-appimage was requested." >&2
      exit 1
    else
      echo "Warning: AppImage bundling skipped/unavailable on this host (linuxdeploy/FUSE unavailable); deb and rpm succeeded." >&2
    fi
  fi

elif [[ "${PLATFORM}" == "windows" || "${PLATFORM}" == "windows-portable" ]]; then
  if [[ "$(uname -s)" == "Linux" ]]; then
    TARGET_TRIPLE="${CPU}-pc-windows-gnu"
  else
    TARGET_TRIPLE="${CPU}-pc-windows-msvc"
  fi

  NO_WINDIVERT='{}'
  if [[ "${ARCH}" == arm64 ]]; then
    NO_WINDIVERT='{"bundle":{"resources":{"resources/windows-driver/WinDivert.dll":null,"resources/windows-driver/WinDivert64.sys":null,"resources/licenses/WinDivert-LICENSE.txt":null}}}'
    rm -f "${WIN_DRIVER_DIR}"/WinDivert* "${LICENSES_DIR}/WinDivert-LICENSE.txt"
  fi
  if [[ -n "${CORE_PACKAGE}" ]]; then
    mkdir -p "${WIN_DRIVER_DIR}"
    cp "${CORE_PACKAGE}"/*.dll "${WIN_DRIVER_DIR}/"
    cp "${CORE_PACKAGE}"/Win*-LICENSE.txt "${LICENSES_DIR}/"
    [[ "${ARCH}" == arm64 ]] || cp "${CORE_PACKAGE}/WinDivert64.sys" "${WIN_DRIVER_DIR}/"
  elif [[ "${ARCH}" == arm64 ]]; then
    echo "Error: Windows arm64 needs --core-package" >&2
    exit 1
  else
    "${PYTHON_BIN}" "${ROOT_DIR}/scripts/stage-windows-deps.py" \
      "${CORE_DIR}" "${WIN_DRIVER_DIR}" "${LICENSES_DIR}"
  fi

  build_core

  export CARGO_BUILD_JOBS="${CARGO_JOBS}"

  if [[ "${PLATFORM}" == "windows" ]]; then
    EXTRA_WIN_CFG='{"build":{"beforeBuildCommand":""}}'
    if [[ -n "${WINDOWS_CERTIFICATE_THUMBPRINT:-}" ]]; then
      EXTRA_WIN_CFG="$("${PYTHON_BIN}" -c 'import json,os; print(json.dumps({"build":{"beforeBuildCommand":""},"bundle":{"windows":{"certificateThumbprint":os.environ["WINDOWS_CERTIFICATE_THUMBPRINT"]}}}))')"
    fi
    run_bounded bunx tauri build \
      --target "${TARGET_TRIPLE}" \
      --bundles nsis \
      --config src-tauri/bundle.windows.json \
      --config "${NO_WINDIVERT}" \
      --config "${EXTRA_WIN_CFG}"

    BUNDLE_DIR="${ROOT_DIR}/src-tauri/target/${TARGET_TRIPLE}/release/bundle"
    NSIS_SRC="$(find "${BUNDLE_DIR}/nsis" -maxdepth 1 -type f -name '*.exe' | head -n 1)"
    if [[ -z "${NSIS_SRC}" ]]; then
      echo "Error: expected NSIS installer under ${BUNDLE_DIR}/nsis" >&2
      exit 1
    fi
    cp "${NSIS_SRC}" "${DIST_RELEASE_DIR}/calibox-${VERSION}-windows-${ARCH}-setup.exe"
  else
    run_bounded cargo build \
      --manifest-path "${ROOT_DIR}/src-tauri/Cargo.toml" \
      --target "${TARGET_TRIPLE}" \
      --features tauri/custom-protocol \
      --release \
      -j "${CARGO_JOBS}"
  fi

  APP_EXE="${ROOT_DIR}/src-tauri/target/${TARGET_TRIPLE}/release/calibox-desktop.exe"
  CORE_EXE="${ROOT_DIR}/src-tauri/binaries/calibox-core-${TARGET_TRIPLE}.exe"
  PORTABLE_ZIP="${DIST_RELEASE_DIR}/calibox-${VERSION}-windows-${ARCH}-portable.zip"

  "${PYTHON_BIN}" -c '
import pathlib, sys, zipfile
app_exe, core_exe, drv_dir, lic_dir, out_zip = map(pathlib.Path, sys.argv[1:6])
entries = {
    "Calibox/calibox-desktop.exe": app_exe,
    "Calibox/calibox-core.exe": core_exe,
    "Calibox/WinDivert.dll": drv_dir / "WinDivert.dll",
    "Calibox/WinDivert64.sys": drv_dir / "WinDivert64.sys",
    "Calibox/wintun.dll": drv_dir / "wintun.dll",
    "Calibox/licenses/LICENSE.txt": lic_dir / "LICENSE.txt",
    "Calibox/licenses/NOTICE.txt": lic_dir / "NOTICE.txt",
    "Calibox/licenses/WinDivert-LICENSE.txt": lic_dir / "WinDivert-LICENSE.txt",
    "Calibox/licenses/Wintun-LICENSE.txt": lic_dir / "Wintun-LICENSE.txt",
    "Calibox/licenses/THIRD-PARTY-NOTICES.md": lic_dir / "THIRD-PARTY-NOTICES.md",
}
if not (drv_dir / "WinDivert.dll").is_file():
    entries = {name: src for name, src in entries.items() if "WinDivert" not in name}
if b"WebView2Loader.dll" in app_exe.read_bytes():
    entries["Calibox/WebView2Loader.dll"] = app_exe.with_name("WebView2Loader.dll")
with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED) as zf:
    for arcname, src in entries.items():
        if not src.is_file():
            sys.exit(f"Missing required portable payload file: {src}")
        zf.write(src, arcname)
print(f"Created portable archive: {out_zip}")
' "${APP_EXE}" "${CORE_EXE}" "${WIN_DRIVER_DIR}" "${LICENSES_DIR}" "${PORTABLE_ZIP}"
else
  echo "Unsupported --platform: ${PLATFORM}" >&2
  exit 1
fi

update_sha256sums
echo "=== Release artifacts in ${DIST_RELEASE_DIR} ==="
ls -lh "${DIST_RELEASE_DIR}"
cat "${DIST_RELEASE_DIR}/SHA256SUMS"
