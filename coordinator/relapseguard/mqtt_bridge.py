"""Transporte MQTT (D03) com paho-mqtt 2.x; TLS e credencial própria do coordenador no broker.
Todo o conteúdo já vem autenticado pelo envelope; o broker é só transporte."""

from __future__ import annotations

import logging
import ssl
import threading

log = logging.getLogger("relapseguard.mqtt")


class Bridge:
    def __init__(self, coord, lock: threading.Lock, cfg: dict, clock):
        import paho.mqtt.client as mqtt
        self.coord, self.lock, self.clock = coord, lock, clock
        self.c = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="relapseguard-coordinator", clean_session=False)
        self.c.username_pw_set(cfg["mqtt_user"], cfg["mqtt_password"])
        if cfg.get("mqtt_tls", True):
            ctx = ssl.create_default_context(cafile=cfg.get("mqtt_ca") or None)
            self.c.tls_set_context(ctx)
        self.c.on_connect = self._on_connect
        self.c.on_message = self._on_message
        self.c.reconnect_delay_set(1, 60)
        self.host, self.port = cfg["mqtt_host"], int(cfg.get("mqtt_port", 8883))

    def _on_connect(self, c, userdata, flags, rc, props=None):
        c.subscribe("rg/v1/+/up", qos=1)
        with self.lock:
            pubs = self.coord.broadcast_state(self.clock())
        self.publish(pubs)

    def _on_message(self, c, userdata, msg):
        with self.lock:
            pubs = self.coord.handle(msg.topic, msg.payload, self.clock())
        self.publish(pubs)

    def publish(self, pubs):
        for p in pubs:
            self.c.publish(p.topic, p.payload, qos=1, retain=p.retain)

    def start(self):
        self.c.connect_async(self.host, self.port, keepalive=60)
        self.c.loop_start()
