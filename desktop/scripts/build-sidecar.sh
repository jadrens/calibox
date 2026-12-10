#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BIN_DIR="${ROOT_DIR}/src-tauri/binaries"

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
mkdir -p "${BIN_DIR}"

if [[ -n "${FORKED_MIHOMO:-}" ]]; then
  if [[ ! -f "${FORKED_MIHOMO}/go.mod" ]]; then
    echo "FORKED_MIHOMO must point to a Mihomo Go source directory" >&2
    exit 1
  fi
  echo "Building ${FORKED_MIHOMO} for ${GOOS}/${GOARCH}"
  (
    cd "${FORKED_MIHOMO}"
    CGO_ENABLED=0 GOOS="${GOOS}" GOARCH="${GOARCH}" \
      go build -tags with_gvisor -trimpath -buildvcs=false -ldflags "-s -w" -o "${OUT_PATH}" .
  )
else
  "${PYTHON:-python3}" "${ROOT_DIR}/scripts/fetch-sidecar.py" "${GOOS}" "${GOARCH}" "${OUT_PATH}"
fi

echo "Sidecar ready: ${OUT_PATH}"
