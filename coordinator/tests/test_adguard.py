"""D06: adaptador AdGuard Home contra um servidor HTTP falso (API /control)."""

import base64
import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from relapseguard import adguard

CATALOG = {"services": [
    {"id": "instagram", "category": "instagram", "domains": [
        {"host": "instagram.com", "evidence": "official"},
        {"host": "cdninstagram.com", "evidence": "candidate"}]},
    {"id": "datingx", "category": "dating", "domains": [{"host": "dating.example", "evidence": "official"}]},
]}
ACTIVE = [{"session_id": "s1", "scope": ["instagram"], "expires_at": "2026-12-17T18:00:00Z"}]
USER = ["@@||bank.example^", "||ads.example^", ""]


class Fake(BaseHTTPRequestHandler):
    rules: list = []
    fail = False
    auth = "Basic " + base64.b64encode(b"rg:pw").decode()

    def log_message(self, *a):
        pass

    def _ok(self, body=b""):
        self.send_response(200)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.headers.get("Authorization") != self.auth or Fake.fail:
            self.send_response(401); self.end_headers(); return
        self._ok(json.dumps({"enabled": True, "user_rules": Fake.rules}).encode())

    def do_POST(self):
        if self.headers.get("Authorization") != self.auth or Fake.fail:
            self.send_response(401); self.end_headers(); return
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        Fake.rules = body["rules"]
        self._ok()


class AdGuardTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), Fake)
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.url = f"http://127.0.0.1:{cls.srv.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()

    def setUp(self):
        Fake.rules = list(USER)
        Fake.fail = False

    def adapter(self, clients=("192.168.1.20", "notebook")):
        return adguard.AdGuardAdapter(adguard.AdGuardClient(self.url, "rg", "pw"), CATALOG, list(clients))

    def test_apply_selective_and_preserve(self):
        a = self.adapter()
        a.submit(ACTIVE)
        self.assertTrue(a.apply_once())
        self.assertEqual(Fake.rules[:3], USER)
        block = adguard.current_block(Fake.rules)
        self.assertIn("||instagram.com^$client='192.168.1.20'|'notebook'", block)
        self.assertFalse(any("cdninstagram" in r for r in block))      # candidate fora por padrão
        self.assertFalse(any("dating.example" in r for r in block))    # fora do escopo
        a.submit([])
        self.assertTrue(a.apply_once())
        self.assertEqual(Fake.rules, USER)                              # restaurado exatamente

    def test_idempotent_and_tamper(self):
        a = self.adapter()
        a.submit(ACTIVE)
        a.apply_once()
        snap = list(Fake.rules)
        a.apply_once()
        self.assertEqual(Fake.rules, snap)
        self.assertEqual(a.stats["applied"], 1)
        Fake.rules = list(USER)                     # bloco apagado à mão durante a sessão
        a.apply_once()
        self.assertEqual(Fake.rules, snap)
        self.assertEqual(a.stats["tamper"], 1)
        a.submit(ACTIVE + [{"session_id": "s2", "scope": ["dating"], "expires_at": "2026-12-17T19:00:00Z"}])
        a.apply_once()                              # mudança legítima não conta como tamper
        self.assertEqual(a.stats["tamper"], 1)
        self.assertTrue(any("dating.example" in r for r in Fake.rules))

    def test_no_clients_applies_nothing(self):
        a = self.adapter(clients=())
        a.submit(ACTIVE)
        a.apply_once()
        self.assertEqual(Fake.rules, USER)

    def test_rejects_bad_client_names(self):
        self.assertEqual(adguard.build_block(ACTIVE, CATALOG, ["a'b|c"]), [])

    def test_failure_counted(self):
        Fake.fail = True
        a = self.adapter()
        a.submit(ACTIVE)
        self.assertFalse(a.apply_once())
        self.assertEqual(a.stats["errors"], 1)
        self.assertEqual(a.stats["last_error"], "HTTPError")


if __name__ == "__main__":
    unittest.main()
