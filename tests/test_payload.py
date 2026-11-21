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
ELF = b'\x7fELF\x02' + bytes(13) + (183).to_bytes(2, 'little') + bytes(100) + b'mihomod-bridge-v1'


class PayloadTests(unittest.TestCase):
    def test_wrong_source_checksum_is_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / 'payload.lock.json').write_text(json.dumps({'mihomo': {
                'source_archive': 'https://example.invalid/core.tar.gz',
                'source_sha256': '0' * 64}}))
            with patch.object(builder, 'ROOT', root), patch('sys.argv', [
                    'build_core', '--build-dir', str(root / 'build'), '--test-only']), patch.object(
                    builder.urllib.request, 'urlopen', return_value=io.BytesIO(b'wrong source')):
                with self.assertRaisesRegex(RuntimeError, 'source checksum mismatch'):
                    builder.main()

    def test_legacy_core_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, 'lacks the Mihomod bridge'):
            prepare.validate_core(io.BytesIO(ELF.replace(b'mihomod-bridge-v1', b'legacy')))

    def test_invalid_override_preserves_existing_core(self):
        with tempfile.TemporaryDirectory() as work:
            dest = Path(work) / 'dist'
            core = dest / 'work-dir/mihomo'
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
                    prepare.subprocess, 'run', side_effect=RuntimeError('source checksum mismatch')):
                with self.assertRaisesRegex(RuntimeError, 'checksum mismatch'):
                    prepare.main()
            self.assertFalse((dest / 'work-dir/mihomo').exists())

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
            self.assertTrue(helper.samefile(dest / 'work-dir/mihomo'))
            # build_core.py replaces the core by rename, leaving the old helper inode behind.
            rebuilt = dest / 'work-dir/mihomo.new'
            rebuilt.write_bytes(ELF + b'rebuilt')
            prepare.os.replace(rebuilt, dest / 'work-dir/mihomo')
            self.assertNotEqual(helper.read_bytes(), ELF + b'rebuilt')
            prepare.link_helper(dest / 'work-dir/mihomo', helper)
            self.assertEqual(helper.read_bytes(), ELF + b'rebuilt')
            with patch('sys.argv', ['prepare', '--output', str(dest), '--offline']):
                prepare.main()
            self.assertTrue(helper.samefile(dest / 'work-dir/mihomo'))

    def test_mismatched_profile_helper_fails_clearly(self):
        with tempfile.TemporaryDirectory() as work:
            core = Path(work) / 'mihomo'
            core.write_bytes(ELF)

            def stale_link(source, target):
                Path(target).write_bytes(b'stale core')
            with patch.object(prepare.os, 'link', side_effect=stale_link):
                with self.assertRaisesRegex(RuntimeError, 'libmihomo.so'):
                    prepare.link_helper(core, Path(work) / 'profile-helper')

    def test_apk_rejects_incomplete_tampered_and_private_payloads(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / 'app.apk'
            files = {'lib/arm64-v8a/libmihomo.so': ELF, 'lib/arm64-v8a/libvpnexec.so': ELF,
                     'assets/payload/mihomod': ELF, 'assets/payload/start.sh': b'start',
                     'assets/payload/stop.sh': b'stop', 'assets/payload/config.json': b'{}',
                     'assets/licenses/NOTICE.txt': b'notices'}
            entries = []
            for name in ('mihomod', 'mihomo', 'profile-helper', 'start.sh', 'stop.sh', 'config.json'):
                archive = 'lib/arm64-v8a/libmihomo.so' if name in ('mihomo', 'profile-helper') else 'assets/payload/' + name
                data = files[archive]
                entry = {'name': name, 'size': len(data), 'sha256': hashlib.sha256(data).hexdigest()}
                if name in ('mihomo', 'profile-helper'):
                    entry['lib'] = 'libmihomo.so'
                entries.append(entry)
            files['assets/payload/manifest.json'] = json.dumps({'files': entries}).encode()

            def write(contents):
                with zipfile.ZipFile(path, 'w') as apk:
                    for name, data in contents.items():
                        apk.writestr(name, data)

            write(files)
            verify.verify(path)
            write({**files, 'assets/payload/clash_profile.yaml': b'private'})
            with self.assertRaisesRegex(ValueError, 'Private runtime'):
                verify.verify(path)
            write({**files, 'assets/payload/mihomod': b'corrupted'})
            with self.assertRaisesRegex(ValueError, 'mismatch'):
                verify.verify(path)
            write({name: value for name, value in files.items() if 'libvpnexec' not in name})
            with self.assertRaises(KeyError):
                verify.verify(path)
