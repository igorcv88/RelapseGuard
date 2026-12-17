"""Portal da pessoa de confiança (A07). Biblioteca padrão; servido atrás do proxy HTTPS existente.

- ``/register#t=<token>``  registro único da passkey (token de uso único entregue fora de banda)
- ``/custodian#k=<chave>`` pedidos de recuperação pendentes; autorizar = asserção WebAuthn
O portal não mostra dados pessoais nem dá acesso administrativo: só ação pedida, dispositivo e prazo.
A decisão final é do aparelho, que verifica a asserção contra a chave fixada.
"""

from __future__ import annotations

import hmac
import json
import pathlib
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from .recovery import b64u, unb64u
from .registry import now_ms

WEB = pathlib.Path(__file__).with_name("web")
HEADERS = {
    "Content-Security-Policy": "default-src 'self'; script-src 'self'; style-src 'self'; frame-ancestors 'none'; base-uri 'none'",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
    "Cache-Control": "no-store",
}
STATIC = {"/register": ("register.html", "text/html"), "/custodian": ("custodian.html", "text/html"),
          "/portal.js": ("portal.js", "text/javascript"), "/portal.css": ("portal.css", "text/css")}


def make_handler(coord, publish, lock: threading.Lock, cfg: dict):
    class H(BaseHTTPRequestHandler):
        server_version = "rg"

        def log_message(self, *a):  # sem logs de acesso (privacidade)
            pass

        def _send(self, code: int, body: bytes, ctype: str = "application/json"):
            self.send_response(code)
            self.send_header("Content-Type", ctype + "; charset=utf-8")
            for k, v in HEADERS.items():
                self.send_header(k, v)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _json(self, code: int, obj):
            self._send(code, json.dumps(obj).encode())

        def _authorized(self) -> bool:
            return hmac.compare_digest(self.headers.get("X-Portal-Key", ""), cfg["portal_key"])

        def _body(self):
            n = int(self.headers.get("Content-Length", "0"))
            if n <= 0 or n > 16384:
                return None
            try:
                return json.loads(self.rfile.read(n))
            except ValueError:
                return None

        def do_GET(self):
            path = self.path.split("?")[0]
            if path in STATIC:
                f, t = STATIC[path]
                return self._send(200, (WEB / f).read_bytes(), t)
            if path == "/api/config":
                return self._json(200, {"rp_id": cfg["rp_id"]})
            if path == "/api/pending":
                if not self._authorized():
                    return self._json(403, {"error": "forbidden"})
                with lock:
                    cust = coord.reg.custodian()
                    pend = coord.reg.pending_recovery(now_ms())
                return self._json(200, {"custodian_registered": cust is not None,
                                        "credential_id": cust and cust["credential_id"],
                                        "requests": pend,
                                        "challenges": {r["request_id"]: b64u(_challenge(r)) for r in pend}})
            return self._json(404, {"error": "not found"})

        def do_POST(self):
            path = self.path.split("?")[0]
            b = self._body()
            if not isinstance(b, dict):
                return self._json(400, {"error": "body"})
            if path == "/api/register":
                try:
                    cid, spki, tok = b["credential_id"], b["public_key_spki"], b["token"]
                    unb64u(cid), unb64u(spki)
                except (KeyError, ValueError, TypeError):
                    return self._json(400, {"error": "fields"})
                with lock:
                    if not coord.reg.consume_setup_token(tok):
                        return self._json(403, {"error": "token"})
                    coord.reg.set_custodian({"credential_id": cid, "public_key_spki": spki,
                                             "rp_id": cfg["rp_id"], "origin": cfg["origin"]})
                    pubs = coord.broadcast_state(now_ms())
                publish(pubs)
                return self._json(200, {"ok": True})
            if path == "/api/grant":
                if not self._authorized():
                    return self._json(403, {"error": "forbidden"})
                with lock:
                    pubs = coord.grant(str(b.get("request_id", "")), b, now_ms())
                publish(pubs)
                return self._json(200 if pubs else 404, {"relayed": bool(pubs)})
            return self._json(404, {"error": "not found"})

    return H


def _challenge(body: dict) -> bytes:
    from .recovery import Request
    return Request(body["request_id"], body["device_id"], body["action"], body["created_at"], body["expires_at"]).challenge()


def serve(coord, publish, lock, cfg: dict, host: str = "0.0.0.0", port: int = 8099) -> ThreadingHTTPServer:
    srv = ThreadingHTTPServer((host, port), make_handler(coord, publish, lock, cfg))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv
