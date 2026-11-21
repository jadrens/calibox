"""Local-only regression for shared profiles outside a root core's home."""
import json
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
import unittest
import urllib.error
import urllib.request


@unittest.skipUnless(shutil.which('mihomo'), 'host Mihomo binary unavailable')
class ReloadApiTest(unittest.TestCase):
    def test_inline_reload_preserves_path_guard(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            home = root / 'work-dir'
            home.mkdir()
            with socket.socket() as listener:
                listener.bind(('127.0.0.1', 0))
                port = listener.getsockname()[1]
            profile = root / 'app-files' / 'runtime.yaml'
            profile.parent.mkdir()
            config = {
                'external-controller': f'127.0.0.1:{port}',
                'mode': 'rule', 'log-level': 'silent',
                'dns': {'enable': False}, 'tun': {'enable': False},
                'rules': ['MATCH,DIRECT'],
            }
            # JSON is valid YAML. No DNS, GEO data, proxy listeners or internet traffic.
            profile.write_text(json.dumps(config))
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            url = f'http://127.0.0.1:{port}/configs'
            with subprocess.Popen(
                ['mihomo', '-d', str(home), '-f', str(profile)],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            ) as process:
                try:
                    for _ in range(100):
                        try:
                            with opener.open(url, timeout=.2) as response:
                                self.assertEqual(response.status, 200)
                            break
                        except OSError:
                            if process.poll() is not None:
                                self.fail('test core exited before its API became ready')
                            time.sleep(.02)
                    else:
                        self.fail('test controller did not start')

                    def reload(body):
                        request = urllib.request.Request(
                            url + '?force=true', method='PUT',
                            data=json.dumps(body).encode(),
                            headers={'Content-Type': 'application/json'},
                        )
                        return opener.open(request, timeout=5)

                    with self.assertRaises(urllib.error.HTTPError) as rejected:
                        reload({'path': str(profile), 'payload': ''})
                    self.assertEqual(rejected.exception.code, 400)
                    self.assertIn('SAFE_PATHS', rejected.exception.read().decode())
                    rejected.exception.close()

                    config['mode'] = 'direct'
                    profile.write_text(json.dumps(config))
                    with reload({'payload': profile.read_text()}) as response:
                        self.assertEqual(response.status, 204)
                    with opener.open(url, timeout=5) as response:
                        self.assertEqual(json.load(response)['mode'], 'direct')
                finally:
                    process.terminate()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=5)
