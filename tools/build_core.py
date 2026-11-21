#!/usr/bin/env python3
"""Build the selected Mihomo source with the standalone Android VPN bridge."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, help='Preserve a local Mihomo fork and its module replacements')
    parser.add_argument('--output', type=Path, default=ROOT / 'dist/work-dir/mihomo')
    parser.add_argument('--build-dir', type=Path, default=ROOT / '.ai-data/core-build')
    parser.add_argument('--test-only', action='store_true', help='Prepare source and run bridge regressions only')
    args = parser.parse_args()
    build = args.build_dir.resolve()
    build.mkdir(parents=True, exist_ok=True)
    source = build / 'source'
    if source.exists():
        shutil.rmtree(source)
    lock = json.loads((ROOT / 'payload.lock.json').read_text())['mihomo']
    if args.source:
        original = args.source.resolve()
        shutil.copytree(original, source, ignore=shutil.ignore_patterns('.git', 'bin', 'build', '.ai-data', '.claude', '.codex'))
        replacements = json.loads(subprocess.check_output(['go', 'mod', 'edit', '-json'], cwd=source)).get('Replace') or []
        for replacement in replacements:
            target = replacement['New']
            if not target.get('Version') and target['Path'].startswith('.'):
                old = replacement['Old']['Path']
                if replacement['Old'].get('Version'): old += '@' + replacement['Old']['Version']
                subprocess.run(['go', 'mod', 'edit', '-replace=' + old + '=' + str((original / target['Path']).resolve())], cwd=source, check=True)
        revision = subprocess.check_output(['git', 'rev-parse', '--short', 'HEAD'], cwd=original, text=True).strip()
        version = 'alpha-' + revision + '+mihomod'
        metadata = {'origin': 'local fork with mihomod bridge', 'revision': revision}
    else:
        archive_url = lock['source_archive']
        print('Downloading pinned Mihomo source', flush=True)
        with tempfile.TemporaryFile() as archive:
            request = urllib.request.Request(archive_url, headers={'User-Agent': 'mihomod-build'})
            with urllib.request.urlopen(request, timeout=120) as response: shutil.copyfileobj(response, archive)
            archive.seek(0)
            digest = hashlib.file_digest(archive, 'sha256').hexdigest()
            if lock.get('source_sha256') and digest != lock['source_sha256']:
                raise RuntimeError('Mihomo source checksum mismatch')
            archive.seek(0)
            with tempfile.TemporaryDirectory(dir=build) as extracted:
                with tarfile.open(fileobj=archive, mode='r:gz') as tar: tar.extractall(extracted, filter='data')
                roots = list(Path(extracted).iterdir())
                if len(roots) != 1: raise RuntimeError('Unexpected source archive layout')
                shutil.move(str(roots[0]), source)
        version = lock['version'] + '+mihomod'
        metadata = {'origin': 'pinned Mihomo source with mihomod bridge', 'source': lock['source'],
                    'source_archive': archive_url, 'source_sha256': digest, 'version': version}
    shutil.copytree(ROOT / 'tools/core/bridge', source / 'component/mihomodbridge')
    shutil.copy2(ROOT / 'tools/core/main.go', source / 'zzzz_mihomod.go')
    android_rules = source / 'listener/sing_tun/server_android.go'
    contents = android_rules.read_text()
    signature = 'func (l *Listener) buildAndroidRules(tunOptions *tun.Options) error {'
    if signature not in contents:
        raise RuntimeError('Unsupported core: Android TUN entry point changed')
    if 'len(tunOptions.IncludePackage)' not in contents:
        contents = contents.replace(signature, signature + '\n\t// VpnService owns routing; an unprivileged core cannot read the Android package database.\n\tif len(tunOptions.IncludePackage) == 0 && len(tunOptions.ExcludePackage) == 0 { return nil }', 1)
        android_rules.write_text(contents)
    subprocess.run(['gofmt', '-w', 'zzzz_mihomod.go', 'component/mihomodbridge'], cwd=source, check=True)
    subprocess.run(['go', 'test', './component/mihomodbridge'], cwd=source, check=True)
    if args.test_only: return
    ndk = Path(os.environ.get('ANDROID_NDK_HOME') or os.environ.get('ANDROID_NDK_ROOT') or '/opt/android-ndk')
    compilers = list(ndk.glob('toolchains/llvm/prebuilt/*/bin/aarch64-linux-android26-clang'))
    if not compilers: raise RuntimeError('Android NDK arm64 API 26 compiler not found')
    env = os.environ.copy()
    temporary = build / 'tmp'
    temporary.mkdir(exist_ok=True)
    env['GOTMPDIR'] = str(temporary)
    # Match Mihomo's Android Makefile: the standalone core does not need CGo/JNI.
    env.update(GOOS='android', GOARCH='arm64', CGO_ENABLED='0', CC=str(compilers[0]), GOEXPERIMENT='nodwarf5')
    artifact = build / 'mihomo-android-arm64'
    subprocess.run(['go', 'build', '-tags', 'with_gvisor', '-trimpath', '-buildvcs=false',
                    '-ldflags=-s -w -X github.com/metacubex/mihomo/constant.Version=' + version,
                    '-o', str(artifact), '.'], cwd=source, env=env, check=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    staged = args.output.with_name(args.output.name + '.new')
    shutil.copy2(artifact, staged)
    staged.chmod(0o755)
    os.replace(staged, args.output)
    # dist/profile-helper is a hard link to the core; os.replace above left it on the old inode.
    if args.output.parent.name == 'work-dir':
        spec = importlib.util.spec_from_file_location('prepare_payload', Path(__file__).with_name('prepare_payload.py'))
        payload = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(payload)
        payload.link_helper(args.output, args.output.parent.parent / 'profile-helper')
    metadata['binary_sha256'] = hashlib.sha256(args.output.read_bytes()).hexdigest()
    (args.output.parent.parent / 'payload-sources.json').write_text(json.dumps(metadata, indent=2) + '\n')
    print('Built bridged core: ' + str(args.output))


if __name__ == '__main__':
    main()
