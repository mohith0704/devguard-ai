import contextlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
from threading import Thread
import unittest

from release_smoke import READY, ROOT, verify_config, verify_live


class SmokeTest(unittest.TestCase):
    def setUp(self):
        self.requests = []
        self.readiness = (200, b'{"status":"ready"}')
        self.allow_origin = None
        test = self

        class Fixture(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                test.requests.append((self.command, self.path))
                if self.path == READY:
                    status, body = test.readiness
                    self.send_response(status)
                    self.send_header("Content-Type", "application/json")
                else:
                    body = b"<title>DevGuard AI</title>"
                    self.send_response(200)
                    self.send_header("Content-Type", "text/html")
                self.end_headers()
                self.wfile.write(body)

            def do_OPTIONS(self):
                test.requests.append((self.command, self.path))
                if self.headers["Origin"] == test.origin:
                    self.send_response(200)
                    self.send_header("Access-Control-Allow-Origin", test.allow_origin or test.origin)
                    self.send_header("Access-Control-Allow-Methods", "GET,POST")
                    self.send_header("Access-Control-Allow-Headers", "Content-Type")
                else:
                    self.send_response(403)
                self.end_headers()

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
        self.origin = f"http://127.0.0.1:{self.server.server_port}"
        thread = Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)
        self.enterContext(contextlib.redirect_stdout(io.StringIO()))

    def test_checks_only_readiness_frontend_and_preflights(self):
        verify_live(self.origin, self.origin)
        self.assertEqual(self.requests, [
            ("GET", READY), ("GET", "/"), ("OPTIONS", "/api/v1/scans"), ("OPTIONS", "/api/v1/scans"),
        ])

    def test_unavailable_readiness(self):
        self.readiness = (503, b"private fixture details")
        with self.assertRaisesRegex(ValueError, "^API readiness returned HTTP 503$"):
            verify_live(self.origin, self.origin)
        self.assertEqual(self.requests, [("GET", READY)])

    def test_unexpected_readiness_payload(self):
        self.readiness = (200, b"private fixture details")
        with self.assertRaisesRegex(ValueError, "^API readiness did not return the expected JSON$"):
            verify_live(self.origin, self.origin)

    def test_rejects_wildcard_cors(self):
        self.allow_origin = "*"
        with self.assertRaisesRegex(ValueError, "did not allow the exact frontend origin"):
            verify_live(self.origin, self.origin)


class ConfigurationTest(unittest.TestCase):
    def test_current_configuration(self):
        with contextlib.redirect_stdout(io.StringIO()):
            verify_config()

    def test_rejects_inline_render_secrets(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ("render.yaml", "backend/Dockerfile", "frontend/vercel.json"):
                destination = root / name
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy(ROOT / name, destination)
            blueprint = root / "render.yaml"
            blueprint.write_text(blueprint.read_text().replace("sync: false", "value: fixture", 1))
            with self.assertRaisesRegex(ValueError, "dashboard"):
                verify_config(root)
