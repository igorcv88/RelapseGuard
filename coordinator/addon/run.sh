#!/bin/sh
set -e
cd /app
export RG_DATA=/data RG_CATALOG=/app/catalog/services.json
exec python3 -m relapseguard run --config /data/options.json
