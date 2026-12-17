#!/bin/sh
# Monta o diretório do add-on HAOS (copiar para /addons/relapseguard_coordinator no HA).
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT=${1:-$ROOT/dist/relapseguard_coordinator}
rm -rf "$OUT"; mkdir -p "$OUT/catalog"
cp "$ROOT"/coordinator/addon/* "$OUT/"
cp -r "$ROOT/coordinator/relapseguard" "$OUT/relapseguard"
find "$OUT" -name __pycache__ -prune -exec rm -rf {} +
cp "$ROOT/catalog/services.json" "$OUT/catalog/"
echo "$OUT"
