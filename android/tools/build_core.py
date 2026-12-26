#!/usr/bin/env python3
"""Build the Rust calibox-core binary for Android."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tomllib

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_SOURCE = ROOT.parent.parent / 'calibox-core'


def validate_source(source: Path) -> dict:
    if not source.is_dir():
        raise RuntimeError(f'calibox-core source directory not found: {source}')
    manifest_path = source / 'Cargo.toml'
    if not manifest_path.is_file():
        raise RuntimeError(f'Cargo.toml missing in calibox-core source: {manifest_path}')
    try:
        manifest = tomllib.loads(manifest_path.read_text(encoding='utf-8'))
    except (OSError, tomllib.TOMLDecodeError) as err:
        raise RuntimeError(f'Invalid Cargo.toml in {source}: {err}') from err
    package = manifest.get('package')
    if not isinstance(package, dict) or package.get('name') != 'calibox-core':
        raise RuntimeError(f'Expected package.name == "calibox-core" in {manifest_path}')
    return manifest


def git_revision(source: Path) -> str:
    try:
        return subprocess.check_output(
            ['git', 'rev-parse', '--short', 'HEAD'],
            cwd=source,
            stderr=subprocess.DEVNULL,
            text=True,
        ).strip() or 'unknown'
    except (OSError, subprocess.CalledProcessError):
        return 'unknown'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        '--source',
        type=Path,
        default=DEFAULT_SOURCE if DEFAULT_SOURCE.is_dir() else None,
        help='Path to the calibox-core Rust workspace',
    )
    parser.add_argument('--arch', choices=('arm64', 'x86_64'), default='arm64')
    parser.add_argument('--output', type=Path, default=ROOT / 'dist/work-dir/calibox-core')
    parser.add_argument('--build-dir', type=Path, default=ROOT / '.ai-data/core-build')
    parser.add_argument('--test-only', action='store_true', help='Validate calibox-core source and Cargo.toml only')
    args = parser.parse_args()

    source = (args.source if args.source is not None else DEFAULT_SOURCE).resolve()
    validate_source(source)
    if args.test_only:
        print('Validated calibox-core source: ' + str(source))
        return

    triple = {'arm64': 'aarch64', 'x86_64': 'x86_64'}[args.arch] + '-linux-android'
    variable = triple.replace('-', '_')
    ndk = Path(os.environ.get('ANDROID_NDK_HOME') or os.environ.get('ANDROID_NDK_ROOT') or '/opt/android-ndk')
    compilers = sorted(ndk.glob(f'toolchains/llvm/prebuilt/*/bin/{triple}26-clang'))
    if not compilers:
        raise RuntimeError(f'Android NDK {args.arch} API 26 compiler not found')
    clang = compilers[0]
    llvm_ar = clang.with_name('llvm-ar')
    if not llvm_ar.is_file():
        raise RuntimeError(f'Android NDK llvm-ar not found next to {clang}')
    llvm_strip = clang.with_name('llvm-strip')

    build = args.build_dir.resolve()
    build.mkdir(parents=True, exist_ok=True)
    luajit_mk = build / 'luajit-library.mk'
    luajit_mk.write_text(
        'ifneq ($(findstring luajit-build/src,$(CURDIR)),)\n'
        '.DEFAULT_GOAL := libluajit.a\n'
        'endif\n',
        encoding='utf-8',
    )

    env = os.environ.copy()
    host_cc = env.get('HOST_CC') or '/usr/bin/gcc'
    jobs = env.get('CARGO_BUILD_JOBS') or '12'
    env['CC_' + variable] = str(clang)
    env['AR_' + variable] = str(llvm_ar)
    env[f'CARGO_TARGET_{variable.upper()}_LINKER'] = str(clang)
    env['HOST_CC'] = host_cc
    env['REALGCC'] = host_cc
    env['CC_x86_64_unknown_linux_gnu'] = host_cc
    env['TARGET_AR'] = f'{llvm_ar} rcus'
    env['MAKEFILES'] = str(luajit_mk)

    libgcc = subprocess.check_output([str(clang), '--print-libgcc-file-name'], text=True).strip()
    if libgcc:
        link_arg = f'-C link-arg={libgcc}'
        existing_rustflags = env.get('RUSTFLAGS', '').strip()
        if link_arg not in existing_rustflags:
            env['RUSTFLAGS'] = f'{existing_rustflags} {link_arg}'.strip()

    subprocess.run(
        ['cargo', 'build', '--release', '--locked', '--target', triple, '-j', jobs],
        cwd=source,
        env=env,
        check=True,
    )

    target_dir = Path(env['CARGO_TARGET_DIR']).resolve() if env.get('CARGO_TARGET_DIR') else source / 'target'
    artifact = target_dir / triple / 'release/calibox-core'
    if not artifact.is_file():
        raise RuntimeError(f'Built calibox-core binary not found: {artifact}')

    args.output.parent.mkdir(parents=True, exist_ok=True)
    staged = args.output.with_name(args.output.name + '.new')
    if llvm_strip.is_file():
        subprocess.run([str(llvm_strip), '-o', str(staged), str(artifact)], check=True)
    else:
        shutil.copy2(artifact, staged)
    staged.chmod(0o755)
    os.replace(staged, args.output)

    # dist/profile-helper is a hard link to the core; os.replace above left it on the old inode.
    if args.output.parent.name == 'work-dir':
        spec = importlib.util.spec_from_file_location('prepare_payload', Path(__file__).with_name('prepare_payload.py'))
        payload = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(payload)
        payload.link_helper(args.output, args.output.parent.parent / 'profile-helper')

    revision = git_revision(source)
    metadata = {
        'origin': 'calibox-core',
        'revision': revision,
        'binary_sha256': hashlib.sha256(args.output.read_bytes()).hexdigest(),
    }
    (args.output.parent.parent / 'payload-sources.json').write_text(json.dumps(metadata, indent=2) + '\n')
    print('Built calibox-core: ' + str(args.output))


if __name__ == '__main__':
    main()
