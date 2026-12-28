#!/usr/bin/env python3
"""Localization, AndroidManifest, resource reference, and cross-component contract tests."""

import json
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID_ROOT = Path(__file__).resolve().parents[1]
APP_MAIN = ANDROID_ROOT / "android" / "app" / "src" / "main"
RES_DIR = APP_MAIN / "res"
KOTLIN_DIR = APP_MAIN / "kotlin"
DAEMON_DIR = ANDROID_ROOT / "daemon" / "src"
PAYLOAD_DIR = ANDROID_ROOT / "payload"

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
PRINTF_SPEC_RE = re.compile(
    r"%(?:(\d+)\$)?[-+# 0,(]*(?:\d+)?(?:\.\d+)?([bBhHsScCdoxXeEfgGaAtT%n])"
)


def extract_format_signature(text: str) -> list[str]:
    """Extracts normalized positional format specifiers (ignoring literal %% and %n)."""
    auto_idx = 0
    specs: list[str] = []
    for match in PRINTF_SPEC_RE.finditer(text):
        pos, conv = match.group(1), match.group(2)
        if conv in ("%", "n"):
            continue
        if pos is not None:
            idx = int(pos)
        else:
            auto_idx += 1
            idx = auto_idx
        specs.append(f"{idx}:{conv}")
    return sorted(specs)


def parse_strings_xml(path: Path) -> tuple[dict[str, str], dict[str, dict[str, str]], set[str]]:
    tree = ET.parse(path)
    root = tree.getroot()
    strings: dict[str, str] = {}
    untranslatable: set[str] = set()
    plurals: dict[str, dict[str, str]] = {}

    for elem in root:
        if elem.tag == "string":
            name = elem.attrib["name"]
            text = "".join(elem.itertext())
            if elem.attrib.get("translatable") == "false":
                untranslatable.add(name)
            else:
                strings[name] = text
        elif elem.tag == "plurals":
            name = elem.attrib["name"]
            quantities: dict[str, str] = {}
            for item in elem.findall("item"):
                quantities[item.attrib["quantity"]] = "".join(item.itertext())
            plurals[name] = quantities
    return strings, plurals, untranslatable


class AndroidContractTests(unittest.TestCase):
    def test_bilingual_strings_and_plurals_parity_and_format_specifiers(self) -> None:
        en_strings, en_plurals, untranslatable = parse_strings_xml(
            RES_DIR / "values" / "strings.xml"
        )
        zh_strings, zh_plurals, _ = parse_strings_xml(
            RES_DIR / "values-zh" / "strings.xml"
        )

        self.assertGreaterEqual(len(en_strings), 700)
        missing_in_zh = sorted(set(en_strings) - set(zh_strings))
        extra_in_zh = sorted(set(zh_strings) - set(en_strings) - untranslatable)
        self.assertEqual(missing_in_zh, [], f"Missing zh translations: {missing_in_zh}")
        self.assertEqual(extra_in_zh, [], f"Orphan zh translations: {extra_in_zh}")

        empty_entries = [
            f"en:{k}" for k, v in en_strings.items() if not v.strip()
        ] + [f"zh:{k}" for k, v in zh_strings.items() if not v.strip()]
        self.assertEqual(empty_entries, [])

        spec_mismatches: list[str] = []
        for key, en_val in en_strings.items():
            zh_val = zh_strings[key]
            en_sig = extract_format_signature(en_val)
            zh_sig = extract_format_signature(zh_val)
            if en_sig != zh_sig:
                spec_mismatches.append(f"{key}: en={en_sig} vs zh={zh_sig}")
        self.assertEqual(spec_mismatches, [])

        self.assertEqual(set(en_plurals), set(zh_plurals))
        for pkey, en_items in en_plurals.items():
            zh_items = zh_plurals[pkey]
            self.assertIn("other", en_items, pkey)
            self.assertIn("other", zh_items, pkey)
            self.assertEqual(
                extract_format_signature(en_items["other"]),
                extract_format_signature(zh_items["other"]),
                pkey,
            )

    def test_kotlin_and_xml_resource_references_exist(self) -> None:
        en_strings, en_plurals, untranslatable = parse_strings_xml(
            RES_DIR / "values" / "strings.xml"
        )
        known_strings = set(en_strings) | untranslatable
        known_plurals = set(en_plurals)

        known_drawables: set[str] = set()
        known_mipmaps: set[str] = set()
        for sub in RES_DIR.iterdir():
            if not sub.is_dir():
                continue
            if sub.name.startswith("drawable"):
                for f in sub.iterdir():
                    if f.is_file():
                        known_drawables.add(f.name.split(".")[0])
            elif sub.name.startswith("mipmap"):
                for f in sub.iterdir():
                    if f.is_file():
                        known_mipmaps.add(f.name.split(".")[0])

        missing_refs: list[str] = []
        for kt in KOTLIN_DIR.rglob("*.kt"):
            src = kt.read_text(encoding="utf-8")
            for m in re.finditer(r"(?<!android\.)\bR\.string\.([A-Za-z0-9_]+)\b", src):
                if m.group(1) not in known_strings:
                    missing_refs.append(f"{kt.name}: R.string.{m.group(1)}")
            for m in re.finditer(r"(?<!android\.)\bR\.plurals\.([A-Za-z0-9_]+)\b", src):
                if m.group(1) not in known_plurals:
                    missing_refs.append(f"{kt.name}: R.plurals.{m.group(1)}")
            for m in re.finditer(r"(?<!android\.)\bR\.drawable\.([A-Za-z0-9_]+)\b", src):
                if m.group(1) not in known_drawables:
                    missing_refs.append(f"{kt.name}: R.drawable.{m.group(1)}")

        for xml_file in [APP_MAIN / "AndroidManifest.xml", *RES_DIR.rglob("*.xml")]:
            src = xml_file.read_text(encoding="utf-8")
            for m in re.finditer(r"@string/([A-Za-z0-9_]+)", src):
                if m.group(1) not in known_strings:
                    missing_refs.append(f"{xml_file.name}: @string/{m.group(1)}")
            for m in re.finditer(r"@drawable/([A-Za-z0-9_]+)", src):
                if m.group(1) not in known_drawables:
                    missing_refs.append(f"{xml_file.name}: @drawable/{m.group(1)}")
            for m in re.finditer(r"@mipmap/([A-Za-z0-9_]+)", src):
                if m.group(1) not in known_mipmaps:
                    missing_refs.append(f"{xml_file.name}: @mipmap/{m.group(1)}")

        self.assertEqual(missing_refs, [])

    def test_manifest_components_permissions_and_shortcuts_integrity(self) -> None:
        gradle = (ANDROID_ROOT / "android" / "app" / "build.gradle").read_text(encoding="utf-8")
        ns_match = re.search(r"namespace\s+['\"]([^'\"]+)['\"]", gradle)
        app_id_match = re.search(r"applicationId\s+['\"]([^'\"]+)['\"]", gradle)
        self.assertIsNotNone(ns_match)
        self.assertIsNotNone(app_id_match)
        assert ns_match is not None and app_id_match is not None
        namespace = ns_match.group(1)
        app_id = app_id_match.group(1)
        self.assertEqual(namespace, "dev.calibox.android")
        self.assertEqual(app_id, "dev.calibox.tsu")

        manifest = ET.parse(APP_MAIN / "AndroidManifest.xml").getroot()
        app_elem = manifest.find("application")
        self.assertIsNotNone(app_elem)
        assert app_elem is not None
        self.assertEqual(app_elem.attrib.get(f"{ANDROID_NS}allowBackup"), "false")

        def resolve_kt_class(raw_name: str) -> Path:
            fqcn = namespace + raw_name if raw_name.startswith(".") else raw_name
            return KOTLIN_DIR / (fqcn.replace(".", "/") + ".kt")

        # Application class + all internal activities, services, and receivers must exist
        self.assertTrue(resolve_kt_class(app_elem.attrib[f"{ANDROID_NS}name"]).is_file())
        services_by_name: dict[str, ET.Element] = {}
        receivers_by_name: dict[str, ET.Element] = {}
        for tag in ("activity", "service", "receiver", "provider"):
            for comp in app_elem.findall(tag):
                cname = comp.attrib[f"{ANDROID_NS}name"]
                if tag == "service":
                    services_by_name[cname] = comp
                elif tag == "receiver":
                    receivers_by_name[cname] = comp
                if cname.startswith(".") or cname.startswith(namespace):
                    self.assertTrue(
                        resolve_kt_class(cname).is_file(),
                        f"Missing Kotlin source for manifest {tag} {cname}",
                    )

        # Critical service process and permission bindings
        status_svc = services_by_name[".StatusService"]
        self.assertEqual(status_svc.attrib.get(f"{ANDROID_NS}process"), ":service")
        self.assertEqual(
            status_svc.attrib.get(f"{ANDROID_NS}permission"),
            "${applicationId}.permission.CONTROL_SERVICE",
        )

        vpn_svc = services_by_name[".VpnCoreService"]
        self.assertEqual(vpn_svc.attrib.get(f"{ANDROID_NS}process"), ":service")
        self.assertEqual(
            vpn_svc.attrib.get(f"{ANDROID_NS}permission"),
            "android.permission.BIND_VPN_SERVICE",
        )
        vpn_meta = {
            m.attrib.get(f"{ANDROID_NS}name"): m.attrib.get(f"{ANDROID_NS}value")
            for m in vpn_svc.findall("meta-data")
        }
        self.assertEqual(
            vpn_meta.get("android.net.VpnService.SUPPORTS_ALWAYS_ON"),
            "true",
        )

        self.assertIn(
            "android.permission.RECEIVE_BOOT_COMPLETED",
            {item.attrib.get(f"{ANDROID_NS}name") for item in manifest.findall("uses-permission")},
        )
        boot_rx = receivers_by_name[".VpnBootReceiver"]
        self.assertEqual(boot_rx.attrib.get(f"{ANDROID_NS}exported"), "false")
        self.assertEqual(boot_rx.attrib.get(f"{ANDROID_NS}process"), ":service")
        boot_actions = {
            a.attrib.get(f"{ANDROID_NS}name")
            for a in boot_rx.findall("./intent-filter/action")
        }
        self.assertEqual(
            boot_actions,
            {
                "android.intent.action.BOOT_COMPLETED",
                "android.intent.action.MY_PACKAGE_REPLACED",
            },
        )

        tile_svc = services_by_name[".TunTileService"]
        self.assertEqual(
            tile_svc.attrib.get(f"{ANDROID_NS}permission"),
            "android.permission.BIND_QUICK_SETTINGS_TILE",
        )

        # Launcher shortcuts target valid package & existing class
        shortcuts = ET.parse(RES_DIR / "xml" / "shortcuts.xml").getroot()
        for intent in shortcuts.findall(".//intent"):
            self.assertEqual(intent.attrib.get(f"{ANDROID_NS}targetPackage"), app_id)
            target_cls = intent.attrib[f"{ANDROID_NS}targetClass"]
            self.assertTrue(resolve_kt_class(target_cls).is_file(), target_cls)

    def test_cross_component_daemon_kotlin_payload_contracts_and_zero_legacy_leaks(self) -> None:
        daemon_cpp = (DAEMON_DIR / "main.cpp").read_text(encoding="utf-8")
        vpn_exec_cpp = (DAEMON_DIR / "vpn_exec.cpp").read_text(encoding="utf-8")
        vpn_core_kt = (KOTLIN_DIR / "dev" / "calibox" / "android" / "VpnCore.kt").read_text(
            encoding="utf-8"
        )
        status_svc_kt = (
            KOTLIN_DIR / "dev" / "calibox" / "android" / "StatusService.kt"
        ).read_text(encoding="utf-8")
        deployer_kt = (
            KOTLIN_DIR / "dev" / "calibox" / "android" / "app" / "Deployer.kt"
        ).read_text(encoding="utf-8")
        payload_cfg = json.loads((PAYLOAD_DIR / "config.json").read_text(encoding="utf-8"))
        stop_sh = (PAYLOAD_DIR / "stop.sh").read_text(encoding="utf-8")

        # Shared profile path parity
        shared_profile = "/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml"
        self.assertEqual(payload_cfg["profile"], shared_profile)
        self.assertIn(f'PROFILE_PATH: String = "{shared_profile}"', vpn_core_kt)
        self.assertIn(f'profile = "{shared_profile}"', daemon_cpp)

        # Abstract alive socket & deployment directory parity
        self.assertIn('ALIVE_SOCKET = "dev.calibox.tsu.7f3c91.alive"', status_svc_kt)
        self.assertIn('kServiceAliveSocket[] = "dev.calibox.tsu.7f3c91.alive"', daemon_cpp)
        self.assertIn('kControlSocketPath = "/data/adb/calibox/run/control.sock"', daemon_cpp)
        self.assertIn('kDeploymentDirectory = "/data/adb/calibox"', daemon_cpp)
        self.assertIn('DIR: String = "/data/adb/calibox"', deployer_kt)

        # Service process name & VPN TUN fd parity
        self.assertIn('kServiceProcess = "dev.calibox.tsu:service"', daemon_cpp)
        self.assertIn("SERVICE=dev.calibox.tsu:service", stop_sh)
        self.assertIn("TUN_FD: Int = 3", vpn_core_kt)
        self.assertIn("kTunFd = 3;", vpn_exec_cpp)

        # Zero legacy package identifier leaks across production sources
        # (except Deployer.kt's explicit PREVIOUS_APP_PROFILES one-time migration path)
        leaks: list[str] = []
        for scan_root in (APP_MAIN, DAEMON_DIR, PAYLOAD_DIR):
            for f in scan_root.rglob("*"):
                if not f.is_file() or f.suffix in (".png", ".webp", ".ttf", ".jar"):
                    continue
                text = f.read_text(encoding="utf-8", errors="ignore")
                if "dev.mihomod" in text:
                    leaks.append(f"{f.relative_to(ANDROID_ROOT)}: dev.mihomod")
                if f.name != "Deployer.kt" and "com.calimoe.calibox" in text:
                    leaks.append(f"{f.relative_to(ANDROID_ROOT)}: com.calimoe.calibox")
        self.assertEqual(leaks, [])


if __name__ == "__main__":
    unittest.main()
