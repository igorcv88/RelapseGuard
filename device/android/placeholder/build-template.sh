#!/usr/bin/env bash
# Regenera android/app/src/main/assets/placeholder-template.apk (sem assinatura).
# O package ID do modelo é substituído no aparelho; o versionCode máximo e a assinatura
# própria fazem o Package Manager recusar a instalação do app real enquanto o placeholder existe.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
bt="${ANDROID_HOME:?}/build-tools/36.0.0"
"$bt/aapt2" link -o "$here/../../../android/app/src/main/assets/placeholder-template.apk" \
  -I "$ANDROID_HOME/platforms/android-36/android.jar" \
  --manifest "$here/AndroidManifest.xml" --version-code 2147483647
