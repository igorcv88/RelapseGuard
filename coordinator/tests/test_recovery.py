"""A07: casos compartilhados da autoridade de recuperação (mesmos do Kotlin)."""

import json
import os
import pathlib
import unittest

try:
    import cryptography  # noqa: F401
    HAVE = True
except ImportError:
    HAVE = False

from relapseguard import recovery

CASES = pathlib.Path(__file__).resolve().parents[2] / "protocol" / "fixtures" / "v1" / "recovery-cases.json"


if not HAVE and os.environ.get("RG_REQUIRE_CRYPTO") == "1":
    raise RuntimeError("cryptography obrigatório no CI")


@unittest.skipUnless(HAVE, "cryptography ausente")
class RecoveryCases(unittest.TestCase):
    def test_cases(self):
        doc = json.loads(CASES.read_text(encoding="utf-8"))
        cust = recovery.Custodian(**doc["custodian"])
        for c in doc["cases"]:
            with self.subTest(c["name"]):
                why, counter = recovery.verify(recovery.Request(**c["request"]), recovery.Grant(**c["grant"]), cust,
                                               c["now_ms"], set(c.get("used", [])), c.get("last_counter", 0))
                self.assertEqual(c["reason"], why)
                if not why:
                    self.assertEqual(c.get("counter", 0), counter)


if __name__ == "__main__":
    unittest.main()
