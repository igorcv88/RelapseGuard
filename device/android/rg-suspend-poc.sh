#!/system/bin/sh
# RelapseGuard — PoC de suspensão reversível por usuário Android + pacote.
# Comandos pm/dumpsys recebem </dev/null para não consumir a entrada dos laços.
# Não é o enforcer de produção. Objetivo: provar no build real que `pm suspend`
# funciona com o privilégio disponível (KernelSU/adb shell), persiste após reboot
# e é revertido apenas para o que esta PoC alterou.
#
#   sh rg-suspend-poc.sh apply   ALLOWLIST USER PKG...   # suspende e registra no ledger
#   sh rg-suspend-poc.sh status  ALLOWLIST               # estado dos alvos registrados/permitidos
#   sh rg-suspend-poc.sh restore                         # reverte somente o que está no ledger
#
# ALLOWLIST: arquivo com um pacote por linha (app sintético de teste ou alvo observado
# localmente). Pacotes fora dela ou na lista de proteção são recusados.
set -u
DIR=/data/local/tmp/relapseguard-poc
LEDGER="$DIR/ledger.txt"
PROTECTED="com.android.vending com.google.android.gms com.google.android.gsf com.whatsapp com.whatsapp.w4b
com.sec.android.app.samsungapps com.google.android.packageinstaller com.android.packageinstaller
com.android.phone com.android.settings com.android.systemui com.facebook.katana com.facebook.orca"

die() { echo "error: $*" >&2; exit 1; }
if ! { mkdir -p "$DIR" && chmod 700 "$DIR" && touch "$LEDGER" && chmod 600 "$LEDGER"; }; then die "cannot prepare $DIR"; fi

user_flag() { # user pkg field -> value
  dumpsys package "$2" </dev/null 2>/dev/null | grep -E "^ +User $1:" | head -1 | grep -oE "$3=[^ ]*" | cut -d= -f2
}
is_suspended() { [ "$(user_flag "$1" "$2" suspended)" = "true" ]; }
is_installed() { [ "$(user_flag "$1" "$2" installed)" = "true" ]; }
in_ledger() { grep -qxF "$1 $2" "$LEDGER"; }
allowed() {
  for p in $PROTECTED; do [ "$p" = "$2" ] && return 1; done
  grep -qxF "$2" "$1"
}

cmd="${1:-}"; shift 2>/dev/null || true
case "$cmd" in
  apply)
    [ $# -ge 3 ] || die "usage: apply ALLOWLIST USER PKG..."
    allow="$1"; user="$2"; shift 2
    [ -f "$allow" ] || die "allowlist not found"
    case "$user" in ''|*[!0-9]*) die "user must be numeric" ;; esac
    for pkg in "$@"; do
      allowed "$allow" "$pkg" || { echo "refused $user $pkg (not allowlisted or protected)"; continue; }
      is_installed "$user" "$pkg" || { echo "skip $user $pkg (not installed for user)"; continue; }
      if is_suspended "$user" "$pkg"; then
        if in_ledger "$user" "$pkg"; then echo "ok $user $pkg (already ours)"
        else echo "foreign $user $pkg (pre-existing suspension, not owned)"; fi
        continue
      fi
      t0=$(date +%s%N 2>/dev/null)
      pm suspend --user "$user" "$pkg" </dev/null >/dev/null 2>&1
      t1=$(date +%s%N 2>/dev/null)
      if is_suspended "$user" "$pkg"; then
        in_ledger "$user" "$pkg" || echo "$user $pkg" >> "$LEDGER"
        echo "suspended $user $pkg ms=$(( (t1 - t0) / 1000000 ))"
      else
        echo "FAILED $user $pkg (pm suspend did not take effect)"
      fi
    done
    ;;
  status)
    allow="${1:-}"
    { cat "$LEDGER"; [ -n "$allow" ] && [ -f "$allow" ] && pm list users 2>/dev/null |
        sed -n 's/.*UserInfo{\([0-9]*\):.*/\1/p' | while read -r u; do grep -v '^#' "$allow" | sed "s/^/$u /"; done; } |
      sort -u | while read -r user pkg; do
        [ -n "$pkg" ] || continue
        is_installed "$user" "$pkg" || continue
        own=no; in_ledger "$user" "$pkg" && own=yes
        echo "user=$user pkg=$pkg suspended=$(user_flag "$user" "$pkg" suspended) owned=$own"
      done
    ;;
  restore)
    tmp="$LEDGER.tmp"; : > "$tmp"
    while read -r user pkg; do
      [ -n "$pkg" ] || continue
      pm unsuspend --user "$user" "$pkg" </dev/null >/dev/null 2>&1
      if is_suspended "$user" "$pkg"; then
        echo "FAILED restore $user $pkg (kept in ledger)"; echo "$user $pkg" >> "$tmp"
      else
        echo "restored $user $pkg"
      fi
    done < "$LEDGER"
    mv "$tmp" "$LEDGER"
    ;;
  *) die "usage: apply|status|restore (see header)" ;;
esac
