#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FORKED_MIHOMO="${ROOT_DIR}/../../proxy/forked/mihomo"
BIN_DIR="${ROOT_DIR}/src-tauri/binaries"

mkdir -p "${BIN_DIR}"

TARGET_TRIPLE="${1:-}"
if [[ -z "${TARGET_TRIPLE}" ]]; then
  TARGET_TRIPLE="$(rustc -vV | awk '/^host:/ { print $2 }')"
fi

case "${TARGET_TRIPLE}" in
  x86_64-unknown-linux-gnu|x86_64-unknown-linux-musl)
    GOOS="linux"; GOARCH="amd64"; EXT="" ;;
  aarch64-unknown-linux-gnu|aarch64-unknown-linux-musl)
    GOOS="linux"; GOARCH="arm64"; EXT="" ;;
  x86_64-pc-windows-msvc|x86_64-pc-windows-gnu)
    GOOS="windows"; GOARCH="amd64"; EXT=".exe" ;;
  aarch64-pc-windows-msvc)
    GOOS="windows"; GOARCH="arm64"; EXT=".exe" ;;
  x86_64-apple-darwin)
    GOOS="darwin"; GOARCH="amd64"; EXT="" ;;
  aarch64-apple-darwin)
    GOOS="darwin"; GOARCH="arm64"; EXT="" ;;
  *)
    echo "Unsupported target triple: ${TARGET_TRIPLE}" >&2
    exit 1
    ;;
esac

OUT_PATH="${BIN_DIR}/mihomo-${TARGET_TRIPLE}${EXT}"

if [[ -d "${FORKED_MIHOMO}" ]] && command -v go >/dev/null 2>&1; then
  echo "Building forked/mihomo for ${GOOS}/${GOARCH} -> ${OUT_PATH}"
  (
    cd "${FORKED_MIHOMO}"
    CGO_ENABLED=0 GOOS="${GOOS}" GOARCH="${GOARCH}" \
      go build -tags with_gvisor -trimpath -ldflags "-s -w" -o "${OUT_PATH}" .
  )
elif [[ "${GOOS}" == "linux" ]] && command -v mihomo >/dev/null 2>&1; then
  echo "forked/mihomo or go not available; copying $(command -v mihomo) -> ${OUT_PATH}"
  cp "$(command -v mihomo)" "${OUT_PATH}"
  chmod +x "${OUT_PATH}"
else
  echo "Neither forked/mihomo + go nor system mihomo found for ${TARGET_TRIPLE}" >&2
  exit 1
fi

echo "Sidecar ready: ${OUT_PATH}"
