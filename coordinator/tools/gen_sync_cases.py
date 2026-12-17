"""Gera protocol/fixtures/v1/sync-cases.json: mensagens reais do coordenador (estado retido, recibo,
concessão) para o cliente Kotlin (D05). Chave de dispositivo de TESTE fixa e sem uso real."""

import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "coordinator"))
from relapseguard import envelope  # noqa: E402
from relapseguard.registry import Outcome, Registry, iso  # noqa: E402

KEY = bytes(range(32))
NOW = 1_797_510_600_000  # 2026-12-17T12:30:00Z
rec = json.loads((ROOT / "protocol/fixtures/v1/recovery-cases.json").read_text())
valid = next(c for c in rec["cases"] if c["name"] == "valid")

reg = Registry()
reg.add_device("phone-aaaa", {"instagram", "dating"}, True, NOW)
reg.db.execute("UPDATE devices SET key_hex=? WHERE device_id='phone-aaaa'", (KEY.hex(),))
reg.add_device("pc-bbbbbbbb", {"instagram", "dating"}, True, NOW)
body = json.dumps({"protocol_version": 1, "event_id": "evt-pc-000001", "session_id": "ses-pc-000001",
                   "device_id": "pc-bbbbbbbb", "event_type": "risk_trigger", "risk_code": "known_profile",
                   "policy_version": 1, "catalog_version": 1, "scope": ["dating", "instagram"],
                   "started_at": iso(NOW - 600_000), "expires_at": iso(NOW - 600_000 + 6 * 3_600_000),
                   "duration_s": 6 * 3600})
ev = envelope.Envelope("event", "pc-bbbbbbbb", 1, iso(NOW), body)
out = reg.accept_event(ev, NOW)
assert out.result == "accepted", out
reg.set_custodian(rec["custodian"])
state, state_seq = reg.state_message("phone-aaaa", NOW)

reg.db.execute("INSERT INTO recovery(request_id,device_id,body,action,expires_ms,created_ms) VALUES(?,?,?,?,?,?)",
               ("req-00000001", "phone-aaaa", json.dumps(valid["request"]), "end_sessions", NOW + 1_800_000, NOW))
_, grant = reg.store_grant("req-00000001", valid["grant"], NOW)
receipt = reg.receipt("phone-aaaa", Outcome("accepted", "", "evt-ph-000001"), NOW)

doc = {"_comment": "D05: mensagens geradas pelo coordenador Python. Chave de TESTE fixa (bytes 0..31), sem uso real.",
       "device_id": "phone-aaaa", "key_hex": KEY.hex(), "now_ms": NOW, "state": state, "state_seq": state_seq,
       "receipt": receipt, "grant": grant, "request": valid["request"]}
(ROOT / "protocol/fixtures/v1/sync-cases.json").write_text(json.dumps(doc, indent=1, ensure_ascii=False) + "\n")
print("ok")
