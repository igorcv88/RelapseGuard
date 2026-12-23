"""D04 — registro persistente do coordenador (SQLite, biblioteca padrão).

Regras, espelhando ``SessionEngine.acceptRemote`` do Android:
- evento duplicado (event_id ou session_id já vistos) é idempotente: confirma, não altera prazo;
- evento expirado não ressuscita; evento que começa no futuro (além da tolerância) é recusado;
- a mesma origem não encadeia sessões: com sessão ativa dela, um novo evento é confirmado e ignorado;
- sessões de origens distintas coexistem; nenhuma é encurtada; o estado é a união;
- teste sintético nunca se propaga;
- dispositivo sem permissão de origem não cria sessão; o escopo é limitado ao autorizado.
O enforcement em cada agente continua local e independente do coordenador.
"""

from __future__ import annotations

import json
import secrets
import sqlite3
import time
from dataclasses import dataclass

from . import envelope, protocol

SKEW_MS = 5 * 60_000
SENT_AT_WINDOW_MS = 10 * 60_000
SCHEMA = """
CREATE TABLE IF NOT EXISTS devices(
  device_id TEXT PRIMARY KEY, key_hex TEXT NOT NULL, scope TEXT NOT NULL, can_originate INTEGER NOT NULL,
  created_ms INTEGER NOT NULL, revoked INTEGER NOT NULL DEFAULT 0,
  last_seen_ms INTEGER, last_ack_state_seq INTEGER, coverage TEXT);
CREATE TABLE IF NOT EXISTS seqs(device_id TEXT NOT NULL, direction TEXT NOT NULL, last_seq INTEGER NOT NULL,
  PRIMARY KEY(device_id, direction));
CREATE TABLE IF NOT EXISTS seen(event_id TEXT PRIMARY KEY, keep_until_ms INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS sessions(session_id TEXT PRIMARY KEY, event_id TEXT NOT NULL, origin TEXT NOT NULL,
  risk_code TEXT NOT NULL, scope TEXT NOT NULL, started_ms INTEGER NOT NULL, expires_ms INTEGER NOT NULL,
  received_ms INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS recovery(request_id TEXT PRIMARY KEY, device_id TEXT NOT NULL, body TEXT NOT NULL,
  action TEXT NOT NULL, expires_ms INTEGER NOT NULL, grant_json TEXT, created_ms INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS custodian(id INTEGER PRIMARY KEY CHECK(id=1), record TEXT NOT NULL, setup_token_hash TEXT);
CREATE TABLE IF NOT EXISTS outbox(device_id TEXT NOT NULL, kind TEXT NOT NULL, seq INTEGER NOT NULL,
  payload TEXT NOT NULL, created_ms INTEGER NOT NULL, valid_until_ms INTEGER NOT NULL, delivered INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY(device_id, kind));
"""


def now_ms() -> int:
    return int(time.time() * 1000)


def iso(ms: int) -> str:
    return protocol._iso(ms)


@dataclass(frozen=True)
class Outcome:
    result: str                       # accepted | duplicate | expired | same_origin_active | ignored_test | rejected
    reason: str = ""
    event_id: str | None = None
    changed: bool = False             # o conjunto de sessões ativas mudou


class Registry:
    def __init__(self, path: str = ":memory:"):
        self.db = sqlite3.connect(path, isolation_level=None, check_same_thread=False)  # acesso serializado pelo chamador (lock)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.executescript(SCHEMA)

    # ---------- dispositivos ----------
    def add_device(self, device_id: str, scope: set[str], can_originate: bool, now: int | None = None) -> bytes:
        """Provisiona e devolve a chave (exibida uma única vez ao administrador)."""
        if not protocol._ID.fullmatch(device_id):
            raise ValueError("device_id")
        if not scope or not scope <= protocol.CATEGORIES:
            raise ValueError("scope")
        key = secrets.token_bytes(32)
        self.db.execute("INSERT INTO devices(device_id,key_hex,scope,can_originate,created_ms) VALUES(?,?,?,?,?)",
                        (device_id, key.hex(), ",".join(sorted(scope)), int(can_originate), now or now_ms()))
        return key

    def revoke(self, device_id: str) -> None:
        self.db.execute("UPDATE devices SET revoked=1 WHERE device_id=?", (device_id,))

    def _device(self, device_id: str):
        return self.db.execute(
            "SELECT key_hex, scope, can_originate FROM devices WHERE device_id=? AND revoked=0", (device_id,)).fetchone()

    def devices(self) -> list[str]:
        return [r[0] for r in self.db.execute("SELECT device_id FROM devices WHERE revoked=0 ORDER BY device_id")]

    def key(self, device_id: str) -> bytes | None:
        d = self._device(device_id)
        return bytes.fromhex(d[0]) if d else None

    # ---------- entrada ----------
    def _check_seq(self, device_id: str, direction: str, seq: int) -> bool:
        r = self.db.execute("SELECT last_seq FROM seqs WHERE device_id=? AND direction=?", (device_id, direction)).fetchone()
        if r and seq <= r[0]:
            return False
        self.db.execute("INSERT INTO seqs VALUES(?,?,?) ON CONFLICT(device_id,direction) DO UPDATE SET last_seq=excluded.last_seq",
                        (device_id, direction, seq))
        return True

    def open_envelope(self, raw: bytes | str, now: int) -> tuple[envelope.Envelope | None, str]:
        """Autentica um envelope recebido de um agente. Devolve (envelope, '') ou (None, motivo)."""
        try:
            e, _ = envelope.parse(raw)
        except envelope.InvalidEnvelope as x:
            return None, x.reason
        key = self.key(e.device_id)
        if key is None:
            return None, "unknown device"
        try:
            e = envelope.open_(key, raw)
        except envelope.InvalidEnvelope as x:
            return None, x.reason
        sent = protocol._instant_ms(e.sent_at)
        if sent is None or abs(sent - now) > SENT_AT_WINDOW_MS:
            return None, "sent_at window"
        if not self._check_seq(e.device_id, "up", e.seq):
            return None, "replay"
        self.db.execute("UPDATE devices SET last_seen_ms=? WHERE device_id=?", (now, e.device_id))
        return e, ""

    def accept_event(self, e: envelope.Envelope, now: int) -> Outcome:
        try:
            ev = protocol.decode(e.body)
        except protocol.InvalidEvent as x:
            return Outcome("rejected", x.reason)
        if ev.device_id != e.device_id:
            return Outcome("rejected", "origin mismatch", ev.event_id)
        _, scope_csv, can_originate = self._device(e.device_id)
        if ev.risk_code == "synthetic_test":
            return Outcome("ignored_test", "", ev.event_id)
        if not can_originate:
            return Outcome("rejected", "device cannot originate", ev.event_id)
        if self.db.execute("SELECT 1 FROM seen WHERE event_id=?", (ev.event_id,)).fetchone() or \
                self.db.execute("SELECT 1 FROM sessions WHERE session_id=?", (ev.session_id,)).fetchone():
            return Outcome("duplicate", "", ev.event_id)
        self.db.execute("INSERT INTO seen VALUES(?,?)", (ev.event_id, ev.expires_at_ms + SKEW_MS))
        if ev.started_at_ms > now + SKEW_MS:
            return Outcome("rejected", "starts in the future", ev.event_id)
        if ev.expires_at_ms <= now:
            return Outcome("expired", "", ev.event_id)
        if self.db.execute("SELECT 1 FROM sessions WHERE origin=? AND expires_ms>?", (ev.device_id, now)).fetchone():
            return Outcome("same_origin_active", "", ev.event_id)
        allowed = set(scope_csv.split(","))
        scope = set(ev.scope) & allowed
        if "instagram" not in scope:
            return Outcome("rejected", "scope not authorized", ev.event_id)
        self.db.execute("INSERT INTO sessions VALUES(?,?,?,?,?,?,?,?)",
                        (ev.session_id, ev.event_id, ev.device_id, ev.risk_code, ",".join(sorted(scope)),
                         ev.started_at_ms, ev.expires_at_ms, now))
        return Outcome("accepted", "", ev.event_id, changed=True)

    _HEALTH_KEYS = frozenset({
        "agent_mode", "root", "admin", "a11y", "storage",
        "install_epoch", "boot_seq", "uninstall_stage", "lifecycle", "pm_block",
    })

    def accept_ack(self, e: envelope.Envelope) -> str:
        """Confirmação de estado com cobertura por capacidade e telemetria sanitizada opcional (D08/B14/A10)."""
        try:
            b = json.loads(e.body)
            seq = b["state_seq"]
            cov = b.get("coverage", {})
            if not isinstance(seq, int) or isinstance(seq, bool) or not isinstance(cov, dict):
                raise ValueError
            cov = {str(k)[:16]: str(v)[:16] for k, v in list(cov.items())[:8]}
            raw_health = b.get("health")
            if raw_health is not None:
                if not isinstance(raw_health, dict):
                    raise ValueError
                cov["_health"] = {
                    k: (v if isinstance(v, int) and not isinstance(v, bool) else str(v)[:32])
                    for k, v in raw_health.items()
                    if k in self._HEALTH_KEYS
                }
        except (ValueError, KeyError, TypeError):
            return "rejected"
        self.db.execute("UPDATE devices SET last_ack_state_seq=?, coverage=? WHERE device_id=?",
                        (seq, json.dumps(cov, sort_keys=True), e.device_id))
        self.db.execute("UPDATE outbox SET delivered=1 WHERE device_id=? AND kind='state' AND seq<=?", (e.device_id, seq))
        return "ok"

    # ---------- recuperação (A07): o coordenador só guarda e transporta ----------
    def add_recovery_request(self, e: envelope.Envelope, now: int) -> str:
        from . import recovery
        try:
            b = json.loads(e.body)
            r = recovery.Request(b["request_id"], b["device_id"], b["action"], b["created_at"], b["expires_at"])
        except (ValueError, KeyError, TypeError):
            return "rejected"
        if r.device_id != e.device_id or recovery.check_request(r):
            return "rejected"
        exp = protocol._instant_ms(r.expires_at)
        if exp <= now:
            return "expired"
        self.db.execute("INSERT OR IGNORE INTO recovery(request_id,device_id,body,action,expires_ms,created_ms) VALUES(?,?,?,?,?,?)",
                        (r.request_id, r.device_id, e.body, r.action, exp, now))
        return "ok"

    def pending_recovery(self, now: int) -> list[dict]:
        rows = self.db.execute("SELECT body FROM recovery WHERE grant_json IS NULL AND expires_ms>? ORDER BY created_ms", (now,))
        return [json.loads(r[0]) for r in rows]

    def store_grant(self, request_id: str, grant: dict, now: int) -> tuple[str, str] | None:
        """Guarda a asserção e devolve (device_id, mensagem assinada) para entrega. A validade é decidida no aparelho."""
        r = self.db.execute("SELECT device_id FROM recovery WHERE request_id=? AND expires_ms>?", (request_id, now)).fetchone()
        if not r:
            return None
        keys = {"request_id", "credential_id", "authenticator_data", "client_data_json", "signature"}
        if set(grant) != keys or not all(isinstance(v, str) and len(v) < 4096 for v in grant.values()) or grant["request_id"] != request_id:
            return None
        body = json.dumps(grant, separators=(",", ":"), sort_keys=True)
        self.db.execute("UPDATE recovery SET grant_json=? WHERE request_id=?", (body, request_id))
        raw = envelope.seal(self.key(r[0]), envelope.Envelope("recovery_grant", r[0], self.next_seq(r[0], "recovery"), iso(now), body))
        return r[0], raw

    def custodian(self) -> dict | None:
        r = self.db.execute("SELECT record FROM custodian WHERE id=1").fetchone()
        return json.loads(r[0]) if r and r[0] != "{}" else None

    def set_custodian(self, record: dict) -> None:
        self.db.execute("INSERT INTO custodian(id,record) VALUES(1,?) ON CONFLICT(id) DO UPDATE SET record=excluded.record",
                        (json.dumps(record, sort_keys=True),))

    def custodian_setup_token(self) -> str:
        """Token de uso único para a pessoa de confiança registrar a passkey (entregue fora de banda)."""
        import hashlib
        tok = secrets.token_urlsafe(24)
        self.db.execute("INSERT INTO custodian(id,record,setup_token_hash) VALUES(1,'{}',?) ON CONFLICT(id) DO UPDATE SET setup_token_hash=excluded.setup_token_hash",
                        (hashlib.sha256(tok.encode()).hexdigest(),))
        return tok

    def consume_setup_token(self, tok: str) -> bool:
        import hashlib
        import hmac as _h
        r = self.db.execute("SELECT setup_token_hash FROM custodian WHERE id=1").fetchone()
        if not r or not r[0] or not _h.compare_digest(r[0], hashlib.sha256(tok.encode()).hexdigest()):
            return False
        self.db.execute("UPDATE custodian SET setup_token_hash=NULL WHERE id=1")
        return True

    # ---------- estado ----------
    def active(self, now: int) -> list[dict]:
        rows = self.db.execute(
            "SELECT session_id, origin, risk_code, scope, started_ms, expires_ms, event_id FROM sessions WHERE expires_ms>? ORDER BY session_id",
            (now,)).fetchall()
        return [{"session_id": r[0], "event_id": r[6], "origin": r[1], "risk_code": r[2], "scope": r[3].split(","),
                 "started_at": iso(r[4]), "expires_at": iso(r[5])} for r in rows]

    def expire(self, now: int) -> bool:
        """Remove sessões vencidas e registros de deduplicação antigos. True se o estado mudou."""
        n = self.db.execute("DELETE FROM sessions WHERE expires_ms<=?", (now,)).rowcount
        self.db.execute("DELETE FROM seen WHERE keep_until_ms<=?", (now,))
        return n > 0

    def next_seq(self, device_id: str, direction: str) -> int:
        r = self.db.execute("SELECT last_seq FROM seqs WHERE device_id=? AND direction=?", (device_id, direction)).fetchone()
        seq = max((r[0] if r else 0) + 1, now_ms())  # crescente mesmo após restauração de backup antigo
        self.db.execute("INSERT INTO seqs VALUES(?,?,?) ON CONFLICT(device_id,direction) DO UPDATE SET last_seq=excluded.last_seq",
                        (device_id, direction, seq))
        return seq

    def state_message(self, device_id: str, now: int) -> tuple[str, int]:
        """Estado assinado para um dispositivo; substitui o anterior no outbox (só o último importa)."""
        sessions = self.active(now)
        valid_until = max([protocol._instant_ms(s["expires_at"]) for s in sessions] + [now + 3_600_000])
        # O registro do custodiante segue no estado; o aparelho só o fixa se ainda não tiver um
        # (troca exige asserção do custodiante atual ou a carência de 48 h, decidido no aparelho).
        body = json.dumps({"v": 1, "generated_at": iso(now), "sessions": sessions, "custodian": self.custodian()},
                          separators=(",", ":"))
        seq = self.next_seq(device_id, "state")
        raw = envelope.seal(self.key(device_id), envelope.Envelope("state", device_id, seq, iso(now), body))
        self.db.execute("INSERT INTO outbox VALUES(?,?,?,?,?,?,0) ON CONFLICT(device_id,kind) DO UPDATE SET "
                        "seq=excluded.seq, payload=excluded.payload, created_ms=excluded.created_ms, "
                        "valid_until_ms=excluded.valid_until_ms, delivered=0",
                        (device_id, "state", seq, raw, now, valid_until))
        return raw, seq

    def receipt(self, device_id: str, outcome: Outcome, now: int) -> str:
        body = json.dumps({"event_id": outcome.event_id, "result": outcome.result, "reason": outcome.reason},
                          separators=(",", ":"))
        return envelope.seal(self.key(device_id),
                             envelope.Envelope("receipt", device_id, self.next_seq(device_id, "receipt"), iso(now), body))

    def health(self, now: int) -> dict:
        out = {}
        for r in self.db.execute("SELECT device_id, last_seen_ms, last_ack_state_seq, coverage FROM devices WHERE revoked=0"):
            pending = self.db.execute("SELECT seq FROM outbox WHERE device_id=? AND kind='state' AND delivered=0", (r[0],)).fetchone()
            out[r[0]] = {"last_seen_s_ago": None if r[1] is None else (now - r[1]) // 1000,
                         "state_pending": bool(pending), "coverage": json.loads(r[3]) if r[3] else {}}
        return out
