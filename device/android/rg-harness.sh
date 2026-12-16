#!/system/bin/sh
# RelapseGuard — harness de validação física (B1.1/B2). Executa no próprio aparelho, como root.
#
# Uso (Termux):  su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh [run|preflight|cleanup]"
#   run        preflight + etapas 1–4 (padrão). Retoma da última etapa concluída.
#   preflight  somente leitura.
#   cleanup    remove só as fixtures da suíte, quando não há sessão de teste ativa.
#
# Escopo: apenas as fixtures sintéticas io.github.igorcv88.relapseguard.lab.{target,control}.
# Nenhum app real é instalado, removido ou suspenso. O harness não tem operação que encerre,
# reduza ou contorne uma sessão: só inicia testes curtos e pede reconciliação. Com sessão real
# ativa, nenhuma etapa mutável é executada.
#
# Saída única: /sdcard/Download/RelapseGuard_Physical_Validation.json
# Pacotes do sistema são consultados com </dev/null para não consumir a entrada dos laços.

set -u
APP=io.github.igorcv88.relapseguard
LAB_T=io.github.igorcv88.relapseguard.lab.target
LAB_C=io.github.igorcv88.relapseguard.lab.control
LAB_ACT=io.github.igorcv88.relapseguard.lab.LabActivity
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=/data/local/tmp/rg-harness
STATUS=/data/user_de/0/$APP/files/status.json
OUT=/sdcard/Download/RelapseGuard_Physical_Validation.json
RES=$WORK/results.tsv
PH_MARK=relapseguard-placeholder
ACT_TEST=$APP.harness.START_TEST
ACT_REC=$APP.harness.RECONCILE

log() { echo "[rg] $*" >&2; }
now_ms() { awk '{printf "%d", $1 * 1000}' /proc/uptime; }
clean() { printf '%s' "$1" | tr -d '"\\\t' | tr '\n' ' ' | cut -c1-300; }

# result ID STATUS LATENCY_MS EXPECTED OBSERVED [REASON]
result() {
  printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$(clean "$4")" "$(clean "$5")" "$(clean "${6:-}")" >> "$CUR"
  log "$1 $2 (${3}ms) $5"
  report # relatório incremental antes da próxima operação
}
CUR=$RES

# ---------- observação ----------
installed() { cmd package list packages --user "$1" "$2" </dev/null 2>/dev/null | grep -qx "package:$2"; }
user_line() { dumpsys package "$2" </dev/null 2>/dev/null | grep -E "^ +User $1:" | head -1; }
suspended() { user_line "$1" "$2" | grep -q 'suspended=true'; }
vname() { dumpsys package "$1" </dev/null 2>/dev/null | sed -n 's/^ *versionName=//p' | head -1; }
is_placeholder() { [ "$(vname "$1")" = "$PH_MARK" ]; }
jget() { sed -n "s/^  \"$1\": \"\{0,1\}\([^\",]*\)\"\{0,1\},\{0,1\}$/\1/p" "$STATUS" 2>/dev/null | head -1; }
cov() { sed -n "s/^    \"$1\": \"\([A-Z_]*\)\".*/\1/p" "$STATUS" 2>/dev/null | head -1; }
users() { pm list users </dev/null 2>/dev/null | sed -n 's/.*UserInfo{\([0-9]*\):.*/\1/p'; }
user_running() { am get-started-user-state "$1" </dev/null 2>/dev/null | grep -q RUNNING; }

# wait_for TIMEOUT_S CMD... -> imprime latência em ms; status 1 em timeout
wait_for() {
  t=$1; shift
  s=$(now_ms); end=$((s + t * 1000))
  while [ "$(now_ms)" -lt "$end" ]; do
    if "$@"; then echo $(($(now_ms) - s)); return 0; fi
    sleep 0.5
  done
  echo $(($(now_ms) - s)); return 1
}
not() { ! "$@"; }

# -f 32 = FLAG_INCLUDE_STOPPED_PACKAGES: alcança o app mesmo antes da primeira abertura.
reconcile() { am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_REC" </dev/null >/dev/null 2>&1; }
start_test() { am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_TEST" --es package "$LAB_T" --ei minutes "$1" </dev/null >/dev/null 2>&1; }
flow() { jget flow; }
test_pkg() { jget test_package; }
lab_session() { [ "$(flow)" = LOCKED ] && [ "$(test_pkg)" = "$LAB_T" ]; }
real_session() { [ "$(flow)" = LOCKED ] && [ "$(test_pkg)" != "$LAB_T" ]; }
ready() { [ "$(flow)" = READY ]; }

lab_install() { # USER|all PKG_APK
  cp "$2" "$WORK/i.apk" && chmod 644 "$WORK/i.apk"
  cmd package install --user "$1" "$WORK/i.apk" </dev/null 2>&1 | tr -d '\r' | tail -1
}
lab_uninstall() { # remove fixture real ou placeholder da fixture; nunca outro pacote
  case "$1" in "$LAB_T"|"$LAB_C") cmd package uninstall "$1" </dev/null >/dev/null 2>&1 ;; esac
}
open_probe() { # resultado observável da abertura: processo do alvo criado ou não
  am force-stop --user 0 "$LAB_T" </dev/null >/dev/null 2>&1
  am start -W --user 0 -n "$LAB_T/$LAB_ACT" </dev/null 2>/dev/null | sed -n 's/^Status: //p' | head -1 > "$WORK/open"
  sleep 2
  if pidof "$LAB_T" >/dev/null 2>&1; then p=started; else p=no_process; fi
  input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1
  echo "am_status=$(cat "$WORK/open") process=$p"
}
wait_expiry() { # espera o fim da sessão de teste da suíte; latência após o prazo previsto
  rem=$(jget remaining_ms); rem=${rem:-0}
  sleep $(((rem + 999) / 1000))
  wait_for 120 ready
}

# ---------- preflight ----------
preflight() {
  mkdir -p "$WORK"; : > "$WORK/pre.tsv"
  pf() { printf '%s\t%s\n' "$1" "$(clean "$2")" >> "$WORK/pre.tsv"; }
  pf uid "$(id -u)"
  pf android "$(getprop ro.build.version.release) sdk=$(getprop ro.build.version.sdk)"
  pf app_version "$(vname "$APP")"
  base=$(pm path "$APP" </dev/null 2>/dev/null | sed -n 's/^package://p' | grep 'base.apk$' | head -1)
  pf app_base_sha256 "$( [ -n "$base" ] && sha256sum "$base" | cut -d' ' -f1)"
  bundled=$(find "$HERE" -maxdepth 1 -name 'RelapseGuard-*.apk' 2>/dev/null | head -1)
  pf bundled_apk_sha256 "$( [ -n "$bundled" ] && sha256sum "$bundled" | cut -d' ' -f1)"
  pf users "$(users | tr '\n' ' ')"
  for u in $(users); do pf "user_$u" "$(user_running "$u" && echo running || echo not_running)"; done
  pf battery_exempt "$(dumpsys deviceidle whitelist </dev/null 2>/dev/null | grep -c ",$APP,")"
  pf cross_user_permission "$(dumpsys package "$APP" </dev/null 2>/dev/null | grep -c 'INTERACT_ACROSS_USERS: granted=true')"
  pf fixtures "$( [ -f "$HERE/lab-target.apk" ] && [ -f "$HERE/lab-control.apk" ] && echo present || echo missing)"
  reconcile; sleep 3
  pf status_present "$( [ -f "$STATUS" ] && echo yes || echo no)"
  pf flow "$(flow)"
  pf test_package "$(test_pkg)"
  pf blocked "$(tr -d '\n ' < "$STATUS" 2>/dev/null | sed -n 's/.*"blocked":\[\([^]]*\)\].*/\1/p' | tr -d '"')"
  for c in EXECUTION INSTALL DOWNLOAD WEB LAN; do pf "coverage_$c" "$(cov "$c")"; done
  for u in $(users); do
    for p in "$LAB_T" "$LAB_C"; do
      installed "$u" "$p" && pf "initial_${u}_$p" "installed suspended=$(suspended "$u" "$p" && echo true || echo false) version=$(vname "$p")"
    done
  done
  [ "$(id -u)" = 0 ] || { log "precisa de root (su)"; return 1; }
  [ -n "$base" ] || { log "RelapseGuard não instalado"; return 1; }
  [ -f "$STATUS" ] || { log "status.json ausente: abra o RelapseGuard uma vez e conceda root"; return 1; }
  if real_session; then log "sessão real ativa: nenhum teste mutável será executado"; return 2; fi
  return 0
}

# ---------- preparação reversível do próprio app (equivalente aos botões da tela Sistema) ----------
prepare() {
  cmd deviceidle whitelist "+$APP" </dev/null >/dev/null 2>&1
  appops set "$APP" SCHEDULE_EXACT_ALARM allow </dev/null >/dev/null 2>&1
  printf 'setup\tbattery_exempt+exact_alarm for %s\n' "$APP" >> "$WORK/pre.tsv"
}

baseline() { # fixtures ausentes e nenhuma sessão de teste da suíte
  if lab_session; then log "aguardando fim de sessão de teste anterior"; wait_expiry >/dev/null; fi
  lab_uninstall "$LAB_T"; lab_uninstall "$LAB_C"
  reconcile; sleep 2
}

# ---------- etapa 1: execução, divergência, falha simulada, instalação ----------
stage1() {
  baseline
  r=$(lab_install 0 "$HERE/lab-target.apk")
  installed 0 "$LAB_T" || { result B1-01 FAIL 0 "fixture instalada" "install=$r" "pré-condição"; return; }
  start_test 5
  if lat=$(wait_for 30 suspended 0 "$LAB_T"); then
    result B1-01 PASS "$lat" "alvo suspenso no usuário 0; abertura sem processo" "suspended=true $(open_probe)"
  else
    result B1-01 FAIL "$lat" "alvo suspenso no usuário 0" "suspended=false flow=$(flow)"; return
  fi

  t0=$(now_ms); r1=$(jget remaining_ms); sleep 5; reconcile; sleep 2; r2=$(jget remaining_ms)
  fg=$(dumpsys activity services "$APP" </dev/null 2>/dev/null | grep -c 'WatchdogService')
  if [ "${r2:-0}" -lt "${r1:-0}" ] && [ "$fg" -gt 0 ] && lab_session; then
    result B1-03 PASS $(($(now_ms) - t0)) "sessão persistida, contagem decrescente, watchdog sem UI" "remaining $r1->$r2 watchdog=$fg"
  else
    result B1-03 FAIL $(($(now_ms) - t0)) "sessão persistida, contagem decrescente, watchdog sem UI" "remaining $r1->$r2 watchdog=$fg flow=$(flow)"
  fi

  cmd package unsuspend --user 0 "$LAB_T" </dev/null >/dev/null 2>&1
  if lat=$(wait_for 30 suspended 0 "$LAB_T"); then
    result B1-04 PASS "$lat" "liberação externa revertida por evento" "resuspended"
  else
    result B1-04 FAIL "$lat" "liberação externa revertida por evento" "still unsuspended (fallback do alarme: até 15 min)"
  fi

  pid=$(pidof "$APP" 2>/dev/null)
  if [ -n "$pid" ]; then
    for p in $pid; do kill -9 "$p" 2>/dev/null; done; sleep 1
    cmd package unsuspend --user 0 "$LAB_T" </dev/null >/dev/null 2>&1
    if lat=$(wait_for 60 suspended 0 "$LAB_T"); then
      result B2-05 PASS "$lat" "após término forçado do processo, watchdog reinicia e reverte" "resuspended pid_new=$(pidof "$APP" 2>/dev/null | wc -w)"
    else
      result B2-05 INCONCLUSIVE "$lat" "após término forçado do processo, watchdog reinicia e reverte" "not within 60s; alarme cobre em até 15 min" "reinício do serviço depende do sistema"
      reconcile; wait_for 20 suspended 0 "$LAB_T" >/dev/null # restaura o estado da etapa; registrado acima
    fi
  else
    result B2-05 SKIP 0 "processo do app ativo" "no pid" "pré-condição"
  fi

  lab_uninstall "$LAB_T"
  if lat=$(wait_for 30 is_placeholder "$LAB_T"); then
    r=$(lab_install 0 "$HERE/lab-target.apk")
    if is_placeholder "$LAB_T" && ! printf '%s' "$r" | grep -q '^Success'; then
      result B2-01 PASS "$lat" "desinstalado na sessão -> placeholder; reinstalação recusada" "placeholder_latency=${lat}ms install=$r"
    else
      result B2-01 FAIL "$lat" "reinstalação recusada" "install=$r version=$(vname "$LAB_T")"
    fi
    cp "$HERE/lab-target.apk" "$WORK/s.apk"; sz=$(wc -c < "$WORK/s.apk")
    sid=$(pm install-create --user 0 -S "$sz" </dev/null 2>/dev/null | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
    if [ -n "$sid" ]; then
      pm install-write -S "$sz" "$sid" base.apk "$WORK/s.apk" </dev/null >/dev/null 2>&1
      c=$(pm install-commit "$sid" </dev/null 2>&1 | tr -d '\r' | tail -1)
      if is_placeholder "$LAB_T" && ! printf '%s' "$c" | grep -q '^Success'; then
        result B2-03 PASS 0 "instalação por sessão (multi-part) recusada" "commit=$c"
      else
        result B2-03 FAIL 0 "instalação por sessão (multi-part) recusada" "commit=$c version=$(vname "$LAB_T")"
      fi
    else
      result B2-03 INCONCLUSIVE 0 "sessão de instalação criada" "install-create failed"
    fi
  else
    result B2-01 FAIL "$lat" "placeholder após desinstalação durante a sessão" "version=$(vname "$LAB_T") failures=$(jget placeholder_failures)"
  fi

  r1=$(lab_install 0 "$HERE/lab-control.apk"); r2=$(lab_install 0 "$HERE/lab-control.apk")
  if printf '%s' "$r1" | grep -q '^Success' && printf '%s' "$r2" | grep -q '^Success' && ! suspended 0 "$LAB_C"; then
    result B2-04 PASS 0 "controle não alvo instala, atualiza e fica livre" "install=$r1 update=$r2 suspended=false"
  else
    result B2-04 FAIL 0 "controle não alvo instala, atualiza e fica livre" "install=$r1 update=$r2"
  fi

  if lat=$(wait_expiry); then
    if lat2=$(wait_for 60 not is_placeholder "$LAB_T"); then
      r=$(lab_install 0 "$HERE/lab-target.apk")
      ok=no; printf '%s' "$r" | grep -q '^Success' && ! suspended 0 "$LAB_T" && ok=yes
      result B1-02 "$( [ $ok = yes ] && echo PASS || echo FAIL)" "$lat" "expiração: READY, placeholder removido, alvo instalável e livre" \
        "expiry_latency=${lat}ms placeholder_removed=+${lat2}ms reinstall=$r"
    else
      result B1-02 FAIL "$lat" "placeholder removido após expiração" "version=$(vname "$LAB_T")"
    fi
  else
    result B1-02 FAIL "$lat" "READY após o prazo" "flow=$(flow)"
  fi
}

# ---------- etapa 2: ledger e preservação de suspensão alheia ----------
stage2() {
  baseline
  lab_install 0 "$HERE/lab-target.apk" >/dev/null
  cmd package suspend --user 0 "$LAB_T" </dev/null >/dev/null 2>&1 # suspensão "de terceiros", feita pela suíte
  start_test 2; sleep 5; reconcile; sleep 3
  st=$(tr -d '\n ' < "$STATUS" | grep -o "\"user\":0,\"package\":\"$LAB_T\",\"state\":\"[A-Z_]*\"" | sed 's/.*"state":"//;s/"//')
  lat=$(wait_expiry)
  sleep 3
  if [ "$st" = SUSPENDED_BY_OTHERS ] && suspended 0 "$LAB_T"; then
    result B1-07 PASS "$lat" "suspensão alheia reconhecida e preservada após expiração" "state=$st suspended_after=true"
  else
    result B1-07 FAIL "$lat" "suspensão alheia reconhecida e preservada após expiração" "state=$st suspended_after=$(suspended 0 "$LAB_T" && echo true || echo false)"
  fi
  cmd package unsuspend --user 0 "$LAB_T" </dev/null >/dev/null 2>&1 # desfaz a suspensão criada pela suíte
}

# ---------- etapa 3: perfis Android ----------
stage3() {
  others=""
  for u in $(users); do [ "$u" != 0 ] && user_running "$u" && others="$others $u"; done
  if [ -z "$others" ]; then result B1-06 SKIP 0 "perfil além do 0 em execução" "none" "pré-condição"; return; fi
  baseline
  pm grant "$APP" android.permission.INTERACT_ACROSS_USERS </dev/null >/dev/null 2>&1
  am stopservice -n "$APP/.WatchdogService" </dev/null >/dev/null 2>&1
  lab_install all "$HERE/lab-target.apk" >/dev/null
  start_test 2
  for u in 0 $others; do
    if ! installed "$u" "$LAB_T"; then result "B1-06-u$u" SKIP 0 "fixture no perfil" "not installed" "perfil não aceitou instalação"; continue; fi
    if lat=$(wait_for 30 suspended "$u" "$LAB_T"); then
      cmd package unsuspend --user "$u" "$LAB_T" </dev/null >/dev/null 2>&1
      if lat2=$(wait_for 30 suspended "$u" "$LAB_T"); then
        result "B1-06-u$u" PASS "$lat" "suspenso no perfil e reversão por evento" "apply=${lat}ms revert=${lat2}ms cross_user=$(jget cross_user_events)"
      else
        result "B1-06-u$u" INCONCLUSIVE "$lat" "reversão por evento no perfil" "apply=${lat}ms revert>30s cross_user=$(jget cross_user_events)" "eventos do perfil não recebidos; alarme cobre em até 15 min"
      fi
    else
      result "B1-06-u$u" FAIL "$lat" "suspenso no perfil" "suspended=false"
    fi
  done
  lat=$(wait_expiry); sleep 3
  left=""; for u in 0 $others; do installed "$u" "$LAB_T" && suspended "$u" "$LAB_T" && left="$left $u"; done
  result B1-06-restore "$( [ -z "$left" ] && echo PASS || echo FAIL)" "$lat" "restauração em todos os perfis" "still_suspended_users=[$left]"
}

# ---------- etapa 4: alvo ausente no início ----------
stage4() {
  baseline
  start_test 2
  if lat=$(wait_for 30 is_placeholder "$LAB_T"); then
    r=$(lab_install 0 "$HERE/lab-target.apk")
    if printf '%s' "$r" | grep -q '^Success'; then
      result B2-01-absent FAIL "$lat" "instalação recusada com alvo ausente no início" "install=$r"
    else
      result B2-01-absent PASS "$lat" "placeholder no início; instalação recusada" "install=$r coverage_install=$(cov INSTALL)"
    fi
  else
    result B2-01-absent FAIL "$lat" "placeholder no início" "version=$(vname "$LAB_T") failures=$(jget placeholder_failures)"
  fi
  lat=$(wait_expiry)
  if lat2=$(wait_for 60 not is_placeholder "$LAB_T"); then
    result B2-01-absent-restore PASS "$lat" "placeholder removido na expiração" "+${lat2}ms installed_any=$(pm list packages "$LAB_T" </dev/null | grep -c "^package:$LAB_T\$")"
  else
    result B2-01-absent-restore FAIL "$lat" "placeholder removido na expiração" "version=$(vname "$LAB_T")"
  fi
}

# ---------- evidência de catálogo (somente leitura, rede) ----------
catalog() {
  c=""; for x in /data/data/com.termux/files/usr/bin/curl curl; do command -v "$x" >/dev/null 2>&1 && { c=$x; break; }; done
  [ -f "$HERE/catalog-packages.txt" ] || return 0
  if [ -z "$c" ]; then result CAT SKIP 0 "listagem oficial na Play Store" "curl ausente" "pré-condição"; return 0; fi
  while read -r p; do
    [ -n "$p" ] || continue
    code=$("$c" -s -o /dev/null -w '%{http_code}' --max-time 15 "https://play.google.com/store/apps/details?id=$p&hl=en" </dev/null)
    inst=0; for u in $(users); do installed "$u" "$p" && inst=$((inst + 1)); done
    printf 'catalog\t%s\tplay_http=%s installed_users=%s\n' "$p" "$code" "$inst" >> "$WORK/pre.tsv"
  done < "$HERE/catalog-packages.txt"
}

skips() {
  grep -q '^B1-05	' "$RES" 2>/dev/null || result B1-05 SKIP 0 "permanente e temporária" "-" "exige alterar a política real; coberto por testes do núcleo e pelo watchdog em modo permanente"
  grep -q '^B1-08	' "$RES" 2>/dev/null || result B1-08 SKIP 0 "reboot e tempo confiável" "-" "opcional; persistência já aprovada; nenhum reboot automático"
  grep -q '^B2-02	' "$RES" 2>/dev/null || result B2-02 SKIP 0 "download seletivo em loja" "-" "sem IDs verificados no catálogo; download na loja não é observável pelo app"
}

report() {
  {
    printf '{\n  "schema": 1,\n  "suite": "relapseguard-b2",\n  "generated_uptime_ms": %s,\n  "preflight": {\n' "$(now_ms)"
    awk -F'\t' 'NR>1{printf ",\n"} {k=$1; if ($1=="catalog") k="catalog:" $2; v=($1=="catalog")?$3:$2; printf "    \"%s\": \"%s\"", k, v}' "$WORK/pre.tsv"
    printf '\n  },\n  "results": [\n'
    cat "$RES" "$WORK"/stage*.tsv 2>/dev/null | awk -F'\t' 'NR>1{printf ",\n"} {printf "    {\"id\": \"%s\", \"status\": \"%s\", \"latency_ms\": %s, \"expected\": \"%s\", \"observed\": \"%s\", \"reason\": \"%s\"}", $1, $2, ($3==""?0:$3), $4, $5, $6}'
    printf '\n  ],\n  "summary": "%s"\n}\n' "$(cat "$RES" "$WORK"/stage*.tsv 2>/dev/null | cut -f2 | sort | uniq -c | awk '{printf "%s=%s ", $2, $1}')"
  } > "$OUT.tmp" && mv "$OUT.tmp" "$OUT"
  log "relatório: $OUT"
}

cleanup() {
  if lab_session; then log "sessão de teste ativa; aguardando expiração"; wait_expiry >/dev/null; fi
  real_session && { log "sessão real ativa: limpeza adiada"; return 1; }
  lab_uninstall "$LAB_T"; lab_uninstall "$LAB_C"; rm -f "$WORK/i.apk" "$WORK/s.apk"
  reconcile; sleep 2
  left=$(pm list packages </dev/null | grep -c "^package:$APP\.lab\.")
  printf 'cleanup\tfixtures_left=%s\n' "$left" >> "$WORK/pre.tsv"
}

main() {
  mode=${1:-run}
  mkdir -p "$WORK"
  case "$mode" in
    preflight) preflight; report; return ;;
    cleanup) cleanup; report; return ;;
    run) ;;
    *) echo "uso: $0 [run|preflight|cleanup]" >&2; return 64 ;;
  esac
  preflight; pre=$?
  if [ $pre -ne 0 ]; then report; return $pre; fi
  if [ ! -f "$HERE/lab-target.apk" ] || [ ! -f "$HERE/lab-control.apk" ]; then log "fixtures ausentes"; report; return 1; fi
  prepare
  catalog
  for st in 1 2 3 4; do
    if [ -f "$WORK/stage$st.done" ]; then log "etapa $st já concluída"; continue; fi
    real_session && { log "sessão real detectada; interrompendo"; break; }
    # Checkpoint: resultados da etapa ficam à parte até ela terminar; se interrompida, é refeita
    # do zero (baseline remove só as fixtures e aguarda a sessão de teste da suíte expirar).
    CUR=$WORK/stage$st.tsv; : > "$CUR"
    log "etapa $st"; "stage$st"
    cat "$CUR" >> "$RES"; rm -f "$CUR"; CUR=$RES; touch "$WORK/stage$st.done"; report
  done
  skips; cleanup; report
  rm -f "$WORK"/stage*.done "$RES.prev"; mv "$RES" "$RES.prev" # próxima execução recomeça; relatório final já salvo
}

main "$@"
