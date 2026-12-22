#!/usr/bin/env python3
"""Verify required payload files, architecture, hashes, and exclusion of private runtime data."""
import argparse
import hashlib
import json
from pathlib import PurePosixPath
import zipfile


def verify(path):
    with zipfile.ZipFile(path) as apk:
        names = set(apk.namelist())
        for name in names:
            if PurePosixPath(name).name in (
                'clash_profile.yaml',
                'cache.db',
                'select.db',
                'config.db',
                'history.db',
                'update.sh',
                'profile-options.json',
            ) or name.endswith('.runtime.yaml'):
                raise ValueError('Private runtime file bundled: ' + name)
        manifest = json.loads(apk.read('assets/payload/manifest.json'))
        entries = {entry['name']: entry for entry in manifest['files']}
        for name in ('caliboxd', 'calibox-core', 'profile-helper', 'config.json', 'start.sh', 'stop.sh'):
            if name not in entries:
                raise ValueError('Required payload missing: ' + name)
        for entry in entries.values():
            name = ('lib/arm64-v8a/' + entry['lib'] if 'lib' in entry
                    else 'assets/payload/' + entry['name'])
            data = apk.read(name)
            if len(data) != entry['size'] or hashlib.sha256(data).hexdigest() != entry['sha256']:
                raise ValueError('Payload digest/size mismatch: ' + name)
        for name in ('lib/arm64-v8a/libcalibox.so', 'lib/arm64-v8a/libvpnexec.so',
                     'assets/payload/caliboxd'):
            header = apk.read(name)[:20]
            if header[:5] != b'\x7fELF\x02' or int.from_bytes(header[18:20], 'little') != 183:
                raise ValueError('Not an arm64 ELF: ' + name)
        core_bytes = apk.read('lib/arm64-v8a/libcalibox.so')
        if b'calibox-bridge-v1' not in core_bytes and b'mihomod-bridge-v1' not in core_bytes:
            raise ValueError('Bundled core lacks the VPN protection/profile bridge')
        for payload_text in ('assets/payload/config.json', 'assets/payload/start.sh', 'assets/payload/stop.sh'):
            text = apk.read(payload_text).decode('utf-8', errors='replace')
            if '/data/adb/mihomo' in text:
                raise ValueError(f'{payload_text} still references /data/adb/mihomo')
            if payload_text != 'assets/payload/start.sh':
                if 'dev.calibox.tsu' not in text:
                    raise ValueError(f'{payload_text} missing dev.calibox.tsu')
                if 'com.calimoe.calibox' in text:
                    raise ValueError(f'{payload_text} still references com.calimoe.calibox')
        if 'assets/licenses/NOTICE.txt' not in names:
            raise ValueError('Third-party notices missing')
    print('APK payload verified: ' + str(path))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk')
    verify(parser.parse_args().apk)
