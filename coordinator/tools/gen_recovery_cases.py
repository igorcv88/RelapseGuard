"""Gera protocol/fixtures/v1/recovery-cases.json com uma chave de TESTE descartável (a privada não é guardada)."""

import hashlib
import json
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
from cryptography.hazmat.primitives import hashes, serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ec  # noqa: E402

from relapseguard.recovery import Request, b64u  # noqa: E402

RP, ORIGIN = "custodia.example.org", "https://custodia.example.org"
key = ec.generate_private_key(ec.SECP256R1())
other = ec.generate_private_key(ec.SECP256R1())
spki = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
cred = b64u(b"credential-test-0001")
req = Request("req-00000001", "phone-aaaa", "end_sessions", "2026-12-17T12:00:00Z", "2026-12-17T13:00:00Z")


def grant(r=req, k=key, rp=RP, origin=ORIGIN, flags=0x05, counter=0, typ="webauthn.get", challenge=None, cred_id=cred, request_id=None):
    ad = hashlib.sha256(rp.encode()).digest() + bytes([flags]) + counter.to_bytes(4, "big")
    cdj = json.dumps({"type": typ, "challenge": challenge or b64u(r.challenge()), "origin": origin, "crossOrigin": False},
                     separators=(",", ":")).encode()
    sig = k.sign(ad + hashlib.sha256(cdj).digest(), ec.ECDSA(hashes.SHA256()))
    return {"request_id": request_id or r.request_id, "credential_id": cred_id, "authenticator_data": b64u(ad),
            "client_data_json": b64u(cdj), "signature": b64u(sig)}


def req_json(r):
    return {"request_id": r.request_id, "device_id": r.device_id, "action": r.action, "created_at": r.created_at, "expires_at": r.expires_at}


NOW = 1_797_510_600_000  # 12:30Z
other_req = Request("req-00000002", "phone-aaaa", "uninstall_agent", "2026-12-17T12:00:00Z", "2026-12-17T13:00:00Z")
g_ok = grant()
tampered_sig = dict(g_ok, signature=b64u(bytes(70)))
cases = [
    {"name": "valid", "request": req_json(req), "grant": g_ok, "now_ms": NOW, "reason": ""},
    {"name": "valid_counter", "request": req_json(req), "grant": grant(counter=7), "now_ms": NOW, "reason": "", "counter": 7},
    {"name": "grant_for_other_action", "request": req_json(other_req), "grant": dict(grant(), request_id=other_req.request_id), "now_ms": NOW, "reason": "challenge"},
    {"name": "expired", "request": req_json(req), "grant": g_ok, "now_ms": NOW + 3_600_000, "reason": "expired"},
    {"name": "not_yet_valid", "request": req_json(req), "grant": g_ok, "now_ms": NOW - 3_600_000, "reason": "expired"},
    {"name": "reused", "request": req_json(req), "grant": g_ok, "now_ms": NOW, "used": [req.request_id], "reason": "reused"},
    {"name": "other_credential", "request": req_json(req), "grant": dict(g_ok, credential_id=b64u(b"x" * 16)), "now_ms": NOW, "reason": "credential"},
    {"name": "signed_by_other_key", "request": req_json(req), "grant": grant(k=other), "now_ms": NOW, "reason": "signature"},
    {"name": "signature_zeroed", "request": req_json(req), "grant": tampered_sig, "now_ms": NOW, "reason": "signature"},
    {"name": "wrong_origin", "request": req_json(req), "grant": grant(origin="https://evil.example.net"), "now_ms": NOW, "reason": "origin"},
    {"name": "wrong_rp", "request": req_json(req), "grant": grant(rp="evil.example.net"), "now_ms": NOW, "reason": "rp"},
    {"name": "create_not_get", "request": req_json(req), "grant": grant(typ="webauthn.create"), "now_ms": NOW, "reason": "type"},
    {"name": "no_user_verification", "request": req_json(req), "grant": grant(flags=0x01), "now_ms": NOW, "reason": "user_verification"},
    {"name": "no_user_presence", "request": req_json(req), "grant": grant(flags=0x04), "now_ms": NOW, "reason": "user_presence"},
    {"name": "counter_regressed", "request": req_json(req), "grant": grant(counter=3), "now_ms": NOW, "last_counter": 5, "reason": "counter"},
    {"name": "unknown_action", "request": dict(req_json(req), action="root_shell"), "grant": g_ok, "now_ms": NOW, "reason": "action"},
    {"name": "validity_over_24h", "request": dict(req_json(req), expires_at="2026-12-19T12:00:00Z"), "grant": g_ok, "now_ms": NOW, "reason": "validity"},
]
doc = {"_comment": "Autoridade de recuperação (A07). Chave de TESTE descartável; a privada não existe mais. rp/origem fictícios (RFC 2606).",
       "custodian": {"credential_id": cred, "public_key_spki": b64u(spki), "rp_id": RP, "origin": ORIGIN}, "cases": cases}
out = pathlib.Path(__file__).resolve().parents[2] / "protocol" / "fixtures" / "v1" / "recovery-cases.json"
out.write_text(json.dumps(doc, indent=2) + "\n", encoding="utf-8")
print(out, len(cases))
