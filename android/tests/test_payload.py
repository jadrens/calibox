import gzip
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def load(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'tools' / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


prepare = load('prepare_payload')
verify = load('verify_apk')
builder = load('build_core')
ELF = b'\x7fELF\x02' + bytes(13) + (183).to_bytes(2, 'little') + bytes(100) + b'protect,profile-defaults,geox'


class PayloadTests(unittest.TestCase):
    def test_missing_or_invalid_core_source_is_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            missing = root / 'missing-core'
            with patch('sys.argv', ['build_core', '--source', str(missing), '--test-only']):
                with self.assertRaisesRegex(RuntimeError, 'not found'):
                    builder.main()
            invalid = root / 'invalid-core'
            invalid.mkdir()
            (invalid / 'Cargo.toml').write_text('[package]\nname = "something-else"\n')
            with patch('sys.argv', ['build_core', '--source', str(invalid), '--test-only']):
                with self.assertRaisesRegex(RuntimeError, 'calibox-core'):
                    builder.main()
            valid = root / 'valid-core'
            valid.mkdir()
            (valid / 'Cargo.toml').write_text('[package]\nname = "calibox-core"\nversion = "0.1.0"\n')
            with patch('sys.argv', ['build_core', '--source', str(valid), '--test-only']):
                builder.main()

    def test_incompatible_core_is_rejected_and_marker_accepted(self):
        with self.assertRaisesRegex(RuntimeError, 'lacks Android VPN/profile support'):
            prepare.validate_core(io.BytesIO(ELF.replace(b'protect,profile-defaults,geox', b'legacy')))
        prepare.validate_core(io.BytesIO(ELF))

    def test_invalid_override_preserves_existing_core(self):
        with tempfile.TemporaryDirectory() as work:
            dest = Path(work) / 'dist'
            core = dest / 'work-dir/calibox-core'
            core.parent.mkdir(parents=True)
            core.write_bytes(ELF)
            invalid = Path(work) / 'wrong-core'
            invalid.write_bytes(b'not an Android executable')
            with patch('sys.argv', ['prepare', '--output', str(dest), '--core', str(invalid)]):
                with self.assertRaises(RuntimeError):
                    prepare.main()
            self.assertEqual(core.read_bytes(), ELF)

    def test_source_build_failure_installs_no_core(self):
        with tempfile.TemporaryDirectory() as work:
            dest = Path(work) / 'dist'
            with patch('sys.argv', ['prepare', '--output', str(dest)]), patch.object(
                    prepare.subprocess, 'run', side_effect=RuntimeError('build failed')):
                with self.assertRaisesRegex(RuntimeError, 'build failed'):
                    prepare.main()
            self.assertFalse((dest / 'work-dir/calibox-core').exists())

    def test_templates_and_local_override(self):
        with tempfile.TemporaryDirectory() as work:
            dest = Path(work) / 'dist'
            core = Path(work) / 'core'
            core.write_bytes(ELF)
            with patch('sys.argv', ['prepare', '--output', str(dest), '--core', str(core)]):
                prepare.main()
            config = dest / 'config.json'
            config.write_text('preserve local settings')
            with patch('sys.argv', ['prepare', '--output', str(dest), '--offline']):
                prepare.main()
            self.assertEqual(config.read_text(), 'preserve local settings')
            self.assertFalse((dest / 'clash_profile.yaml').exists())
            self.assertEqual(json.loads((dest / 'payload-sources.json').read_text())['binary_sha256'],
                             hashlib.sha256(ELF).hexdigest())

    def test_rebuilt_core_relinks_profile_helper(self):
        with tempfile.TemporaryDirectory() as work:
            dest = Path(work) / 'dist'
            core = Path(work) / 'core'
            core.write_bytes(ELF)
            with patch('sys.argv', ['prepare', '--output', str(dest), '--core', str(core)]):
                prepare.main()
            helper = dest / 'profile-helper'
            self.assertTrue(helper.samefile(dest / 'work-dir/calibox-core'))
            # build_core.py replaces the core by rename, leaving the old helper inode behind.
            rebuilt = dest / 'work-dir/calibox-core.new'
            rebuilt.write_bytes(ELF + b'rebuilt')
            prepare.os.replace(rebuilt, dest / 'work-dir/calibox-core')
            self.assertNotEqual(helper.read_bytes(), ELF + b'rebuilt')
            prepare.link_helper(dest / 'work-dir/calibox-core', helper)
            self.assertEqual(helper.read_bytes(), ELF + b'rebuilt')
            with patch('sys.argv', ['prepare', '--output', str(dest), '--offline']):
                prepare.main()
            self.assertTrue(helper.samefile(dest / 'work-dir/calibox-core'))

    def test_mismatched_profile_helper_fails_clearly(self):
        with tempfile.TemporaryDirectory() as work:
            core = Path(work) / 'calibox-core'
            core.write_bytes(ELF)

            def stale_link(source, target):
                Path(target).write_bytes(b'stale core')
            with patch.object(prepare.os, 'link', side_effect=stale_link):
                with self.assertRaisesRegex(RuntimeError, 'libcalibox.so'):
                    prepare.link_helper(core, Path(work) / 'profile-helper')

    def test_apk_rejects_incomplete_tampered_and_private_payloads(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / 'app.apk'
            files = {'lib/arm64-v8a/libcalibox.so': ELF, 'lib/arm64-v8a/libvpnexec.so': ELF,
                     'assets/payload/caliboxd': ELF, 'assets/payload/start.sh': b'DIR=/data/adb/calibox\n',
                     'assets/payload/stop.sh': b'DIR=/data/adb/calibox\nSERVICE=dev.calibox.tsu:service\n',
                     'assets/payload/config.json': b'{"workdir":"/data/adb/calibox/work-dir","profile":"/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml"}',
                     'assets/licenses/NOTICE.txt': b'notices'}
            entries = []
            for name in ('caliboxd', 'calibox-core', 'profile-helper', 'start.sh', 'stop.sh', 'config.json'):
                archive = 'lib/arm64-v8a/libcalibox.so' if name in ('calibox-core', 'profile-helper') else 'assets/payload/' + name
                data = files[archive]
                entry = {'name': name, 'size': len(data), 'sha256': hashlib.sha256(data).hexdigest()}
                if name in ('calibox-core', 'profile-helper'):
                    entry['lib'] = 'libcalibox.so'
                entries.append(entry)
            files['assets/payload/manifest.json'] = json.dumps({'files': entries}).encode()

            def write(contents):
                with zipfile.ZipFile(path, 'w') as apk:
                    for name, data in contents.items():
                        apk.writestr(name, data)

            write(files)
            verify.verify(path)
            for forbidden in (
                'assets/payload/clash_profile.yaml',
                'assets/payload/select.db',
                'assets/payload/stat.db',
                'assets/payload/fakeip.db',
                'assets/payload/panel.json',
                'assets/payload/profile-override.yaml',
                'assets/payload/history.db-wal',
                'assets/payload/cache.db-shm',
                'assets/payload/clash_profile.yaml.runtime.yaml',
            ):
                write({**files, forbidden: b'private'})
                with self.assertRaisesRegex(ValueError, 'Private runtime'):
                    verify.verify(path)
            # Multi-ABI or unknown-ABI APKs are rejected
            write({**files, 'lib/x86_64/libcalibox.so': ELF})
            with self.assertRaisesRegex(ValueError, 'one known ABI'):
                verify.verify(path)
            # Missing third-party NOTICE.txt is rejected
            write({k: v for k, v in files.items() if k != 'assets/licenses/NOTICE.txt'})
            with self.assertRaisesRegex(ValueError, 'Third-party notices missing'):
                verify.verify(path)
            # Valid x86_64 single-ABI APK passes verification
            elf_x64 = b'\x7fELF\x02' + bytes(13) + (62).to_bytes(2, 'little') + bytes(100) + b'protect,profile-defaults,geox'
            x64_files = {
                k.replace('arm64-v8a', 'x86_64'): (elf_x64 if v == ELF else v)
                for k, v in files.items()
            }
            x64_entries = []
            for name in ('caliboxd', 'calibox-core', 'profile-helper', 'start.sh', 'stop.sh', 'config.json'):
                archive = 'lib/x86_64/libcalibox.so' if name in ('calibox-core', 'profile-helper') else 'assets/payload/' + name
                data = x64_files[archive]
                entry = {'name': name, 'size': len(data), 'sha256': hashlib.sha256(data).hexdigest()}
                if name in ('calibox-core', 'profile-helper'):
                    entry['lib'] = 'libcalibox.so'
                x64_entries.append(entry)
            x64_files['assets/payload/manifest.json'] = json.dumps({'files': x64_entries}).encode()
            write(x64_files)
            verify.verify(path)
            stale_stop = b'DIR=/data/adb/calibox\nSERVICE=com.calimoe.calibox:service\n'
            stale_entries = [
                {**e, 'size': len(stale_stop), 'sha256': hashlib.sha256(stale_stop).hexdigest()}
                if e['name'] == 'stop.sh' else e for e in entries
            ]
            write({
                **files,
                'assets/payload/stop.sh': stale_stop,
                'assets/payload/manifest.json': json.dumps({'files': stale_entries}).encode(),
            })
            with self.assertRaisesRegex(ValueError, 'dev.calibox.tsu'):
                verify.verify(path)
            write({**files, 'assets/payload/caliboxd': b'corrupted'})
            with self.assertRaisesRegex(ValueError, 'mismatch'):
                verify.verify(path)
            write({name: value for name, value in files.items() if 'libvpnexec' not in name})
            with self.assertRaises(KeyError):
                verify.verify(path)

    def test_payload_templates_use_calibox_root_dir(self):
        cfg = json.loads((ROOT / 'payload/config.json').read_text())
        self.assertEqual(cfg['workdir'], '/data/adb/calibox/work-dir')
        self.assertEqual(cfg['binary'], '/data/adb/calibox/work-dir/calibox-core')
        self.assertEqual(cfg['profile_helper'], '/data/adb/calibox/profile-helper')
        self.assertEqual(cfg['dashboard_url'], 'https://cdash.koi.ci')
        self.assertEqual(cfg['core_restart_delay_ms'], 1000)
        self.assertIn('DIR=/data/adb/calibox', (ROOT / 'payload/start.sh').read_text())
        self.assertIn('$DIR/caliboxd', (ROOT / 'payload/start.sh').read_text())
        self.assertIn('$DIR/calibox.log', (ROOT / 'payload/start.sh').read_text())
        self.assertIn('DIR=/data/adb/calibox', (ROOT / 'payload/stop.sh').read_text())
        self.assertIn('$DIR/caliboxd', (ROOT / 'payload/stop.sh').read_text())
        self.assertIn('SERVICE=dev.calibox.tsu:service', (ROOT / 'payload/stop.sh').read_text())

    def test_prepare_refreshes_stale_scripts_and_preserves_config(self):
        with tempfile.TemporaryDirectory() as work:
            dest = Path(work) / 'dist'
            core = Path(work) / 'core'
            core.write_bytes(ELF)
            dest.mkdir(parents=True)
            (dest / 'start.sh').write_text('#!/system/bin/sh\nDIR=/tmp/old\n')
            (dest / 'stop.sh').write_text('#!/system/bin/sh\nDIR=/tmp/old\n')
            (dest / 'config.json').write_text(json.dumps({
                'workdir': '/data/adb/calibox/work-dir',
                'binary': '/data/adb/calibox/work-dir/calibox-core',
                'profile_helper': '/data/adb/calibox/profile-helper',
                'dashboard_url': 'https://cdash.koi.ci',
                'watchdog_interval_ms': 1500,
                'core_restart_delay_ms': 1000,
            }))
            with patch('sys.argv', ['prepare', '--output', str(dest), '--core', str(core)]):
                prepare.main()
            self.assertIn('DIR=/data/adb/calibox', (dest / 'start.sh').read_text())
            self.assertIn('DIR=/data/adb/calibox', (dest / 'stop.sh').read_text())
            preserved = json.loads((dest / 'config.json').read_text())
            self.assertEqual(preserved['workdir'], '/data/adb/calibox/work-dir')
            self.assertEqual(preserved['binary'], '/data/adb/calibox/work-dir/calibox-core')
            self.assertEqual(preserved['profile_helper'], '/data/adb/calibox/profile-helper')
            self.assertEqual(preserved['dashboard_url'], 'https://cdash.koi.ci')
            self.assertEqual(preserved['watchdog_interval_ms'], 1500)

