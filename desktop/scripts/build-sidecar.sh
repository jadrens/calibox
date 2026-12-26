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
BIN_DIR="${ROOT_DIR}/src-tauri/binaries"
CORE_TARGET_DIR="${CALIBOX_CORE_TARGET_DIR:-${ROOT_DIR}/.build-cache/calibox-core-target}"
CARGO_JOBS="${CARGO_BUILD_JOBS:-2}"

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

CORE_TRIPLE="${CALIBOX_CORE_TARGET:-${TARGET_TRIPLE}}"

EXT=""
case "${TARGET_TRIPLE}" in
  *windows*) EXT=".exe" ;;
esac

mkdir -p "${BIN_DIR}"
OUT_PATH="${BIN_DIR}/calibox-core-${TARGET_TRIPLE}${EXT}"

if [[ "${USE_EXISTING}" -eq 1 ]]; then
  for candidate in \
    "${CORE_TARGET_DIR}/${CORE_TRIPLE}/${PROFILE}/calibox-core${EXT}" \
    "${CORE_DIR}/target/${CORE_TRIPLE}/${PROFILE}/calibox-core${EXT}" \
    "${CORE_DIR}/target/${PROFILE}/calibox-core${EXT}"; do
    if [[ -f "${candidate}" ]]; then
      cp "${candidate}" "${OUT_PATH}"
      chmod +x "${OUT_PATH}" || true
      echo "Copied existing sidecar -> ${OUT_PATH}"
      exit 0
    fi
  done
  echo "No existing calibox-core binary found for ${TARGET_TRIPLE} (${PROFILE})" >&2
  exit 1
fi

if [[ ! -f "${CORE_DIR}/Cargo.toml" ]]; then
  echo "calibox-core workspace not found at ${CORE_DIR}" >&2
  exit 1
fi

mkdir -p "${CORE_TARGET_DIR}"
CARGO_ARGS=(
  build
  --manifest-path "${CORE_DIR}/Cargo.toml"
  --target-dir "${CORE_TARGET_DIR}"
  --bin calibox-core
  --target "${CORE_TRIPLE}"
  --locked
  -j "${CARGO_JOBS}"
)
if [[ "${PROFILE}" == "release" ]]; then
  CARGO_ARGS+=(--release)
fi

if command -v systemd-run >/dev/null 2>&1 && [[ "$(uname -s)" == "Linux" ]]; then
  systemd-run --user --scope -p CPUQuota=1280% -p MemoryHigh=75% -p MemoryMax=80% \
    nice -n 10 cargo "${CARGO_ARGS[@]}"
elif command -v nice >/dev/null 2>&1; then
  nice -n 10 cargo "${CARGO_ARGS[@]}"
else
  cargo "${CARGO_ARGS[@]}"
fi

BUILT="${CORE_TARGET_DIR}/${CORE_TRIPLE}/${PROFILE}/calibox-core${EXT}"
if [[ ! -f "${BUILT}" ]]; then
  echo "Expected built binary at ${BUILT}" >&2
  exit 1
fi

cp "${BUILT}" "${OUT_PATH}"
chmod +x "${OUT_PATH}" || true
echo "Sidecar ready: ${OUT_PATH}"
