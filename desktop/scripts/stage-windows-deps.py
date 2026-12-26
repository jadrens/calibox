#!/usr/bin/env python3
"""Stages Windows runtime driver files and third-party license texts for Calibox Desktop.

1. Invokes calibox-core's `tools/package-windows.py --windivert` to obtain verified
   `WinDivert.dll`, `WinDivert64.sys`, and `WinDivert-LICENSE.txt`.
2. Downloads official `wintun-0.14.1.zip` from `wintun.net`, verifies archive SHA-256 and
   amd64 `wintun.dll` SHA-256 (`e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce`),
   and extracts `wintun.dll` and `Wintun-LICENSE.txt`.
"""

import hashlib
import io
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

WINTUN_URL = "https://www.wintun.net/builds/wintun-0.14.1.zip"
WINTUN_ZIP_SHA256 = "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51"
WINTUN_DLL_AMD64_SHA256 = "e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce"


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def stage_windivert(core_dir: Path, driver_dir: Path, licenses_dir: Path) -> None:
    helper = core_dir / "tools" / "package-windows.py"
    if not helper.is_file():
        sys.exit(f"Missing calibox-core packaging helper: {helper}")
    subprocess.run(
        [sys.executable, str(helper), "--windivert", str(driver_dir)],
        check=True,
    )
    lic_src = driver_dir / "WinDivert-LICENSE.txt"
    if not lic_src.is_file():
        sys.exit("package-windows.py did not produce WinDivert-LICENSE.txt")
    for required in ("WinDivert.dll", "WinDivert64.sys"):
        if not (driver_dir / required).is_file():
            sys.exit(f"package-windows.py did not produce {required}")
    shutil.move(str(lic_src), str(licenses_dir / "WinDivert-LICENSE.txt"))


def stage_wintun(driver_dir: Path, licenses_dir: Path) -> None:
    with urllib.request.urlopen(WINTUN_URL, timeout=60) as resp:
        zip_bytes = resp.read()
    actual_zip_sha = sha256_hex(zip_bytes)
    if actual_zip_sha != WINTUN_ZIP_SHA256:
        sys.exit(
            f"Wintun zip SHA-256 mismatch: expected {WINTUN_ZIP_SHA256}, got {actual_zip_sha}"
        )

    with zipfile.ZipFile(io.BytesIO(zip_bytes)) as archive:
        dll_bytes = archive.read("wintun/bin/amd64/wintun.dll")
        lic_bytes = archive.read("wintun/LICENSE.txt")

    actual_dll_sha = sha256_hex(dll_bytes)
    if actual_dll_sha != WINTUN_DLL_AMD64_SHA256:
        sys.exit(
            f"wintun.dll SHA-256 mismatch: expected {WINTUN_DLL_AMD64_SHA256}, got {actual_dll_sha}"
        )

    (driver_dir / "wintun.dll").write_bytes(dll_bytes)
    (licenses_dir / "Wintun-LICENSE.txt").write_bytes(lic_bytes)


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit("Usage: stage-windows-deps.py <calibox-core-dir> <driver-dir> <licenses-dir>")

    core_dir = Path(sys.argv[1]).resolve()
    driver_dir = Path(sys.argv[2]).resolve()
    licenses_dir = Path(sys.argv[3]).resolve()
    driver_dir.mkdir(parents=True, exist_ok=True)
    licenses_dir.mkdir(parents=True, exist_ok=True)

    stage_windivert(core_dir, driver_dir, licenses_dir)
    stage_wintun(driver_dir, licenses_dir)
    print(f"Staged WinDivert 2.2.2 + Wintun 0.14.1 (verified SHA-256) into {driver_dir}")


if __name__ == "__main__":
    main()
