"""D03: casos compartilhados do envelope (mesmos do Kotlin, core/EnvelopeTest)."""

import json
import pathlib
import unittest

from relapseguard import envelope

CASES = pathlib.Path(__file__).resolve().parents[2] / "protocol" / "fixtures" / "v1" / "envelope-cases.json"


class EnvelopeCases(unittest.TestCase):
    def test_cases(self):
        doc = json.loads(CASES.read_text(encoding="utf-8"))
        key = bytes.fromhex(doc["key_hex"])
        for c in doc["cases"]:
            with self.subTest(c["name"]):
                if c["valid"]:
                    e = envelope.open_(key, c["raw"])
                    self.assertEqual(c["raw"], envelope.seal(key, e))
                else:
                    with self.assertRaises(envelope.InvalidEnvelope) as x:
                        envelope.open_(key, c["raw"])
                    self.assertEqual(c["reason"], x.exception.reason)


if __name__ == "__main__":
    unittest.main()
