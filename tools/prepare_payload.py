#!/usr/bin/env python3
"""Stage public templates and a checksum-pinned core; preserve existing local payloads."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile
import subprocess
import sys
from io import BytesIO

ROOT = Path(__file__).resolve().parents[1]


def replace(source, target, executable=False):
    target.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary = tempfile.mkstemp(prefix=target.name + '.', dir=target.parent)
    try:
        with os.fdopen(fd, 'wb') as out:
            shutil.copyfileobj(source, out)
            out.flush()
            os.fsync(out.fileno())
        os.chmod(temporary, 0o755 if executable else 0o600)
        os.replace(temporary, target)
    finally:
        Path(temporary).unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=ROOT / 'dist')
    parser.add_argument('--core', type=Path, help='Use an explicit local Android arm64 core')
    parser.add_argument('--offline', action='store_true', help='Require an existing core')
    args = parser.parse_args()
    dest = args.output.resolve()
    core = dest / 'work-dir/calibox-core'
    core.parent.mkdir(parents=True, exist_ok=True)
    # Always sync start.sh / stop.sh from payload/ so stale dist/ scripts never get bundled.
    for name in ('start.sh', 'stop.sh'):
        target = dest / name
        with (ROOT / 'payload' / name).open('rb') as source:
            replace(source, target, executable=True)
    config_target = dest / 'config.json'
    if not config_target.exists():
        with (ROOT / 'payload/config.json').open('rb') as source:
            replace(source, config_target, executable=False)
    else:
        try:
            existing = json.loads(config_target.read_text(encoding='utf-8'))
        except Exception:
            existing = None
        if isinstance(existing, dict):
            changed = False
            for key in ('workdir', 'binary', 'profile_helper'):
                val = existing.get(key)
                if isinstance(val, str) and '/data/adb/mihomo/' in val:
                    existing[key] = val.replace('/data/adb/mihomo/', '/data/adb/calibox/')
                    changed = True
            if isinstance(existing.get('binary'), str) and existing['binary'].endswith('/work-dir/mihomo'):
                existing['binary'] = existing['binary'][:-len('/work-dir/mihomo')] + '/work-dir/calibox-core'
                changed = True
            if existing.get('dashboard_url') == 'https://metacubex.github.io/metacubexd':
                existing['dashboard_url'] = 'https://cdash.koi.ci'
                changed = True
            if changed:
                replace(BytesIO((json.dumps(existing, indent=2) + '\n').encode()), config_target, executable=False)
    provenance = dest / 'payload-sources.json'
    if args.core:
        with args.core.open('rb') as source:
            validate_core(source)
            replace(source, core, executable=True)
        metadata = {'origin': 'local override', 'source': 'Supply the source for your chosen core'}
    elif core.is_file():
        print('Keeping existing core')
        metadata = json.loads(provenance.read_text()) if provenance.is_file() else {'origin': 'existing local core'}
    elif args.offline:
        parser.error('No core available; run without --offline or pass --core PATH')
    else:
        subprocess.run([sys.executable, str(ROOT / 'tools/build_core.py'), '--output', str(core)], check=True)
        metadata = json.loads(provenance.read_text())
    with core.open('rb') as source:
        validate_core(source)
    with core.open('rb') as source:
        digest = hashlib.file_digest(source, 'sha256').hexdigest()
        if metadata.get('binary_sha256', digest) != digest:
            metadata = {'origin': 'modified local core'}
        metadata['binary_sha256'] = digest
    replace(BytesIO((json.dumps(metadata, indent=2) + '\n').encode()), provenance)
    link_helper(core, dest / 'profile-helper')
    print('Payload prepared in ' + str(dest))


def digest_of(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def link_helper(core, helper):
    """Point profile-helper at the current core; the APK ships both as one libcalibox.so."""
    fd, staged = tempfile.mkstemp(prefix=helper.name + '.', dir=helper.parent)
    os.close(fd)
    os.unlink(staged)
    try:
        try:
            os.link(core, staged)
        except OSError:
            shutil.copy2(core, staged)
        os.replace(staged, helper)
    finally:
        Path(staged).unlink(missing_ok=True)
    core_digest, helper_digest = digest_of(core), digest_of(helper)
    if core_digest != helper_digest:
        raise RuntimeError(f'{helper} (sha256 {helper_digest}) differs from {core} (sha256 {core_digest}); '
                           'both are packaged as libcalibox.so, so they must be the same file')


def validate_core(source):
    header = source.read(20)
    if header[:5] != b'\x7fELF\x02' or int.from_bytes(header[18:20], 'little') != 183:
        raise RuntimeError('Core must be an Android arm64 ELF executable')
    body = source.read()
    if b'calibox-bridge-v1' not in body and b'mihomod-bridge-v1' not in body:
        raise RuntimeError('Core lacks the calibox/mihomod bridge; build it with tools/build_core.py')
    source.seek(0)


if __name__ == '__main__':
    main()
