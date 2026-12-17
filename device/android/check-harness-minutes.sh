#!/bin/sh
# CI: as durações usadas pelo harness precisam ser aceitas pelo HarnessReceiver (ALLOWED_MINUTES).
set -eu
H=device/android/rg-harness.sh
K=android/app/src/main/kotlin/io/github/igorcv88/relapseguard/HarnessReceiver.kt
k=$(sed -n 's/.*ALLOWED_MINUTES = setOf(\([0-9, ]*\)).*/\1/p' "$K" | tr -d ' ' | tr ',' '\n' | sort -n | tr '\n' ' ')
h=$(sed -n 's/^TEST_MINUTES="\([0-9 ]*\)"$/\1/p' "$H" | tr ' ' '\n' | sort -n | tr '\n' ' ')
if [ -z "$k" ] || [ "$k" != "$h" ]; then echo "TEST_MINUTES ($h) != ALLOWED_MINUTES ($k)"; exit 1; fi
used=$( { grep -o 'start_test [0-9][0-9]*' "$H" | cut -d' ' -f2; grep -o 'ph_latency [a-z]* [0-9][0-9]*' "$H" | cut -d' ' -f3; } | sort -u)
for m in $used; do
  case " $k" in *" $m "*) ;; *) echo "duração $m min usada no harness não é aceita pelo receptor ($k)"; exit 1 ;; esac
done
echo "durações ok: usadas $(echo "$used" | tr '\n' ' ')/ aceitas $k"
