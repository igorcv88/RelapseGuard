"""Evento de sessão v1 — implementação de referência do coordenador.

Espelha ``SessionEventCodec`` (Kotlin, ``core/``): mesmas regras e mesmos códigos de motivo,
verificados pelos casos compartilhados em ``protocol/fixtures/v1/cases.json``. O evento não
carrega mensagem, identificador de perfil, URL de conversa nem captura; campos extras são recusados.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from datetime import datetime, timezone

PROTOCOL_VERSION = 1
HOUR_S = 3600
ALLOWED_SESSION_S = frozenset(h * HOUR_S for h in (4, 6, 8, 12, 24))
TEST_SESSION_S = frozenset(m * 60 for m in (2, 5, 15))
EVENT_TYPES = frozenset({"risk_trigger", "voluntary"})
RISK_CODES = frozenset({"known_profile", "contextual_intent", "voluntary", "synthetic_test"})
CATEGORIES = frozenset({"instagram", "dating"})
ALLOWED_KEYS = frozenset({
    "protocol_version", "event_id", "session_id", "device_id", "event_type", "risk_code",
    "policy_version", "catalog_version", "scope", "started_at", "expires_at", "duration_s",
})
_ID = re.compile(r"[A-Za-z0-9-]{8,64}")
_UTC_INSTANT = re.compile(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(\.\d{1,9})?Z", re.ASCII)
_MAX_INT32 = 2**31 - 1


class InvalidEvent(ValueError):
    """Evento recusado; ``reason`` é o código de motivo do contrato."""

    def __init__(self, reason: str):
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class SessionEvent:
    event_id: str
    session_id: str
    device_id: str
    event_type: str
    risk_code: str
    policy_version: int
    catalog_version: int
    scope: frozenset[str]
    started_at_ms: int
    expires_at_ms: int

    @property
    def duration_ms(self) -> int:
        return self.expires_at_ms - self.started_at_ms


def _no_duplicates(pairs):
    keys = [k for k, _ in pairs]
    if len(keys) != len(set(keys)):
        raise InvalidEvent("not json")
    return dict(pairs)


def _int(v) -> int | None:
    # bool é subclasse de int em Python; o contrato não aceita true/false como número.
    return v if isinstance(v, int) and not isinstance(v, bool) else None


def _str(v) -> str | None:
    return v if isinstance(v, str) else None


def _instant_ms(v) -> int | None:
    s = _str(v)
    if s is None:
        return None
    m = _UTC_INSTANT.fullmatch(s)
    if not m:
        return None
    try:
        base = datetime.strptime(m.group(1), "%Y-%m-%dT%H:%M:%S").replace(tzinfo=timezone.utc)
    except ValueError:
        return None
    frac = (m.group(2) or ".")[1:]
    millis = int((frac + "000")[:3]) if frac else 0
    return int(base.timestamp()) * 1000 + millis


def decode(raw: str) -> SessionEvent:
    """Decodifica e valida; lança :class:`InvalidEvent` com o código de motivo."""
    try:
        o = json.loads(raw, object_pairs_hook=_no_duplicates)
    except InvalidEvent:
        raise
    except (ValueError, TypeError):
        raise InvalidEvent("not json") from None
    if not isinstance(o, dict):
        raise InvalidEvent("not json")
    if set(o) - ALLOWED_KEYS:
        raise InvalidEvent("unknown fields")
    if _int(o.get("protocol_version")) != PROTOCOL_VERSION:
        raise InvalidEvent("protocol version")
    ids = [_str(o.get(k)) for k in ("event_id", "session_id", "device_id")]
    if any(i is None or not _ID.fullmatch(i) for i in ids):
        raise InvalidEvent("id format")
    event_type = _str(o.get("event_type"))
    if event_type not in EVENT_TYPES:
        raise InvalidEvent("event_type")
    risk = _str(o.get("risk_code"))
    if risk not in RISK_CODES:
        raise InvalidEvent("risk_code")
    scope_list = o.get("scope")
    if not isinstance(scope_list, list):
        raise InvalidEvent("scope")
    if any(_str(c) not in CATEGORIES for c in scope_list):
        raise InvalidEvent("scope code")
    if len(scope_list) != len(set(scope_list)):
        raise InvalidEvent("scope")
    if "instagram" not in scope_list:
        raise InvalidEvent("scope must include instagram")
    started = _instant_ms(o.get("started_at"))
    if started is None:
        raise InvalidEvent("started_at")
    expires = _instant_ms(o.get("expires_at"))
    if expires is None:
        raise InvalidEvent("expires_at")
    duration = _int(o.get("duration_s"))
    if duration is None or duration * 1000 != expires - started:
        raise InvalidEvent("duration mismatch")
    allowed = TEST_SESSION_S if risk == "synthetic_test" else ALLOWED_SESSION_S
    if (expires - started) % 1000 or (expires - started) // 1000 not in allowed:
        raise InvalidEvent("duration not allowed")
    pv, cv = _int(o.get("policy_version")) or 0, _int(o.get("catalog_version")) or 0
    if not (1 <= pv <= _MAX_INT32 and 1 <= cv <= _MAX_INT32):
        raise InvalidEvent("versions")
    return SessionEvent(ids[0], ids[1], ids[2], event_type, risk, pv, cv, frozenset(scope_list), started, expires)


def _iso(ms: int) -> str:
    dt = datetime.fromtimestamp(ms // 1000, tz=timezone.utc)
    s = dt.strftime("%Y-%m-%dT%H:%M:%S")
    return f"{s}.{ms % 1000:03d}Z" if ms % 1000 else f"{s}Z"


def encode(e: SessionEvent) -> str:
    """Forma canônica: a mesma que o Android produz."""
    return json.dumps({
        "protocol_version": PROTOCOL_VERSION,
        "event_id": e.event_id,
        "session_id": e.session_id,
        "device_id": e.device_id,
        "event_type": e.event_type,
        "risk_code": e.risk_code,
        "policy_version": e.policy_version,
        "catalog_version": e.catalog_version,
        "scope": sorted(e.scope),
        "started_at": _iso(e.started_at_ms),
        "expires_at": _iso(e.expires_at_ms),
        "duration_s": e.duration_ms // 1000,
    }, separators=(",", ":"))
