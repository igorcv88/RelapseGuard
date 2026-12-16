#!/usr/bin/env python3
"""Imprime os pacotes candidatos do catálogo, um por linha, para o inventário no aparelho.
Uso: python3 -I device/android/catalog-packages.py catalog/services.json > packages.txt
"""
import json
import sys

catalog = json.load(open(sys.argv[1], encoding="utf-8"))
for service in catalog["services"]:
    for package in service.get("packages", []):
        print(package["id"])
