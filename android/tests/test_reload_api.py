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


@unittest.skipUnless(shutil.which('calibox-core'), 'host calibox-core binary unavailable')
class ReloadApiTest(unittest.TestCase):
    def test_inline_reload_preserves_path_guard(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            home = root / 'work-dir'
            home.mkdir()
            with socket.socket() as listener:
                listener.bind(('127.0.0.1', 0))
                port = listener.getsockname()[1]
            with socket.socket() as socks_listener:
                socks_listener.bind(('127.0.0.1', 0))
                socks_port = socks_listener.getsockname()[1]
            profile = root / 'app-files' / 'runtime.yaml'
            profile.parent.mkdir()
            other = root / 'app-files' / 'other.yaml'
            other.write_text('{}')
            config = {
                'config': {'data-dir': str(home), 'mode': 'rule'},
                # Without a secret the core only allows reloading the file it started with.
                'api': {'enable': True, 'listen': f'127.0.0.1:{port}', 'secret': 'test'},
                'dns': {'enable': False},
                'inbounds': [{'name': 'local', 'type': 'socks5', 'listen': f'127.0.0.1:{socks_port}'}],
                'route': ['MATCH,DIRECT'],
            }
            # JSON is valid YAML. No DNS, GEO data, proxy listeners or internet traffic.
            profile.write_text(json.dumps(config))
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            opener.addheaders = [('Authorization', 'Bearer test')]
            url = f'http://127.0.0.1:{port}/configs'
            with subprocess.Popen(
                ['calibox-core', '-c', str(profile)],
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
                        reload({'path': str(other)})
                    self.assertEqual(rejected.exception.code, 400)
                    rejected.exception.close()

                    with opener.open(url, timeout=5) as response:
                        initial_cfg = json.load(response)
                    self.assertIn('log-level', initial_cfg)
                    self.assertIn('allow-lan', initial_cfg)
                    self.assertIn('ipv6', initial_cfg['dns'])
                    self.assertNotIn('ipv6', initial_cfg)

                    config['config']['mode'] = 'direct'
                    profile.write_text(json.dumps(config))
                    with reload({'payload': profile.read_text()}) as response:
                        self.assertEqual(response.status, 204)
                    with opener.open(url, timeout=5) as response:
                        self.assertEqual(json.load(response)['mode'], 'direct')

                    with reload({'path': '', 'payload': ''}) as response:
                        self.assertEqual(response.status, 204)

                    restart_req = urllib.request.Request(
                        f'http://127.0.0.1:{port}/restart',
                        method='POST',
                        data=json.dumps({'path': '', 'payload': ''}).encode(),
                        headers={'Content-Type': 'application/json'},
                    )
                    with opener.open(restart_req, timeout=5) as response:
                        self.assertEqual(response.status, 204)

                    with opener.open(f'http://127.0.0.1:{port}/traffic?interval=100', timeout=5) as response:
                        traffic = json.loads(response.readline().decode())
                    self.assertIn('upTotal', traffic)
                    self.assertIn('downTotal', traffic)
                finally:
                    process.terminate()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=5)
