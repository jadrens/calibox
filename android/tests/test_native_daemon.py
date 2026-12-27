#!/usr/bin/env python3
"""Native C++17 unit and SCM_RIGHTS integration tests for caliboxd and calibox-vpn-exec."""

import array
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import uuid
from pathlib import Path

ANDROID_ROOT = Path(__file__).resolve().parents[1]
DAEMON_DIR = ANDROID_ROOT / "daemon"
CPP_TEST_SRC = ANDROID_ROOT / "tests" / "cpp" / "test_daemon_units.cpp"


def find_cxx() -> str | None:
    for candidate in (
        os.environ.get("CXX"),
        shutil.which("g++"),
        shutil.which("clang++"),
    ):
        if candidate and Path(candidate).is_file():
            return candidate
    return None


class NativeDaemonAndVpnExecTests(unittest.TestCase):
    def test_calibox_vpn_exec_cli_and_scm_rights_fd_handoff(self) -> None:
        cxx = find_cxx()
        if cxx is None:
            self.skipTest("No C++17 compiler available on host")

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            vpn_exec_bin = tmp_path / "calibox-vpn-exec"
            subprocess.run(
                [
                    cxx,
                    "-std=c++17",
                    "-O2",
                    "-Wall",
                    "-Wextra",
                    "-Werror",
                    str(DAEMON_DIR / "src" / "vpn_exec.cpp"),
                    "-o",
                    str(vpn_exec_bin),
                ],
                check=True,
            )

            # 1. Fewer than 2 arguments -> exit code 2
            res_usage = subprocess.run(
                [str(vpn_exec_bin), "only-one-arg"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(res_usage.returncode, 2)
            self.assertIn("usage:", res_usage.stderr)

            # 2. Overlong abstract socket name (> sun_path) -> exit code 1
            res_long = subprocess.run(
                [str(vpn_exec_bin), "x" * 200, "/bin/true"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(res_long.returncode, 1)
            self.assertIn("listen", res_long.stderr)

            # 3. End-to-end SCM_RIGHTS handoff:
            #    - A first peer connection WITHOUT SCM_RIGHTS is ignored cleanly.
            #    - A second peer connection WITH SCM_RIGHTS hands over a pipe/file fd,
            #      which calibox-vpn-exec places onto fd 3 (clearing FD_CLOEXEC) and execs
            #      our probe script with forwarded arguments.
            probe_script = tmp_path / "probe_core.py"
            probe_script.write_text(
                f"#!{sys.executable}\n"
                "import os, sys\n"
                "data = os.read(3, 64).decode('utf-8')\n"
                "print(f'FD3={data}|ARGS={sys.argv[1:]}')\n",
                encoding="utf-8",
            )
            probe_script.chmod(0o755)

            sock_name = f"calibox-vpn-exec-test-{uuid.uuid4().hex[:12]}"
            proc = subprocess.Popen(
                [str(vpn_exec_bin), sock_name, str(probe_script), "-d", "/work", "-c", "cfg.yaml"],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
            try:
                addr = b"\x00" + sock_name.encode("ascii")

                # Wait briefly for abstract socket bind, then send a bogus non-SCM_RIGHTS message
                connected = False
                for _ in range(40):
                    try:
                        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as bogus:
                            bogus.connect(addr)
                            bogus.sendall(b"X")
                        connected = True
                        break
                    except ConnectionRefusedError:
                        time.sleep(0.025)
                self.assertTrue(connected, "calibox-vpn-exec did not bind abstract socket")

                # Process must still be waiting for a valid SCM_RIGHTS descriptor
                self.assertIsNone(proc.poll())

                r_fd, w_fd = os.pipe()
                try:
                    os.write(w_fd, b"tun-packet-ok")
                    os.close(w_fd)
                    w_fd = -1
                    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
                        client.connect(addr)
                        fds = array.array("i", [r_fd])
                        client.sendmsg(
                            [b"\x01"],
                            [(socket.SOL_SOCKET, socket.SCM_RIGHTS, fds)],
                        )
                finally:
                    os.close(r_fd)
                    if w_fd >= 0:
                        os.close(w_fd)

                stdout, stderr = proc.communicate(timeout=5)
                self.assertEqual(proc.returncode, 0, stderr)
                self.assertEqual(
                    stdout.strip(),
                    "FD3=tun-packet-ok|ARGS=['-d', '/work', '-c', 'cfg.yaml']",
                )
            finally:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait()

    def test_caliboxd_cpp_unit_suite(self) -> None:
        cxx = find_cxx()
        if cxx is None:
            self.skipTest("No C++17 compiler available on host")
        if not Path("/usr/include/yaml-cpp/yaml.h").is_file():
            self.skipTest("libyaml-cpp-dev headers not installed on host")

        with tempfile.TemporaryDirectory() as tmp:
            unit_bin = Path(tmp) / "test_daemon_units"
            subprocess.run(
                [
                    cxx,
                    "-std=c++17",
                    "-O2",
                    "-Wall",
                    "-Wextra",
                    "-Wno-unused-function",
                    "-I",
                    str(DAEMON_DIR / "third_party" / "nlohmann-json" / "include"),
                    str(CPP_TEST_SRC),
                    "-lyaml-cpp",
                    "-o",
                    str(unit_bin),
                ],
                check=True,
            )
            res = subprocess.run([str(unit_bin)], capture_output=True, text=True, check=True)
            self.assertIn("caliboxd C++17 unit tests passed", res.stdout)


if __name__ == "__main__":
    unittest.main()
