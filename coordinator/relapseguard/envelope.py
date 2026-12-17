"""D03 — envelope autenticado v1 para o transporte (MQTT ou outro).

Cada mensagem entre agente e coordenador é assinada com HMAC-SHA256 sob a chave individual do
dispositivo (32 bytes, provisionada pelo coordenador). A autenticação independe do broker: um
cliente que consiga publicar no tópico de outro dispositivo, ou um broker comprometido, não forja
eventos nem estados. Anti-replay por ``seq`` estritamente crescente por (dispositivo, direção).

Forma canônica assinada (linhas separadas por ``\\n``, sem ambiguidade de serialização JSON)::

    relapseguard-envelope-v1
    <kind>
    <device_id>
    <seq>
    <sent_at>
    <body>            # o corpo é uma string JSON já serializada, assinada byte a byte

Mesma regra em Kotlin (``core/Envelope.kt``); casos compartilhados em
``protocol/fixtures/v1/envelope-cases.json``.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import re
from dataclasses import dataclass

VERSION = 1
KINDS = frozenset({"event", "ack", "state", "receipt", "recovery_request", "recovery_grant"})
_ID = re.compile(r"[A-Za-z0-9-]{8,64}")
_UTC = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?Z", re.ASCII)
_KEYS = frozenset({"v", "kind", "device_id", "seq", "sent_at", "body", "mac"})
MAX_BODY = 16 * 1024


class InvalidEnvelope(ValueError):
    def __init__(self, reason: str):
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class Envelope:
    kind: str
    device_id: str
    seq: int
    sent_at: str
    body: str


def canonical(e: Envelope) -> bytes:
    return "\n".join(["relapseguard-envelope-v1", e.kind, e.device_id, str(e.seq), e.sent_at, e.body]).encode("utf-8")


def mac(key: bytes, e: Envelope) -> str:
    return hmac.new(key, canonical(e), hashlib.sha256).hexdigest()


def seal(key: bytes, e: Envelope) -> str:
    return json.dumps({"v": VERSION, "kind": e.kind, "device_id": e.device_id, "seq": e.seq,
                       "sent_at": e.sent_at, "body": e.body, "mac": mac(key, e)}, separators=(",", ":"))


def _no_dup(pairs):
    if len({k for k, _ in pairs}) != len(pairs):
        raise InvalidEnvelope("not json")
    return dict(pairs)


def parse(raw: str | bytes) -> tuple[Envelope, str]:
    """Valida a forma (sem verificar o MAC). Devolve o envelope e o MAC informado."""
    if isinstance(raw, bytes):
        try:
            raw = raw.decode("utf-8")
        except UnicodeDecodeError:
            raise InvalidEnvelope("not json") from None
    try:
        o = json.loads(raw, object_pairs_hook=_no_dup)
    except InvalidEnvelope:
        raise
    except ValueError:
        raise InvalidEnvelope("not json") from None
    if not isinstance(o, dict) or set(o) != _KEYS:
        raise InvalidEnvelope("fields")
    if o["v"] != VERSION or isinstance(o["v"], bool):
        raise InvalidEnvelope("version")
    if o["kind"] not in KINDS:
        raise InvalidEnvelope("kind")
    if not isinstance(o["device_id"], str) or not _ID.fullmatch(o["device_id"]):
        raise InvalidEnvelope("device_id")
    seq = o["seq"]
    if not isinstance(seq, int) or isinstance(seq, bool) or not 1 <= seq <= 2**53:
        raise InvalidEnvelope("seq")
    if not isinstance(o["sent_at"], str) or not _UTC.fullmatch(o["sent_at"]):
        raise InvalidEnvelope("sent_at")
    if not isinstance(o["body"], str) or len(o["body"].encode("utf-8")) > MAX_BODY:
        raise InvalidEnvelope("body")
    if not isinstance(o["mac"], str) or not re.fullmatch(r"[0-9a-f]{64}", o["mac"]):
        raise InvalidEnvelope("mac format")
    return Envelope(o["kind"], o["device_id"], seq, o["sent_at"], o["body"]), o["mac"]


def open_(key: bytes, raw: str | bytes) -> Envelope:
    """Valida forma e MAC (comparação em tempo constante)."""
    e, m = parse(raw)
    if not hmac.compare_digest(mac(key, e), m):
        raise InvalidEnvelope("mac")
    return e
