"""D03/D04: envelope autenticado, registro e coordenador, sem transporte real."""

import json
import unittest

from relapseguard import envelope, protocol
from relapseguard.registry import Registry, iso
from relapseguard.service import Coordinator

T0 = 1_797_508_800_000  # 2026-12-17T12:00:00Z
H = 3_600_000


def event(dev, eid, sid, start=T0, hours=6, risk="known_profile", scope=("instagram", "dating"), seconds=None):
    seconds = seconds if seconds is not None else hours * 3600
    return json.dumps({"protocol_version": 1, "event_id": eid, "session_id": sid, "device_id": dev,
                       "event_type": "risk_trigger", "risk_code": risk, "policy_version": 1, "catalog_version": 1,
                       "scope": sorted(scope), "started_at": iso(start), "expires_at": iso(start + seconds * 1000),
                       "duration_s": seconds})


class Env(unittest.TestCase):
    def setUp(self):
        self.reg = Registry()
        self.k_phone = self.reg.add_device("phone-aaaa", {"instagram", "dating"}, True, T0)
        self.k_pc = self.reg.add_device("pc-bbbbbbbb", {"instagram", "dating"}, True, T0)
        self.k_tv = self.reg.add_device("tv-cccccccc", {"instagram"}, False, T0)
        self.c = Coordinator(self.reg)
        self.seq = 0

    def up(self, dev, key, body, kind="event", now=T0, seq=None, sent=None):
        self.seq += 1
        raw = envelope.seal(key, envelope.Envelope(kind, dev, seq or self.seq, sent or iso(now), body))
        return self.c.handle(f"rg/v1/{dev}/up", raw, now)

    def receipt(self, pubs, dev, key):
        r = [p for p in pubs if p.topic == f"rg/v1/{dev}/receipt"]
        self.assertEqual(1, len(r))
        return json.loads(envelope.open_(key, r[0].payload).body)


class EnvelopeTest(Env):
    def test_forged_mac_wrong_key_replay_and_topic_are_rejected(self):
        body = event("phone-aaaa", "e1111111", "s1111111")
        raw = envelope.seal(self.k_pc, envelope.Envelope("event", "phone-aaaa", 1, iso(T0), body))
        self.assertEqual([], self.c.handle("rg/v1/phone-aaaa/up", raw, T0))
        self.assertEqual(1, self.c.rejections["mac"])
        ok = envelope.seal(self.k_phone, envelope.Envelope("event", "phone-aaaa", 5, iso(T0), body))
        self.assertEqual([], self.c.handle("rg/v1/pc-bbbbbbbb/up", ok, T0))       # tópico de outro
        self.assertTrue(self.c.handle("rg/v1/phone-aaaa/up", ok, T0))
        self.assertEqual([], self.c.handle("rg/v1/phone-aaaa/up", ok, T0))       # replay
        self.assertEqual(1, self.c.rejections["replay"])
        old = envelope.seal(self.k_phone, envelope.Envelope("event", "phone-aaaa", 9, iso(T0 - H), body))
        self.assertEqual([], self.c.handle("rg/v1/phone-aaaa/up", old, T0))
        self.assertEqual(1, self.c.rejections["sent_at window"])

    def test_tampered_body_fails(self):
        raw = json.loads(envelope.seal(self.k_phone, envelope.Envelope("event", "phone-aaaa", 1, iso(T0), "{}")))
        raw["body"] = "{ }"
        with self.assertRaises(envelope.InvalidEnvelope) as x:
            envelope.open_(self.k_phone, json.dumps(raw))
        self.assertEqual("mac", x.exception.reason)


class RegistryTest(Env):
    def test_accept_broadcast_union_and_duplicate_idempotent(self):
        pubs = self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e1111111", "s1111111"))
        self.assertEqual("accepted", self.receipt(pubs, "phone-aaaa", self.k_phone)["result"])
        states = {p.topic: p for p in pubs if p.topic.endswith("/state")}
        self.assertEqual(3, len(states))
        self.assertTrue(all(p.retain for p in states.values()))
        st = json.loads(envelope.open_(self.k_pc, states["rg/v1/pc-bbbbbbbb/state"].payload).body)
        self.assertEqual(["s1111111"], [s["session_id"] for s in st["sessions"]])
        dup = self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e1111111", "s1111111"))
        self.assertEqual("duplicate", self.receipt(dup, "phone-aaaa", self.k_phone)["result"])
        self.assertEqual(1, len(dup))  # sem novo estado

    def test_same_origin_does_not_chain_but_other_origin_coexists(self):
        self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e1111111", "s1111111"))
        again = self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e2222222", "s2222222", start=T0 + H), now=T0 + H)
        self.assertEqual("same_origin_active", self.receipt(again, "phone-aaaa", self.k_phone)["result"])
        pc = self.up("pc-bbbbbbbb", self.k_pc, event("pc-bbbbbbbb", "e3333333", "s3333333", start=T0 + H, hours=4), now=T0 + H)
        self.assertEqual("accepted", self.receipt(pc, "pc-bbbbbbbb", self.k_pc)["result"])
        self.assertEqual(2, len(self.reg.active(T0 + H)))
        # expiração: a do PC (T0+5h) vence antes da do telefone (T0+6h); nenhuma é encurtada.
        self.assertTrue(self.c.tick(T0 + 5 * H + 1))
        self.assertEqual(["s1111111"], [s["session_id"] for s in self.reg.active(T0 + 5 * H + 1)])
        self.assertTrue(self.c.tick(T0 + 6 * H + 1))
        self.assertEqual([], self.reg.active(T0 + 6 * H + 1))
        self.assertEqual([], self.c.tick(T0 + 7 * H))

    def test_expired_future_test_unauthorized_and_origin_mismatch(self):
        r = lambda pubs, d, k: self.receipt(pubs, d, k)
        self.assertEqual("expired", r(self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e4444444", "s4444444", start=T0 - 7 * H)), "phone-aaaa", self.k_phone)["result"])
        fut = r(self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e5555555", "s5555555", start=T0 + H)), "phone-aaaa", self.k_phone)
        self.assertEqual(("rejected", "starts in the future"), (fut["result"], fut["reason"]))
        test = event("phone-aaaa", "e6666666", "s6666666", risk="synthetic_test", seconds=120)
        self.assertEqual("ignored_test", r(self.up("phone-aaaa", self.k_phone, test), "phone-aaaa", self.k_phone)["result"])
        tv = r(self.up("tv-cccccccc", self.k_tv, event("tv-cccccccc", "e7777777", "s7777777")), "tv-cccccccc", self.k_tv)
        self.assertEqual("device cannot originate", tv["reason"])
        mm = r(self.up("pc-bbbbbbbb", self.k_pc, event("phone-aaaa", "e8888888", "s8888888")), "pc-bbbbbbbb", self.k_pc)
        self.assertEqual("origin mismatch", mm["reason"])
        self.assertEqual([], self.reg.active(T0))

    def test_ack_records_coverage_and_persistence(self):
        self.up("phone-aaaa", self.k_phone, event("phone-aaaa", "e1111111", "s1111111"))
        self.up("phone-aaaa", self.k_phone, json.dumps({"state_seq": 2**52, "coverage": {"EXECUTION": "APPLIED"}}), kind="ack")
        h = self.reg.health(T0)
        self.assertEqual({"EXECUTION": "APPLIED"}, h["phone-aaaa"]["coverage"])
        self.assertFalse(h["phone-aaaa"]["state_pending"])
        self.assertTrue(h["pc-bbbbbbbb"]["state_pending"])

    def test_restart_keeps_sessions_and_replay_window(self):
        import os, tempfile
        d = tempfile.mkdtemp()
        reg = Registry(os.path.join(d, "c.db"))
        k = reg.add_device("phone-aaaa", {"instagram"}, True, T0)
        c = Coordinator(reg)
        raw = envelope.seal(k, envelope.Envelope("event", "phone-aaaa", 3, iso(T0), event("phone-aaaa", "e1111111", "s1111111", scope=("instagram",))))
        c.handle("rg/v1/phone-aaaa/up", raw, T0)
        reg2 = Registry(os.path.join(d, "c.db"))
        self.assertEqual(1, len(reg2.active(T0)))
        self.assertEqual([], Coordinator(reg2).handle("rg/v1/phone-aaaa/up", raw, T0))  # replay após reinício


if __name__ == "__main__":
    unittest.main()
