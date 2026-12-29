#!/usr/bin/env python3
"""Packaging, bundle metadata, icon, and installer script contract tests for Calibox Desktop."""

import hashlib
import importlib.util
import io
import json
import os
import re
import runpy
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parent
DESKTOP_DIR = SCRIPTS_DIR.parent
TAURI_DIR = DESKTOP_DIR / "src-tauri"
REPO_ROOT = DESKTOP_DIR.parent


def load_stage_module():
    spec = importlib.util.spec_from_file_location(
        "stage_windows_deps", SCRIPTS_DIR / "stage-windows-deps.py"
    )
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class DesktopPackagingContractTests(unittest.TestCase):
    def test_version_parity_across_version_file_package_json_and_cargo_toml(self) -> None:
        version_txt = (REPO_ROOT / "VERSION").read_text(encoding="utf-8").strip()
        ver_match = re.match(r"^(?:[a-z]+-)?v?(\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?)$", version_txt)
        self.assertIsNotNone(ver_match, f"Unexpected VERSION format: {version_txt}")
        assert ver_match is not None
        semver = ver_match.group(1)

        pkg = json.loads((DESKTOP_DIR / "package.json").read_text(encoding="utf-8"))
        self.assertEqual(pkg["version"], semver)

        cargo_toml = (TAURI_DIR / "Cargo.toml").read_text(encoding="utf-8")
        m = re.search(r'^\[package\][\s\S]*?^version\s*=\s*"([^"]+)"', cargo_toml, re.MULTILINE)
        self.assertIsNotNone(m)
        assert m is not None
        self.assertEqual(m.group(1), semver)

    def test_tauri_configs_window_dimensions_csp_and_icons(self) -> None:
        conf = json.loads((TAURI_DIR / "tauri.conf.json").read_text(encoding="utf-8"))
        self.assertEqual(conf["identifier"], "dev.calibox.desktop")
        self.assertEqual(conf["productName"], "Calibox")

        windows = conf["app"]["windows"]
        self.assertEqual(len(windows), 1)
        main_win = windows[0]
        self.assertEqual(main_win["label"], "main")
        self.assertFalse(main_win["visible"])

        wp_rs = (TAURI_DIR / "src" / "window_placement.rs").read_text(encoding="utf-8")
        self.assertIn(f"DEFAULT_LOGICAL_WIDTH: u32 = {main_win['width']};", wp_rs)
        self.assertIn(f"DEFAULT_LOGICAL_HEIGHT: u32 = {main_win['height']};", wp_rs)
        self.assertIn(f"MIN_LOGICAL_WIDTH: u32 = {main_win['minWidth']};", wp_rs)
        self.assertIn(f"MIN_LOGICAL_HEIGHT: u32 = {main_win['minHeight']};", wp_rs)

        csp = conf["app"]["security"]["csp"]
        for required in (
            "default-src 'self'",
            "script-src 'self'",
            "object-src 'none'",
            "frame-ancestors 'none'",
            "http://127.0.0.1:*",
            "ws://127.0.0.1:*",
            "http://[::1]:*",
            "ws://[::1]:*",
        ):
            self.assertIn(required, csp)

        schemes = conf["plugins"]["deep-link"]["desktop"]["schemes"]
        self.assertEqual(sorted(schemes), ["calibox", "clash", "flclash"])

        for rel_icon in conf["bundle"]["icon"]:
            icon_path = TAURI_DIR / rel_icon
            self.assertTrue(icon_path.is_file(), f"Missing bundle icon: {rel_icon}")
            header = icon_path.read_bytes()[:8]
            if rel_icon.endswith(".png"):
                self.assertEqual(header, b"\x89PNG\r\n\x1a\n", rel_icon)
            elif rel_icon.endswith(".ico"):
                self.assertEqual(header[:4], b"\x00\x00\x01\x00", rel_icon)
            elif rel_icon.endswith(".icns"):
                self.assertEqual(header[:4], b"icns", rel_icon)

        sidecar = json.loads((TAURI_DIR / "tauri.sidecar.conf.json").read_text(encoding="utf-8"))
        self.assertEqual(sidecar["bundle"]["externalBin"], ["binaries/calibox-core"])

        linux_bundle = json.loads((TAURI_DIR / "bundle.linux.json").read_text(encoding="utf-8"))
        lic_file = (TAURI_DIR / linux_bundle["bundle"]["licenseFile"]).resolve()
        self.assertEqual(lic_file, (REPO_ROOT / "LICENSE").resolve())
        self.assertTrue(lic_file.is_file())

    def test_inno_setup_installer_contract(self) -> None:
        iss = (TAURI_DIR / "windows" / "setup.iss").read_text(encoding="utf-8-sig")
        self.assertIn('#define Id "dev.calibox.desktop"', iss)
        self.assertIn("PrivilegesRequired=admin", iss)
        for scheme in ("calibox", "clash", "flclash"):
            self.assertIn(f'#emit Scheme("{scheme}")', iss)
        self.assertIn('Parameters: "--windows-remove-service"', iss)
        self.assertIn("Get-AuthenticodeSignature", iss)
        self.assertIn("O=Microsoft Corporation,", iss)
        self.assertIn("icacls.exe", iss)

    def test_stage_windows_deps_hashes_match_rust_security_and_reject_tampering(self) -> None:
        mod = load_stage_module()
        sec_rs = (TAURI_DIR / "src" / "platform" / "security.rs").read_text(encoding="utf-8")
        self.assertIn(f'"{mod.WINTUN_ZIP_SHA256}"', sec_rs)
        self.assertIn(f'"{mod.WINTUN_DLL_AMD64_SHA256}"', sec_rs)

        fake_dll = b"fake-wintun-dll-binary"
        fake_lic = b"Wintun License"
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as zf:
            zf.writestr("wintun/bin/amd64/wintun.dll", fake_dll)
            zf.writestr("wintun/LICENSE.txt", fake_lic)
        zip_bytes = buf.getvalue()

        class FakeResp(io.BytesIO):
            def __enter__(self):
                return self

            def __exit__(self, *args):
                self.close()

        with tempfile.TemporaryDirectory() as tmp:
            drv = Path(tmp) / "drv"
            lic = Path(tmp) / "lic"
            drv.mkdir()
            lic.mkdir()

            # 1. Mismatched archive SHA-256 must abort via SystemExit
            with mock.patch.object(
                mod.urllib.request, "urlopen", return_value=FakeResp(zip_bytes)
            ):
                with self.assertRaises(SystemExit) as ctx:
                    mod.stage_wintun(drv, lic)
                self.assertIn("Wintun zip SHA-256 mismatch", str(ctx.exception))
            self.assertFalse((drv / "wintun.dll").exists())

            # 2. Matching archive SHA-256 but mismatched inner DLL SHA-256 must abort
            with (
                mock.patch.object(
                    mod.urllib.request, "urlopen", return_value=FakeResp(zip_bytes)
                ),
                mock.patch.object(
                    mod, "WINTUN_ZIP_SHA256", hashlib.sha256(zip_bytes).hexdigest()
                ),
            ):
                with self.assertRaises(SystemExit) as ctx2:
                    mod.stage_wintun(drv, lic)
                self.assertIn("wintun.dll SHA-256 mismatch", str(ctx2.exception))
            self.assertFalse((drv / "wintun.dll").exists())

            # 3. Both hashes verified -> writes wintun.dll and Wintun-LICENSE.txt
            with (
                mock.patch.object(
                    mod.urllib.request, "urlopen", return_value=FakeResp(zip_bytes)
                ),
                mock.patch.object(
                    mod, "WINTUN_ZIP_SHA256", hashlib.sha256(zip_bytes).hexdigest()
                ),
                mock.patch.object(
                    mod, "WINTUN_DLL_AMD64_SHA256", hashlib.sha256(fake_dll).hexdigest()
                ),
            ):
                mod.stage_wintun(drv, lic)
            self.assertEqual((drv / "wintun.dll").read_bytes(), fake_dll)
            self.assertEqual((lic / "Wintun-LICENSE.txt").read_bytes(), fake_lic)

    def test_build_installer_invokes_iscc_with_expected_defines(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            pkg_zip = tmp_path / "calibox-0.1.1-windows-x86_64-portable.zip"
            wv2_exe = tmp_path / "MicrosoftEdgeWebView2RuntimeInstallerX64.exe"
            wv2_exe.write_bytes(b"MZ")
            with zipfile.ZipFile(pkg_zip, "w") as zf:
                zf.writestr("Calibox/calibox-desktop.exe", b"MZ")

            recorded_cmds: list[list[str]] = []

            def fake_run(cmd, check=False):
                self.assertTrue(check)
                recorded_cmds.append(list(cmd))

            with (
                mock.patch.dict(os.environ, {"ISCC": "/mock/ISCC.exe"}),
                mock.patch(
                    "sys.argv",
                    [
                        str(SCRIPTS_DIR / "build-installer.py"),
                        str(pkg_zip),
                        "0.1.1",
                        "x86_64",
                        str(wv2_exe),
                    ],
                ),
                mock.patch("subprocess.run", side_effect=fake_run),
            ):
                runpy.run_path(str(SCRIPTS_DIR / "build-installer.py"), run_name="__main__")

            self.assertEqual(len(recorded_cmds), 1)
            cmd = recorded_cmds[0]
            self.assertEqual(cmd[0], "/mock/ISCC.exe")
            self.assertIn("/Qp", cmd)
            self.assertIn("/DName=0.1.1", cmd)
            self.assertIn("/DArch=x86_64", cmd)
            self.assertIn("/Fcalibox-0.1.1-windows-x86_64-setup-webview2", cmd)
            self.assertIn(f"/DWebView={wv2_exe.resolve()}", cmd)
            self.assertEqual(Path(cmd[-1]).resolve(), (TAURI_DIR / "windows" / "setup.iss").resolve())


if __name__ == "__main__":
    unittest.main()
