"""A07 — autoridade de recuperação sob custódia voluntária (verificação WebAuthn/passkey).

Quem libera é a pessoa de confiança, não o administrador do aparelho nem do coordenador. Cada
agente fixa a chave pública da passkey do custodiante (credential id, SPKI P-256, rp_id e origem)
e só executa uma ação de recuperação mediante uma asserção WebAuthn cujo desafio é o SHA-256 do
pedido canônico. Coordenador e portal apenas transportam: quem controla o coordenador (o próprio
usuário) não consegue forjar uma liberação. A asserção não concede acesso administrativo nem a dados.

Pedido canônico (linhas)::

    relapseguard-recovery-v1
    <request_id>  <device_id>  <action>  <created_at>  <expires_at>   (uma linha cada)

Mesmas regras em Kotlin (``core/Recovery.kt``); casos em ``protocol/fixtures/v1/recovery-cases.json``.
Requer o pacote ``cryptography`` só para verificar assinaturas.
"""

from __future__ import annotations

import base64
import hashlib
import json
import re
from dataclasses import dataclass

ACTIONS = frozenset({"end_sessions", "cancel_permanent", "reduce_policy_now", "disable_detector",
                     "uninstall_agent", "change_custodian"})
_ID = re.compile(r"[A-Za-z0-9-]{8,64}")
_UTC = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z", re.ASCII)
MAX_VALIDITY_MS = 24 * 3_600_000


def b64u(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode("ascii")


def unb64u(s: str) -> bytes:
    if not isinstance(s, str) or not re.fullmatch(r"[A-Za-z0-9_-]*", s):
        raise ValueError("b64url")
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


@dataclass(frozen=True)
class Request:
    request_id: str
    device_id: str
    action: str
    created_at: str
    expires_at: str

    def canonical(self) -> bytes:
        return "\n".join(["relapseguard-recovery-v1", self.request_id, self.device_id, self.action,
                          self.created_at, self.expires_at]).encode("utf-8")

    def challenge(self) -> bytes:
        return hashlib.sha256(self.canonical()).digest()


@dataclass(frozen=True)
class Custodian:
    credential_id: str     # b64url
    public_key_spki: str   # b64url DER
    rp_id: str
    origin: str


@dataclass(frozen=True)
class Grant:
    request_id: str
    credential_id: str
    authenticator_data: str
    client_data_json: str
    signature: str


def _ms(s: str) -> int | None:
    from .protocol import _instant_ms
    return _instant_ms(s) if isinstance(s, str) and _UTC.fullmatch(s) else None


def check_request(r: Request) -> str:
    if not (_ID.fullmatch(r.request_id) and _ID.fullmatch(r.device_id)):
        return "request id"
    if r.action not in ACTIONS:
        return "action"
    c, e = _ms(r.created_at), _ms(r.expires_at)
    if c is None or e is None or not 0 < e - c <= MAX_VALIDITY_MS:
        return "validity"
    return ""


def verify(r: Request, g: Grant, cust: Custodian, now_ms: int, used: set[str], last_counter: int = 0) -> tuple[str, int]:
    """Devolve ('', contador) se a liberação é válida; senão (motivo, last_counter)."""
    from cryptography.exceptions import InvalidSignature
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec

    why = check_request(r)
    if why:
        return why, last_counter
    if g.request_id != r.request_id:
        return "request mismatch", last_counter
    if r.request_id in used:
        return "reused", last_counter
    if not _ms(r.created_at) <= now_ms < _ms(r.expires_at):
        return "expired", last_counter
    if g.credential_id != cust.credential_id:
        return "credential", last_counter
    try:
        cdj = unb64u(g.client_data_json)
        ad = unb64u(g.authenticator_data)
        sig = unb64u(g.signature)
        cd = json.loads(cdj)
    except ValueError:
        return "encoding", last_counter
    if not isinstance(cd, dict) or cd.get("type") != "webauthn.get":
        return "type", last_counter
    if cd.get("challenge") != b64u(r.challenge()):
        return "challenge", last_counter
    if cd.get("origin") != cust.origin:
        return "origin", last_counter
    if len(ad) < 37 or ad[:32] != hashlib.sha256(cust.rp_id.encode()).digest():
        return "rp", last_counter
    flags = ad[32]
    if not flags & 0x01:
        return "user_presence", last_counter
    if not flags & 0x04:
        return "user_verification", last_counter
    counter = int.from_bytes(ad[33:37], "big")
    if counter and last_counter and counter <= last_counter:
        return "counter", last_counter
    try:
        key = serialization.load_der_public_key(unb64u(cust.public_key_spki))
        if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
            return "key", last_counter
        key.verify(sig, ad + hashlib.sha256(cdj).digest(), ec.ECDSA(hashes.SHA256()))
    except (InvalidSignature, ValueError):
        return "signature", last_counter
    return "", max(counter, last_counter)
