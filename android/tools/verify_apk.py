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
        machines = {'arm64-v8a': 183, 'x86_64': 62}
        abis = {name.split('/')[1] for name in names if name.startswith('lib/')}
        if len(abis) != 1 or not abis <= machines.keys():
            raise ValueError('Expected libraries for one known ABI, got: ' + ', '.join(sorted(abis)))
        abi = abis.pop()
        for name in names:
            fname = PurePosixPath(name).name
            if fname in (
                'clash_profile.yaml',
                'cache.db',
                'select.db',
                'config.db',
                'history.db',
                'stat.db',
                'fakeip.db',
                'panel.json',
                'update.sh',
                'profile-options.json',
                'profile-override.yaml',
            ) or name.endswith(('.runtime.yaml', '.db-wal', '.db-shm')):
                raise ValueError('Private runtime file bundled: ' + name)
        manifest = json.loads(apk.read('assets/payload/manifest.json'))
        entries = {entry['name']: entry for entry in manifest['files']}
        for name in ('caliboxd', 'calibox-core', 'profile-helper', 'config.json', 'start.sh', 'stop.sh'):
            if name not in entries:
                raise ValueError('Required payload missing: ' + name)
        for entry in entries.values():
            name = (f'lib/{abi}/' + entry['lib'] if 'lib' in entry
                    else 'assets/payload/' + entry['name'])
            data = apk.read(name)
            if len(data) != entry['size'] or hashlib.sha256(data).hexdigest() != entry['sha256']:
                raise ValueError('Payload digest/size mismatch: ' + name)
        for name in (f'lib/{abi}/libcalibox.so', f'lib/{abi}/libvpnexec.so',
                     'assets/payload/caliboxd'):
            header = apk.read(name)[:20]
            if header[:5] != b'\x7fELF\x02' or int.from_bytes(header[18:20], 'little') != machines[abi]:
                raise ValueError(f'Not an {abi} ELF: ' + name)
        core_bytes = apk.read(f'lib/{abi}/libcalibox.so')
        if b'protect,profile-defaults,geox' not in core_bytes:
            raise ValueError('Bundled core lacks Android VPN/profile support')
        for payload_text in ('assets/payload/config.json', 'assets/payload/start.sh', 'assets/payload/stop.sh'):
            text = apk.read(payload_text).decode('utf-8', errors='replace')
            if '/data/adb/calibox' not in text:
                raise ValueError(f'{payload_text} missing /data/adb/calibox')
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
