#!/usr/bin/env python3
"""Downloads a calibox-core release for one target and unpacks it.

  tools/fetch-core.py <linux|windows|android>-<x86_64|arm64>[-noncommercial] <directory>

core.sha256 has the SHA-256 of every file, copied from SHA256SUMS of the release. The release is
the one in the file names.
"""

import hashlib
import io
import os
import re
import shutil
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

URL = os.environ.get("CALIBOX_CORE_URL", "https://github.com/jadrens/calibox-core/releases/download")


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    target, output = sys.argv[1], Path(sys.argv[2])
    sums = (Path(__file__).resolve().parent.parent / "core.sha256").read_text()
    match = re.search(rf"^([0-9a-f]{{64}})  (calibox-core-(.+)-{re.escape(target)}\.(?:tar\.gz|zip))$", sums, re.M)
    if not match:
        sys.exit(f"core.sha256 has no file for {target}")
    sha256, name, version = match.groups()
    with urllib.request.urlopen(f"{URL}/{version}/{name}", timeout=120) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != sha256:
        sys.exit(f"{name} does not match core.sha256")
    output.mkdir(parents=True)
    if name.endswith(".zip"):
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            archive.extractall(output)
    else:
        with tarfile.open(fileobj=io.BytesIO(data)) as archive:
            archive.extractall(output, filter="data")
    [directory] = output.iterdir()
    for file in directory.iterdir():
        shutil.move(file, output)
    directory.rmdir()
    print(f"{name}: {', '.join(sorted(file.name for file in output.iterdir()))}")


if __name__ == "__main__":
    main()
