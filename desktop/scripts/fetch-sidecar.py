"""Extract a checksum-pinned upstream Mihomo release binary for Tauri."""

import gzip
import hashlib
import io
from pathlib import Path
import sys
import urllib.request
import zipfile

VERSION = "v1.19.34"
ASSETS = {
    ("darwin", "amd64"): "703bceaa494732fa456f47e6ac2f06bf0bc5593d4c927d5f61e10f1a31039c37",
    ("darwin", "arm64"): "1a7a20eca63fbbaec90137717465bfde488d0db2a3a79b8fadebf9b2545b6e4c",
    ("linux", "amd64"): "2763f5b414527f7baf6dc57e3f82f3ab561eedf34bfd7c2f2cde1f7e592efe06",
    ("linux", "arm64"): "daaf78a6240a282cdfd75bcbf98fe321f6bd52765cc29e79f344191198f0b50f",
    ("windows", "amd64"): "cd6738d4648cc1a5f48049a1343b697ab510889d648f045c5c780fc1ab443a79",
    ("windows", "arm64"): "076cb04a21377675bcf009b8d1dd83006ce2464aa537e37bce1faf6d3504f554",
}


def main(platform, arch, output):
    stem = f"mihomo-{platform}-{arch}"
    if arch == "amd64":
        stem += "-compatible"
    extension = "zip" if platform == "windows" else "gz"
    asset = f"{stem}-{VERSION}.{extension}"
    url = f"https://github.com/MetaCubeX/mihomo/releases/download/{VERSION}/{asset}"
    print(f"Downloading {url}", flush=True)
    with urllib.request.urlopen(url, timeout=120) as response:
        archive = response.read()
    if hashlib.sha256(archive).hexdigest() != ASSETS[platform, arch]:
        raise RuntimeError(f"Mihomo archive checksum mismatch: {asset}")
    if platform == "windows":
        with zipfile.ZipFile(io.BytesIO(archive)) as bundle:
            executables = [name for name in bundle.namelist() if name.lower().endswith(".exe")]
            if len(executables) != 1:
                raise RuntimeError(f"Expected one Mihomo executable in {asset}")
            binary = bundle.read(executables[0])
    else:
        binary = gzip.decompress(archive)
    target = Path(output)
    target.write_bytes(binary)
    target.chmod(0o755)


if __name__ == "__main__":
    main(*sys.argv[1:])
