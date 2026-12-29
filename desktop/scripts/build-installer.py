"""Builds the Windows installer next to a portable package: build-installer.py <zip> <version> <arch> [offline WebView2 installer]"""

import os
import pathlib
import subprocess
import sys
import tempfile
import zipfile

package, version, arch = pathlib.Path(sys.argv[1]).resolve(), sys.argv[2], sys.argv[3]
script = pathlib.Path(__file__).resolve().parent.parent / "src-tauri/windows/setup.iss"
name = package.name.removesuffix("-portable.zip") + ("-setup-webview2" if len(sys.argv) > 4 else "-setup")
webview = [f"/DWebView={pathlib.Path(sys.argv[4]).resolve()}"] if len(sys.argv) > 4 else []
compiler = os.environ.get("ISCC", r"C:\InnoSetup\ISCC.exe")
with tempfile.TemporaryDirectory() as folder:
    with zipfile.ZipFile(package) as files:
        files.extractall(folder)
    subprocess.run(
        [compiler, "/Qp", f"/DName={version}", f"/DArch={arch}", f"/DSource={folder}\\Calibox", f"/O{package.parent}", f"/F{name}", *webview, str(script)],
        check=True,
    )
