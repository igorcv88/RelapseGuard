"""Coordenador independente de transporte: recebe mensagens de ``rg/v1/<device>/up`` e devolve o
que publicar. Tópicos (ACL por dispositivo no broker, além do MAC por mensagem):

- ``rg/v1/<device_id>/up``       agente -> coordenador: ``event`` ou ``ack``
- ``rg/v1/<device_id>/state``    coordenador -> agente, retido: sessões ativas (união)
- ``rg/v1/<device_id>/receipt``  coordenador -> agente: resultado de cada evento (remove do outbox)
- ``rg/v1/<device_id>/recovery`` coordenador -> agente: asserção do custodiante (verificada no agente)
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass

from . import envelope
from .registry import Registry

UP = re.compile(r"rg/v1/([A-Za-z0-9-]{8,64})/up")


@dataclass(frozen=True)
class Publish:
    topic: str
    payload: str
    retain: bool = False


class Coordinator:
    def __init__(self, registry: Registry, on_change=None):
        self.reg = registry
        self.on_change = on_change or (lambda active: None)   # adaptadores (DNS/LAN, HA)
        self.rejections: dict[str, int] = {}
        self.adapters: dict[str, dict] = {}

    def _reject(self, reason: str) -> list[Publish]:
        self.rejections[reason] = self.rejections.get(reason, 0) + 1
        return []

    def broadcast_state(self, now: int) -> list[Publish]:
        out = []
        for d in self.reg.devices():
            raw, _ = self.reg.state_message(d, now)
            out.append(Publish(f"rg/v1/{d}/state", raw, retain=True))
        self.on_change(self.reg.active(now))
        return out

    def handle(self, topic: str, payload: bytes | str, now: int) -> list[Publish]:
        m = UP.fullmatch(topic)
        if not m:
            return self._reject("topic")
        try:
            claimed, _ = envelope.parse(payload)
        except envelope.InvalidEnvelope as x:
            return self._reject(x.reason)
        if claimed.device_id != m.group(1):   # antes de consumir o seq
            return self._reject("topic mismatch")
        e, why = self.reg.open_envelope(payload, now)
        if e is None:
            return self._reject(why)
        if e.kind == "event":
            out = self.reg.accept_event(e, now)
            pubs = [Publish(f"rg/v1/{e.device_id}/receipt", self.reg.receipt(e.device_id, out, now))]
            if out.changed:
                pubs += self.broadcast_state(now)
            return pubs
        if e.kind == "ack":
            self.reg.accept_ack(e)
            return []
        if e.kind == "recovery_request":
            self.reg.add_recovery_request(e, now)
            return []
        return self._reject("kind")

    def grant(self, request_id: str, grant: dict, now: int) -> list[Publish]:
        """Asserção do custodiante vinda do portal; o aparelho verifica (o coordenador não decide)."""
        r = self.reg.store_grant(request_id, grant, now)
        return [Publish(f"rg/v1/{r[0]}/recovery", r[1])] if r else []

    def tick(self, now: int) -> list[Publish]:
        """Periódico (ex.: 30 s): expira sessões e republica estado quando mudou."""
        if self.reg.expire(now):
            return self.broadcast_state(now)
        return []

    def status(self, now: int) -> str:
        return json.dumps({"active": self.reg.active(now), "devices": self.reg.health(now),
                           "rejections": self.rejections,
                           "adapters": self.adapters}, sort_keys=True)
