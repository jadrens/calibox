#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_DIR="${CALIBOX_CORE_DIR:-${ROOT_DIR}/../../calibox-core}"
BIN_DIR="${ROOT_DIR}/src-tauri/binaries"

USE_EXISTING=0
TARGET_TRIPLE=""
PROFILE="release"

for arg in "$@"; do
  case "${arg}" in
    --use-existing) USE_EXISTING=1 ;;
    --debug) PROFILE="debug" ;;
    --release) PROFILE="release" ;;
    *) TARGET_TRIPLE="${arg}" ;;
  esac
done

if [[ -z "${TARGET_TRIPLE}" ]]; then
  TARGET_TRIPLE="$(rustc -vV | awk '/^host:/ { print $2 }')"
fi

EXT=""
case "${TARGET_TRIPLE}" in
  *windows*) EXT=".exe" ;;
esac

mkdir -p "${BIN_DIR}"
OUT_PATH="${BIN_DIR}/calibox-core-${TARGET_TRIPLE}${EXT}"

if [[ "${USE_EXISTING}" -eq 1 ]]; then
  CANDIDATE_REL="${CORE_DIR}/target/${TARGET_TRIPLE}/${PROFILE}/calibox-core${EXT}"
  CANDIDATE_HOST="${CORE_DIR}/target/${PROFILE}/calibox-core${EXT}"
  if [[ -f "${CANDIDATE_REL}" ]]; then
    cp "${CANDIDATE_REL}" "${OUT_PATH}"
  elif [[ -f "${CANDIDATE_HOST}" ]]; then
    cp "${CANDIDATE_HOST}" "${OUT_PATH}"
  elif [[ -f "${CORE_DIR}/target/debug/calibox-core${EXT}" ]]; then
    cp "${CORE_DIR}/target/debug/calibox-core${EXT}" "${OUT_PATH}"
  else
    echo "No existing calibox-core binary found under ${CORE_DIR}/target" >&2
    exit 1
  fi
  chmod +x "${OUT_PATH}" || true
  echo "Copied existing sidecar -> ${OUT_PATH}"
  exit 0
fi

if [[ ! -f "${CORE_DIR}/Cargo.toml" ]]; then
  echo "calibox-core workspace not found at ${CORE_DIR}" >&2
  exit 1
fi

CARGO_ARGS=(build --manifest-path "${CORE_DIR}/Cargo.toml" --bin calibox-core --target "${TARGET_TRIPLE}" -j 12)
if [[ "${PROFILE}" == "release" ]]; then
  CARGO_ARGS+=(--release)
fi

if command -v systemd-run >/dev/null 2>&1 && [[ "$(uname -s)" == "Linux" ]]; then
  systemd-run --user --scope -p CPUQuota=1280% -p MemoryHigh=75% -p MemoryMax=80% cargo "${CARGO_ARGS[@]}"
else
  cargo "${CARGO_ARGS[@]}"
fi

BUILT="${CORE_DIR}/target/${TARGET_TRIPLE}/${PROFILE}/calibox-core${EXT}"
if [[ ! -f "${BUILT}" ]]; then
  echo "Expected built binary at ${BUILT}" >&2
  exit 1
fi

cp "${BUILT}" "${OUT_PATH}"
chmod +x "${OUT_PATH}" || true
echo "Sidecar ready: ${OUT_PATH}"
