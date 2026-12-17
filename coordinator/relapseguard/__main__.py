"""Entrada do coordenador (add-on HAOS ou processo local).

    python -m relapseguard run --config /data/options.json
    python -m relapseguard add-device <device_id> --scope instagram,dating [--no-originate]
    python -m relapseguard custodian-invite
    python -m relapseguard status
"""

from __future__ import annotations

import argparse
import json
import logging
import os
import secrets
import threading
import time

from .registry import Registry, now_ms
from .service import Coordinator

DATA = os.environ.get("RG_DATA", "/data")


def _cfg(path: str) -> dict:
    with open(path, encoding="utf-8") as f:
        cfg = json.load(f)
    kp = os.path.join(DATA, "portal_key")
    if not cfg.get("portal_key"):
        if not os.path.exists(kp):
            with open(kp, "w") as f:
                f.write(secrets.token_urlsafe(24))
        cfg["portal_key"] = open(kp).read().strip()
    return cfg


def provision(reg: Registry, cfg: dict, share: str = "/share/relapseguard") -> None:
    """HAOS: dispositivos declarados nas opções do add-on. A chave de cada novo dispositivo e o
    convite do custodiante vão para /share/relapseguard (acessível ao administrador do HA), uma vez."""
    os.makedirs(share, mode=0o700, exist_ok=True)
    known = set(reg.devices())
    for d in cfg.get("devices", []):
        if d["id"] in known:
            continue
        key = reg.add_device(d["id"], set(d.get("scope", "instagram,dating").split(",")), d.get("originate", True))
        path = os.path.join(share, f"device-{d['id']}.txt")
        with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
            f.write(f"device_id={d['id']}\nkey_hex={key.hex()}\n# Copie para o agente e apague este arquivo.\n")
        logging.info("dispositivo provisionado: %s (chave em %s)", d["id"], path)
    for dev in cfg.get("revoked", []):
        reg.revoke(dev)
    if cfg.get("custodian_invite") and reg.custodian() is None:
        path = os.path.join(share, "custodian-invite.txt")
        if not os.path.exists(path):
            with open(os.open(path, os.O_WRONLY | os.O_CREAT, 0o600), "w") as f:
                f.write(f"{cfg['origin']}/register#t={reg.custodian_setup_token()}\n")
            logging.info("convite do custodiante em %s", path)
    with open(os.open(os.path.join(share, "custodian-portal.txt"), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
        f.write(f"{cfg['origin']}/custodian#k={cfg['portal_key']}\n")


def main(argv=None):
    ap = argparse.ArgumentParser(prog="relapseguard")
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run"); r.add_argument("--config", default=os.path.join(DATA, "options.json"))
    a = sub.add_parser("add-device"); a.add_argument("device_id"); a.add_argument("--scope", default="instagram,dating")
    a.add_argument("--no-originate", action="store_true")
    sub.add_parser("custodian-invite"); sub.add_parser("status")
    args = ap.parse_args(argv)
    reg = Registry(os.path.join(DATA, "coordinator.db"))

    if args.cmd == "add-device":
        key = reg.add_device(args.device_id, set(args.scope.split(",")), not args.no_originate)
        print(json.dumps({"device_id": args.device_id, "key_hex": key.hex(),
                          "mqtt_acl": [f"user rg-{args.device_id}", f"topic write rg/v1/{args.device_id}/up",
                                       f"topic read rg/v1/{args.device_id}/#"]}, indent=2))
        print("A chave é exibida só agora. Copie para o agente e não a guarde em outro lugar.")
        return
    if args.cmd == "custodian-invite":
        print("Envie à pessoa de confiança: <origem>/register#t=" + reg.custodian_setup_token())
        return
    if args.cmd == "status":
        print(Coordinator(reg).status(now_ms()))
        return

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    cfg = _cfg(args.config)
    provision(reg, cfg)
    lock = threading.Lock()
    adapter = None
    if cfg.get("adguard_url"):
        from . import adguard
        with open(os.environ.get("RG_CATALOG", "catalog/services.json"), encoding="utf-8") as f:
            catalog = json.load(f)
        adapter = adguard.AdGuardAdapter(
            adguard.AdGuardClient(cfg["adguard_url"], cfg.get("adguard_user", ""), cfg.get("adguard_password", "")),
            catalog, [c for c in cfg.get("adguard_clients", []) if c])
        if not adapter.clients:
            logging.warning("AdGuard configurado sem adguard_clients: nenhuma regra será aplicada")
        adapter.submit(reg.active(now_ms()))     # reconcilia o bloco na partida (inclusive removendo sobras)
        adapter.start()
    coord = Coordinator(reg, on_change=adapter.submit if adapter else None)
    coord.adapters = {"adguard": adapter.stats} if adapter else {}
    from .mqtt_bridge import Bridge
    bridge = Bridge(coord, lock, cfg, now_ms)
    from . import portal
    portal.serve(coord, bridge.publish, lock, cfg, port=int(cfg.get("portal_port", 8099)))
    bridge.start()
    logging.info("coordenador ativo; %d dispositivos", len(reg.devices()))
    while True:
        time.sleep(30)
        with lock:
            pubs = coord.tick(now_ms())
        bridge.publish(pubs)


if __name__ == "__main__":
    main()
