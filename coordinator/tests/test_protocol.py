"""D01: casos compartilhados com o Android (core/ProtocolInteropTest)."""

import json
import pathlib
import unittest

from relapseguard import protocol

CASES = pathlib.Path(__file__).resolve().parents[2] / "protocol" / "fixtures" / "v1" / "cases.json"


class SharedCases(unittest.TestCase):
    def test_shared_cases(self):
        cases = json.loads(CASES.read_text(encoding="utf-8"))["cases"]
        self.assertGreaterEqual(len(cases), 20)
        for c in cases:
            raw = c["raw"] if "raw" in c else json.dumps(c["event"])
            with self.subTest(c["name"]):
                if c["valid"]:
                    e = protocol.decode(raw)
                    self.assertEqual(e, protocol.decode(protocol.encode(e)))
                else:
                    with self.assertRaises(protocol.InvalidEvent) as ctx:
                        protocol.decode(raw)
                    self.assertEqual(c["reason"], ctx.exception.reason)

    def test_canonical_encoding_matches_android_shape(self):
        e = protocol.decode(json.dumps(json.loads(CASES.read_text(encoding="utf-8"))["cases"][0]["event"]))
        out = json.loads(protocol.encode(e))
        self.assertEqual(["dating", "instagram"], out["scope"])
        self.assertEqual("2026-12-17T12:00:00Z", out["started_at"])
        self.assertEqual(21600, out["duration_s"])


if __name__ == "__main__":
    unittest.main()
