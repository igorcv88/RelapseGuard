#!/system/bin/sh
# RelapseGuard — inventário físico mínimo, somente leitura e sanitizado.
# Uso (no aparelho, via adb):
#   adb push rg-inventory.sh packages.txt /data/local/tmp/
#   adb shell su -c 'sh /data/local/tmp/rg-inventory.sh /data/local/tmp/packages.txt' > device.inventory.txt
# Sem su também funciona, com menos campos. Não altera nenhum estado do aparelho.
# Não coleta serial, IMEI, contas, nomes de usuário, handles, mensagens ou lista geral de apps.

PKGS_FILE="${1:-}"

section() { printf '\n## %s\n' "$1"; }
prop() { printf '%s=%s\n' "$1" "$(getprop "$1")"; }

section "identity"
printf 'uid=%s\n' "$(id -u)"
for p in ro.product.model ro.product.device ro.build.version.release ro.build.version.sdk \
         ro.build.version.security_patch ro.build.display.id ro.build.version.oneui \
         ro.build.fingerprint; do prop "$p"; done
printf 'kernel=%s\n' "$(uname -r)"

section "integrity"
for p in ro.boot.verifiedbootstate ro.boot.flash.locked ro.boot.vbmeta.device_state \
         ro.boot.warranty_bit ro.warranty_bit ro.boot.veritymode; do prop "$p"; done
printf 'selinux=%s\n' "$(getenforce 2>/dev/null)"

section "root"
for b in /data/adb/ksud /data/adb/ksu/bin/ksud; do
  [ -x "$b" ] && printf 'ksud=%s version=%s\n' "$b" "$("$b" -V 2>/dev/null || "$b" --version 2>/dev/null)"
done
[ -d /data/adb/ksu ] && echo "ksu_dir=present"
if [ -d /data/adb/modules ]; then
  for m in /data/adb/modules/*/module.prop; do
    [ -f "$m" ] || continue
    id=$(sed -n 's/^id=//p' "$m"); ver=$(sed -n 's/^version=//p' "$m")
    dis=""; [ -f "$(dirname "$m")/disable" ] && dis=" disabled"
    printf 'module=%s version=%s%s\n' "$id" "$ver" "$dis"
  done
fi

section "users"
# Somente id e flags; o nome do usuário é descartado.
USERS=$(pm list users 2>/dev/null | sed -n 's/.*UserInfo{\([0-9]*\):.*/\1/p')
pm list users 2>/dev/null | sed -n 's/.*UserInfo{\([0-9]*\):[^:]*:\([0-9a-fA-F]*\)}\(.*\)/user=\1 flags=\2\3/p'

section "pm_capabilities"
pm help 2>&1 | grep -E '^[[:space:]]*(suspend|unsuspend|install-create|install-commit|set-installer)' | sed 's/^[[:space:]]*/cmd: /'

# Presença por usuário vem de consulta direta ao Package Manager, com ID exato.
# O dumpsys só complementa versão e estado; ausência de texto nele não prova ausência do app.
INSTALLED_DIR=$(mktemp -d 2>/dev/null || echo /data/local/tmp/rg-inv.$$)
mkdir -p "$INSTALLED_DIR"
for u in $USERS; do
  cmd package list packages --user "$u" </dev/null 2>/dev/null | sed -n 's/^package://p' > "$INSTALLED_DIR/$u"
done

describe_pkg() {
  pkg="$1"
  where=""
  for u in $USERS; do grep -qxF "$pkg" "$INSTALLED_DIR/$u" && where="$where $u"; done
  if [ -z "$where" ]; then printf 'pkg=%s present=false\n' "$pkg"; return; fi
  out=$(dumpsys package "$pkg" </dev/null 2>/dev/null)
  vc=$(printf '%s\n' "$out" | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -1)
  vn=$(printf '%s\n' "$out" | sed -n 's/^ *versionName=//p' | head -1)
  inst=$(printf '%s\n' "$out" | sed -n 's/^ *installerPackageName=//p' | head -1)
  printf 'pkg=%s present=true users=%s versionCode=%s versionName=%s installer=%s\n' "$pkg" "$(printf '%s' "${where# }" | tr ' ' ',')" "$vc" "$vn" "$inst"
  for u in $where; do
    # Primeira ocorrência do bloco do usuário (o dumpsys pode repeti-lo).
    line=$(printf '%s\n' "$out" | grep -m1 -E "^ +User $u:.*installed=")
    flags=$(printf '%s' "$line" | grep -oE '(installed|hidden|suspended|stopped|enabled)=[^ ]*' | tr '\n' ' ')
    printf '  user=%s %s\n' "$u" "$flags"
  done
}

section "stores_installers"
for p in com.android.vending com.sec.android.app.samsungapps com.google.android.packageinstaller \
         com.android.packageinstaller com.samsung.android.packageinstaller; do describe_pkg "$p"; done

section "browsers"
for p in com.android.chrome com.sec.android.app.sbrowser org.mozilla.firefox com.brave.browser \
         com.microsoft.emmx com.opera.browser com.duckduckgo.mobile.android com.kiwibrowser.browser; do
  describe_pkg "$p"
done

section "ai"
for p in com.google.android.aicore com.google.android.as; do describe_pkg "$p"; done

section "catalog_targets"
if [ -n "$PKGS_FILE" ] && [ -f "$PKGS_FILE" ]; then
  while read -r p; do
    case "$p" in ''|\#*) continue ;; esac
    describe_pkg "$p"
  done < "$PKGS_FILE"
else
  echo "no packages file (generate with catalog-packages.py)"
fi
rm -rf "$INSTALLED_DIR"

section "network"
for p in net.dns1 net.dns2; do prop "$p"; done
settings get global private_dns_mode 2>/dev/null | sed 's/^/private_dns_mode=/'
settings get global private_dns_specifier 2>/dev/null | sed 's/^/private_dns_specifier=/'
dumpsys connectivity 2>/dev/null | grep -m3 -oE 'VPN[^,]*CONNECTED' | sed 's/^/vpn: /'
