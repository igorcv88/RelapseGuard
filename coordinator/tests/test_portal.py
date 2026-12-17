"""A07: portal do custodiante sobre HTTP local (sem WebAuthn real: só fluxo e controles de acesso)."""

import json
import os
import threading
import unittest
import urllib.error
import urllib.request

from relapseguard import envelope, portal
from relapseguard.registry import Registry, iso, now_ms
from relapseguard.service import Coordinator


class PortalTest(unittest.TestCase):
    def setUp(self):
        self.reg = Registry()
        self.key = self.reg.add_device("phone-aaaa", {"instagram"}, True)
        self.coord = Coordinator(self.reg)
        self.pubs = []
        cfg = {"portal_key": "k" * 32, "rp_id": "custodia.example.org", "origin": "https://custodia.example.org"}
        self.srv = portal.serve(self.coord, self.pubs.extend, threading.Lock(), cfg, host="127.0.0.1", port=0)
        self.base = f"http://127.0.0.1:{self.srv.server_address[1]}"

    def tearDown(self):
        self.srv.shutdown()

    def call(self, path, body=None, key=None):
        req = urllib.request.Request(self.base + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json", **({"X-Portal-Key": key} if key else {})})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read()), r.headers
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read()), e.headers

    def test_flow(self):
        code, _, h = self.call("/api/pending")
        self.assertEqual(403, code)
        self.assertIn("default-src 'self'", h["Content-Security-Policy"])
        tok = self.reg.custodian_setup_token()
        reg_body = {"token": "errado", "credential_id": "Y3JlZA", "public_key_spki": "c3BraQ"}
        self.assertEqual(403, self.call("/api/register", reg_body)[0])
        self.assertEqual(200, self.call("/api/register", dict(reg_body, token=tok))[0])
        self.assertEqual(403, self.call("/api/register", dict(reg_body, token=tok))[0])  # uso único
        self.assertTrue(any(p.topic.endswith("/state") for p in self.pubs))
        now = now_ms()
        body = json.dumps({"request_id": "req-00000001", "device_id": "phone-aaaa", "action": "end_sessions",
                           "created_at": iso(now // 1000 * 1000), "expires_at": iso(now // 1000 * 1000 + 3_600_000)})
        self.coord.handle("rg/v1/phone-aaaa/up", envelope.seal(self.key, envelope.Envelope("recovery_request", "phone-aaaa", 1, iso(now), body)), now)
        code, d, _ = self.call("/api/pending", key="k" * 32)
        self.assertEqual((200, True, 1), (code, d["custodian_registered"], len(d["requests"])))
        self.assertIn("req-00000001", d["challenges"])
        g = {"request_id": "req-00000001", "credential_id": "Y3JlZA", "authenticator_data": "YQ", "client_data_json": "Yg", "signature": "Yw"}
        self.assertEqual(403, self.call("/api/grant", g)[0])
        self.assertEqual(200, self.call("/api/grant", g, key="k" * 32)[0])
        rec = [p for p in self.pubs if p.topic == "rg/v1/phone-aaaa/recovery"]
        self.assertEqual("recovery_grant", envelope.open_(self.key, rec[0].payload).kind)
        self.assertEqual([], self.call("/api/pending", key="k" * 32)[1]["requests"])

    def test_static_pages(self):
        for p in ("/register", "/custodian", "/portal.js"):
            with urllib.request.urlopen(self.base + p) as r:
                self.assertEqual(200, r.status)


if __name__ == "__main__":
    unittest.main()


class ProvisionTest(unittest.TestCase):
    def test_devices_and_invite_written_once(self):
        import tempfile
        from relapseguard.__main__ import provision
        reg = Registry()
        with tempfile.TemporaryDirectory() as d:
            cfg = {"devices": [{"id": "phone-aaaa", "scope": "instagram"}], "revoked": [],
                   "custodian_invite": True, "origin": "https://custodia.example.org", "portal_key": "k" * 32}
            provision(reg, cfg, d)
            first = open(os.path.join(d, "device-phone-aaaa.txt")).read()
            self.assertIn("key_hex=", first)
            self.assertEqual(oct(os.stat(os.path.join(d, "device-phone-aaaa.txt")).st_mode & 0o777), "0o600")
            invite = open(os.path.join(d, "custodian-invite.txt")).read()
            provision(reg, cfg, d)
            self.assertEqual(first, open(os.path.join(d, "device-phone-aaaa.txt")).read())
            self.assertEqual(invite, open(os.path.join(d, "custodian-invite.txt")).read())
            self.assertEqual(reg.devices(), ["phone-aaaa"])
