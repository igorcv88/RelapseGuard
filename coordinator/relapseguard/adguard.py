"""D06: adaptador AdGuard Home (cobertura de LAN).

Mantém um bloco gerenciado nas regras personalizadas do AdGuard Home, entre
``! relapseguard:begin`` e ``! relapseguard:end``, e não toca em nenhuma outra regra.

- Só domínios do catálogo com evidência ``official`` (``candidate`` só com opção explícita).
- Regras seletivas: ``||dominio^$client=...`` apenas para os clientes listados (IP, CIDR ou nome de
  cliente persistente do AdGuard). Sem clientes configurados, o adaptador não aplica nada: bloquear a
  rede inteira afetaria outras pessoas da casa.
- Bloco vazio quando não há sessão (o bloco inteiro é removido).
- Reconcilia periodicamente: se o bloco for apagado ou editado à mão durante uma sessão, é reaplicado
  e o evento é contado como ``tamper`` (o RelapseGuard não impede a administração do AdGuard; registra).
- Sem interceptação TLS e sem bloqueio por IP.

Limitação documentada: se o coordenador parar durante uma sessão, o bloco permanece até ele voltar
e reconciliar (falha fechada, limitada ao escopo e aos clientes configurados).

API usada (AdGuard Home, OpenAPI ``/control``): ``GET /control/filtering/status`` (campo
``user_rules``) e ``POST /control/filtering/set_rules`` (``{"rules": [...]}``), autenticação Basic.
"""

from __future__ import annotations

import base64
import json
import logging
import re
import threading
import urllib.request

BEGIN = "! relapseguard:begin"
END = "! relapseguard:end"
_HOST = re.compile(r"^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
_CLIENT = re.compile(r"^[A-Za-z0-9._:/-]{1,64}$")

log = logging.getLogger("relapseguard.adguard")


def domains_for(catalog: dict, scopes: set[str], include_candidates: bool = False) -> list[str]:
    ok = {"official", "observed"} | ({"candidate"} if include_candidates else set())
    out = set()
    for s in catalog.get("services", []):
        if s.get("category") not in scopes and s.get("id") not in scopes:
            continue
        for d in s.get("domains", []):
            h = d.get("host", "").lower()
            if d.get("evidence") in ok and _HOST.match(h):
                out.add(h)
    return sorted(out)


def build_block(active: list[dict], catalog: dict, clients: list[str], include_candidates: bool = False) -> list[str]:
    """Linhas do bloco gerenciado. Vazio se não houver sessão ou clientes."""
    clients = [c for c in clients if _CLIENT.match(c)]
    scopes = {s for a in active for s in a.get("scope", [])}
    hosts = domains_for(catalog, scopes, include_candidates)
    if not hosts or not clients:
        return []
    until = max(a["expires_at"] for a in active)
    mod = "$client=" + "|".join(f"'{c}'" for c in clients)
    return [BEGIN, f"! ativo até {until}; gerado automaticamente, não editar"] + [f"||{h}^{mod}" for h in hosts] + [END]


def merge(rules: list[str], block: list[str]) -> list[str]:
    """Substitui o bloco gerenciado (ou o remove) preservando todas as outras regras e sua ordem."""
    out, inside = [], False
    for r in rules:
        if r.strip() == BEGIN:
            inside = True
            continue
        if inside:
            if r.strip() == END:
                inside = False
            continue
        out.append(r)
    return out + block


def current_block(rules: list[str]) -> list[str]:
    try:
        i = [r.strip() for r in rules].index(BEGIN)
        j = [r.strip() for r in rules].index(END, i)
        return rules[i:j + 1]
    except ValueError:
        return []


class AdGuardClient:
    def __init__(self, url: str, user: str, password: str, timeout: float = 10):
        self.url = url.rstrip("/")
        self.auth = "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()
        self.timeout = timeout

    def _req(self, method: str, path: str, body: dict | None = None):
        data = json.dumps(body).encode() if body is not None else None
        r = urllib.request.Request(self.url + path, data=data, method=method,
                                   headers={"Authorization": self.auth, "Content-Type": "application/json"})
        with urllib.request.urlopen(r, timeout=self.timeout) as resp:  # noqa: S310 (URL da configuração)
            raw = resp.read()
        return json.loads(raw) if raw.strip() else None

    def rules(self) -> list[str]:
        return list(self._req("GET", "/control/filtering/status").get("user_rules") or [])

    def set_rules(self, rules: list[str]) -> None:
        self._req("POST", "/control/filtering/set_rules", {"rules": rules})


class AdGuardAdapter:
    """Aplica o estado em uma thread própria (E/S de rede fora do lock do coordenador)."""

    def __init__(self, client: AdGuardClient, catalog: dict, clients: list[str],
                 include_candidates: bool = False, recheck_s: float = 300, retry_s: float = 60):
        self.client, self.catalog, self.clients = client, catalog, clients
        self.include_candidates = include_candidates
        self.recheck_s, self.retry_s = recheck_s, retry_s
        self._active: list[dict] = []
        self._last: list[str] | None = None   # último bloco que este processo viu/escreveu
        self._wake = threading.Event()
        self._stop = False
        self.stats = {"applied": 0, "errors": 0, "tamper": 0, "last_error": "", "rules": 0,
                      "clients": len(clients)}

    def submit(self, active: list[dict]) -> None:
        self._active = list(active)
        self._wake.set()

    def apply_once(self) -> bool:
        """Retorna True se o AdGuard está coerente com o estado (aplicando se preciso)."""
        want = build_block(self._active, self.catalog, self.clients, self.include_candidates)
        try:
            rules = self.client.rules()
            have = current_block(rules)
            if have == want:
                self._last = want
                return True
            if self._last is not None and have != self._last:
                self.stats["tamper"] += 1     # bloco editado ou apagado fora do RelapseGuard
            self.client.set_rules(merge(rules, want))
            self._last = want
            self.stats["applied"] += 1
            self.stats["rules"] = max(0, len(want) - 3)
            return True
        except Exception as x:   # rede, auth, JSON
            self.stats["errors"] += 1
            self.stats["last_error"] = type(x).__name__
            log.warning("AdGuard: falha ao aplicar (%s)", type(x).__name__)
            return False

    def run(self) -> None:
        while not self._stop:
            ok = self.apply_once()
            self._wake.wait(self.recheck_s if ok else self.retry_s)
            self._wake.clear()

    def start(self) -> None:
        threading.Thread(target=self.run, name="adguard", daemon=True).start()

    def stop(self) -> None:
        self._stop = True
        self._wake.set()
