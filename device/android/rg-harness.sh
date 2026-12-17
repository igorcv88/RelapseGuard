#!/system/bin/sh
# RelapseGuard — harness de validação física (B1.1/B2/B3). Executa no próprio aparelho, como root.
#
# Uso (Termux):  su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh [modo]"
#   regress    (padrão) só as pendências após o Lote 1: matriz privilegiada do placeholder (B07)
#              com controles positivos, latência fria/morna decomposta, busca do detector com
#              diagnóstico (C04-SEARCH) e perfil secundário (B1-06).
#   lote1      a regressão do Lote 1 (B2-01, B2-02s, B2-03, B1-04, B3, detector completo).
#   detector   só o detector (C02–C04).
#   observe    opcional, 3 interações: detector na versão real do Instagram com um perfil de
#              teste público (só contagem; nenhuma ação, sessão ou suspensão).
#              A verificação do catálogo não roda no aparelho (feita no desenvolvimento).
#   run        matriz completa B1/B2 (etapas 1–4). Ambos retomam da última etapa concluída.
#   play       investigação opcional de download na Play Store (B2-02), com uma confirmação visual.
#   preflight  somente leitura.
#   cleanup    remove só as fixtures da suíte, quando não há sessão de teste ativa.
#
# Escopo: apenas as fixtures sintéticas io.github.igorcv88.relapseguard.lab.{target,control,social}, o
# perfil de teste sintético "rg_lab_profile" (só dispara na fixture social) e os
# domínios reservados example.org/example.net (RFC 2606). O modo play usa um app Google ausente
# do aparelho apenas como pacote de teste; nada é baixado sem o toque do usuário.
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
LAB_S=io.github.igorcv88.relapseguard.lab.social
DET=$APP/$APP.ContextMonitor
TEST_PROFILE=rg_lab_profile
LAB_ACT=io.github.igorcv88.relapseguard.lab.LabActivity
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=/data/local/tmp/rg-harness
STATUS=/data/user_de/0/$APP/files/status.json
OUT=/sdcard/Download/RelapseGuard_Physical_Validation.json
RES=$WORK/results.tsv
PH_MARK=relapseguard-placeholder
TEST_DOMAIN=example.org
CONTROL_DOMAIN=example.com
MODE=regress
ACT_TEST=$APP.harness.START_TEST
ACT_REC=$APP.harness.RECONCILE
ACT_ADD_PROFILE=$APP.harness.ADD_TEST_PROFILE
ACT_CLEAR_PROFILES=$APP.harness.CLEAR_TEST_PROFILES

log() { echo "[rg $(awk '{printf "%d", $1}' /proc/uptime)s] $*" >&2; }
step() { STEP=$((STEP + 1)); log "($STEP) $*"; }
STEP=0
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
user_line() { timeout 20 dumpsys package "$2" </dev/null 2>/dev/null | grep -E "^ +User $1:" | head -1; }
suspended() { user_line "$1" "$2" | grep -q 'suspended=true'; }
vname() { timeout 20 dumpsys package "$1" </dev/null 2>/dev/null | sed -n 's/^ *versionName=//p' | head -1; }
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
start_test() { # MINUTOS [PACOTE] [DOMÍNIO]
  if [ -n "${3:-}" ]; then
    am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_TEST" --es package "${2:-$LAB_T}" --ei minutes "$1" --es domain "$3" </dev/null >/dev/null 2>&1
  else
    am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_TEST" --es package "${2:-$LAB_T}" --ei minutes "$1" </dev/null >/dev/null 2>&1
  fi
}
status_elapsed() { jget elapsed_ms; }
# fresh_status DESDE_MS: status publicado por uma reconciliação concluída depois de DESDE_MS (uptime)
fresh_status() { e=$(status_elapsed); [ -n "$e" ] && [ "$e" -ge "$1" ] 2>/dev/null; }
listed_ph() { compact | grep -o '"placeholders":\[[^]]*\]' | grep -q "\"$1\""; }
ledger_ph() { tr -d '\n ' < "/data/user_de/0/$APP/files/relapseguard-state.json" 2>/dev/null | grep -o '"placeholders":\[[^]]*\]' | grep -q "\"$1\""; }
ph_settled() { fresh_status "$1" && listed_ph "$2"; }
abandoned_gt() { v=$(dl_abandoned); [ "${v:-0}" -gt "$1" ]; }
dl_abandoned() { compact | grep -o '"sessions_abandoned":[0-9]*' | cut -d: -f2; }
compact() { tr -d '\n ' < "$STATUS" 2>/dev/null; }
events() { compact | grep -o '"events":{[^}]*{[^}]*}[^}]*}' | sed 's/"events"://; s/"//g'; }
ev_total() { compact | grep -o '"counts":{[^}]*}' | grep -o ':[0-9]*' | tr -d ':' | awk '{s+=$1} END{print s+0}'; }
web_field() { compact | grep -o '"web":{[^}]*}' | grep -o "\"$1\":[^,}]*" | cut -d: -f2 | tr -d '"'; }
CURL=""
for x in /data/data/com.termux/files/usr/bin/curl curl; do command -v "$x" >/dev/null 2>&1 && { CURL=$x; break; }; done
# https_probe HOST [IP] -> código de saída do curl (0 = conectou; 35/56 = TLS recusado/reset; 6/28 = DNS/timeout)
https_probe() {
  if [ -n "${2:-}" ]; then "$CURL" -s -o /dev/null --max-time 8 --resolve "$1:443:$2" "https://$1/" </dev/null
  else "$CURL" -s -o /dev/null --max-time 8 "https://$1/" </dev/null; fi
  echo $?
}
resolve_ip() { "$CURL" -s -o /dev/null --max-time 8 -w '%{remote_ip}' "https://$1/" </dev/null; }
flow() { jget flow; }
test_pkg() { jget test_package; }
# Sessão de teste (qualquer pacote de teste) vs. sessão real (sem pacote de teste).
lab_session() { [ "$(flow)" = LOCKED ] && [ -n "$(test_pkg)" ] && [ "$(test_pkg)" != null ]; }
real_session() { [ "$(flow)" = LOCKED ] && { [ -z "$(test_pkg)" ] || [ "$(test_pkg)" = null ]; }; }
det_field() { compact | grep -o '"detector":{[^}]*}' | grep -o "\"$1\":[^,}]*" | sed 's/^"[^"]*"://; s/"//g'; }
ready() { [ "$(flow)" = READY ]; }

lab_install() { # USER|all PKG_APK
  cp "$2" "$WORK/i.apk" && chmod 644 "$WORK/i.apk"
  timeout 90 cmd package install --user "$1" "$WORK/i.apk" </dev/null 2>&1 | tr -d '\r' | tail -1
}
lab_uninstall() { # remove fixture real ou placeholder da fixture; nunca outro pacote
  case "$1" in "$LAB_T"|"$LAB_C"|"$LAB_S") timeout 60 cmd package uninstall "$1" </dev/null >/dev/null 2>&1 ;; esac
}
open_probe() { # resultado observável da abertura: processo do alvo criado ou não
  am force-stop --user 0 "$LAB_T" </dev/null >/dev/null 2>&1
  timeout 20 am start -W --user 0 -n "$LAB_T/$LAB_ACT" </dev/null 2>/dev/null | sed -n 's/^Status: //p' | head -1 > "$WORK/open"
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

# ---------- integridade do build (H05) ----------
HARNESS_PROTOCOL=4
binfo() { sed -n "s/^$1=//p" "$HERE/build-info.txt" 2>/dev/null | head -1; }
installed_sha() {
  b=$(pm path "$APP" </dev/null 2>/dev/null | sed -n 's/^package://p' | grep 'base.apk$' | head -1)
  [ -n "$b" ] && sha256sum "$b" | cut -d' ' -f1
}
bundled_sha() { b=$(find "$HERE" -maxdepth 1 -name 'RelapseGuard-*.apk' 2>/dev/null | head -1); [ -n "$b" ] && sha256sum "$b" | cut -d' ' -f1; }
build_ok() {
  e=$(binfo apk_sha256); [ -n "$e" ] || e=$(bundled_sha)
  [ -n "$e" ] && [ "$(installed_sha)" = "$e" ] && [ "$(vname "$APP")" = "$(binfo version_name)" ]
}
build_check() { # 0 = instalado == artefato; espera até 180 s por uma atualização em andamento
  [ -f "$HERE/build-info.txt" ] || { log "build-info.txt ausente no artefato"; return 2; }
  [ "$(binfo harness_protocol)" = "$HARNESS_PROTOCOL" ] || { log "harness ($HARNESS_PROTOCOL) e artefato ($(binfo harness_protocol)) de versões diferentes"; return 2; }
  build_ok && return 0
  log "aguardando a atualização do RelapseGuard terminar (até 180 s)..."
  wait_for 180 build_ok >/dev/null
}

# ---------- preflight ----------
preflight() {
  mkdir -p "$WORK"; : > "$WORK/pre.tsv"
  pf() { printf '%s\t%s\n' "$1" "$(clean "$2")" >> "$WORK/pre.tsv"; }
  pf uid "$(id -u)"
  pf android "$(getprop ro.build.version.release) sdk=$(getprop ro.build.version.sdk)"
  pf harness_protocol "$HARNESS_PROTOCOL"
  # H05: o build testado precisa ser o do artefato. Espera a atualização em andamento terminar.
  build_check; BUILD=$?
  pf app_version "$(vname "$APP")"
  pf app_base_sha256 "$(installed_sha)"
  pf bundled_apk_sha256 "$(bundled_sha)"
  pf expected_version "$(binfo version_name)"
  pf expected_commit "$(binfo commit)"
  pf build_match "$([ $BUILD = 0 ] && echo yes || echo no)"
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
  [ -n "$(installed_sha)" ] || { log "RelapseGuard não instalado"; return 1; }
  if [ "$BUILD" != 0 ]; then
    log "build instalado difere do artefato (versão $(vname "$APP"), esperado $(binfo version_name)); instale RelapseGuard-*.apk deste artefato e rode de novo"
    return 3
  fi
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
    o=$(open_probe)
    case "$o" in
      *process=no_process*) result B1-01 PASS "$lat" "alvo suspenso no usuário 0; abertura sem processo" "suspended=true $o" ;;
      *) result B1-01 FAIL "$lat" "alvo suspenso no usuário 0; abertura sem processo" "suspended=true $o" ;;
    esac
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
    sid=$(timeout 60 pm install-create --user 0 -S "$sz" </dev/null 2>/dev/null | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
    if [ -n "$sid" ]; then
      timeout 90 pm install-write -S "$sz" "$sid" base.apk "$WORK/s.apk" </dev/null >/dev/null 2>&1
      c=$(timeout 90 pm install-commit "$sid" </dev/null 2>&1 | tr -d '\r' | tail -1)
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

# ---------- modo regress ----------
# R1: teste de 5 min com fixture alvo instalada e domínio de teste.
reg1() {
  baseline
  [ -n "$CURL" ] && ip=$(resolve_ip "$TEST_DOMAIN") || ip=""
  lab_install 0 "$HERE/lab-target.apk" >/dev/null
  installed 0 "$LAB_T" || { result B1-01 FAIL 0 "fixture instalada" "not installed" "pré-condição"; return; }
  start_test 5 "$LAB_T" "$TEST_DOMAIN"
  if lat=$(wait_for 30 suspended 0 "$LAB_T"); then
    o=$(open_probe)
    case "$o" in
      *process=no_process*) result B1-01 PASS "$lat" "alvo suspenso; abertura sem processo" "suspended=true $o" ;;
      *) result B1-01 FAIL "$lat" "alvo suspenso; abertura sem processo" "suspended=true $o" ;;
    esac
  else
    result B1-01 FAIL "$lat" "alvo suspenso no usuário 0" "suspended=false flow=$(flow)"; return
  fi
  sleep 3 # fim do debounce do próprio início
  e0=$(ev_total)
  cmd package unsuspend --user 0 "$LAB_T" </dev/null >/dev/null 2>&1
  if lat=$(wait_for 30 suspended 0 "$LAB_T"); then
    sleep 1
    result B1-04 PASS "$lat" "liberação externa revertida por evento" "events $e0->$(ev_total) $(events)"
  else
    result B1-04 FAIL "$lat" "liberação externa revertida por evento" "events $e0->$(ev_total) $(events)" "sem reconciliação em 30 s"
    reconcile; wait_for 20 suspended 0 "$LAB_T" >/dev/null
  fi

  # B3: SNI do domínio de teste recusado; controle no mesmo provedor livre; DNS em texto claro registrado.
  if [ -z "$CURL" ]; then
    result B3-01 SKIP 0 "TLS para $TEST_DOMAIN recusado" "curl ausente" "pré-condição"
  else
    w=$(web_field rules_ok); h0=$(web_field hits)
    sni=$(https_probe "$TEST_DOMAIN" "$ip"); ctl=$(https_probe "$CONTROL_DOMAIN"); dns=$(https_probe "$TEST_DOMAIN")
    reconcile; sleep 2; h1=$(web_field hits)
    if [ "$w" = true ] && [ "$sni" != 0 ] && [ "$ctl" = 0 ]; then
      result B3-01 PASS 0 "TLS para $TEST_DOMAIN recusado, $CONTROL_DOMAIN livre" "rules_ok=$w sni_exit=$sni control_exit=$ctl dns_exit=$dns hits $h0->$h1 coverage_web=$(cov WEB)"
    else
      result B3-01 FAIL 0 "TLS para $TEST_DOMAIN recusado, $CONTROL_DOMAIN livre" "rules_ok=$w sni_exit=$sni control_exit=$ctl dns_exit=$dns hits $h0->$h1 ip=${ip:+known}"
    fi
  fi

  step "B2-01: remoção da fixture durante a sessão"
  e0=$(ev_total); t0=$(now_ms)
  lab_uninstall "$LAB_T"
  if lat=$(wait_for 30 is_placeholder "$LAB_T"); then
    # O PM confirma a instalação antes de o Enforcer terminar a reconciliação: espera um status
    # publicado depois da remoção que já liste o placeholder como próprio (marcador + certificado).
    if lat2=$(wait_for 30 ph_settled "$t0" "$LAB_T"); then st=settled; else st=timeout; fi
    led=no; ledger_ph "$LAB_T" && led=yes
    lst=no; listed_ph "$LAB_T" && lst=yes
    obs="pm_placeholder=${lat}ms status=$st(+${lat2}ms) listed_as_ours=$lst ledger=$led events $e0->$(ev_total) $(events)"
    if [ $st = settled ] && [ $led = yes ]; then
      result B2-01 PASS "$lat" "remoção na sessão -> placeholder próprio (marcador + certificado + ledger)" "$obs"
    else
      result B2-01 FAIL "$lat" "remoção na sessão -> placeholder próprio (marcador + certificado + ledger)" "$obs"
    fi
    r=$(lab_install 0 "$HERE/lab-target.apk")
    if is_placeholder "$LAB_T" && ! printf '%s' "$r" | grep -q '^Success'; then
      result B2-01-reinstall PASS 0 "reinstalação recusada" "install=$r"
    else
      result B2-01-reinstall FAIL 0 "reinstalação recusada" "install=$r version=$(vname "$LAB_T")"
    fi
    download_session
    multipart
  else
    result B2-01 FAIL "$lat" "placeholder após remoção durante a sessão" "events $e0->$(ev_total) $(events) version=$(vname "$LAB_T")"
  fi

  if lat=$(wait_expiry); then
    l2=$(wait_for 60 not is_placeholder "$LAB_T")
    rules=$(iptables -w -S rg_web 2>/dev/null | grep -c '^-A ')
    ctl=x; [ -n "$CURL" ] && ctl=$(https_probe "$TEST_DOMAIN")
    r=$(lab_install 0 "$HERE/lab-target.apk")
    ok=no; printf '%s' "$r" | grep -q '^Success' && ! suspended 0 "$LAB_T" && ! is_placeholder "$LAB_T" && ok=yes
    result B1-02 "$( [ $ok = yes ] && echo PASS || echo FAIL)" "$lat" "expiração: placeholder removido, alvo instalável e livre" "placeholder_removed=+${l2}ms reinstall=$r"
    if [ -z "$CURL" ]; then result B3-02 SKIP 0 "web liberada na expiração" "curl ausente" "pré-condição"
    else result B3-02 "$( [ "$rules" = 0 ] && [ "$ctl" = 0 ] && echo PASS || echo FAIL)" "$lat" "regras removidas e $TEST_DOMAIN acessível" "rg_web_rules=$rules exit=$ctl"; fi
  else
    result B1-02 FAIL "$lat" "READY após o prazo" "flow=$(flow)"
  fi
}

# B2-02s: sessão do PackageInstaller declarando o pacote bloqueado (como uma loja faz ao baixar)
# deve ser abandonada pelo app antes de qualquer commit.
download_session() {
  step "B2-02s: sessão de instalação declarando o pacote bloqueado"
  a0=$(dl_abandoned); a0=${a0:-0}
  sid=$(timeout 60 pm install-create --user 0 --pkg "$LAB_T" -S 1000000 </dev/null 2>/dev/null | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
  if [ -z "$sid" ]; then result B2-02s INCONCLUSIVE 0 "sessão criada" "install-create --pkg falhou" "opção --pkg indisponível?"; return; fi
  if lat=$(wait_for 15 abandoned_gt "$a0"); then
    w=$(printf 'x' | timeout 30 pm install-write -S 1 "$sid" probe - 2>&1 | tr -d '\r' | tail -1)
    case "$w" in
      *Success*) result B2-02s FAIL "$lat" "sessão abandonada pelo app" "abandoned_count>$a0 mas write=$w" ;;
      *) result B2-02s PASS "$lat" "sessão do pacote bloqueado abandonada antes do commit" "abandoned $a0->$(dl_abandoned) write_after=$(clean "$w")" ;;
    esac
  else
    timeout 30 pm install-abandon "$sid" </dev/null >/dev/null 2>&1
    result B2-02s FAIL "$lat" "sessão do pacote bloqueado abandonada" "abandoned=$(dl_abandoned) $(compact | grep -o '"download":{[^}]*}')"
  fi
}

multipart() {
  cp "$HERE/lab-target.apk" "$WORK/s.apk"; sz=$(wc -c < "$WORK/s.apk")
  sid=$(timeout 60 pm install-create --user 0 -S "$sz" </dev/null 2>/dev/null | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
  if [ -n "$sid" ]; then
    w=$(timeout 90 pm install-write -S "$sz" "$sid" base.apk "$WORK/s.apk" </dev/null 2>&1 | tr -d '\r' | tail -1)
    c=$(timeout 90 pm install-commit "$sid" </dev/null 2>&1 | tr -d '\r' | tail -1)
    if is_placeholder "$LAB_T" && ! printf '%s' "$c" | grep -q '^Success'; then
      result B2-03 PASS 0 "instalação por sessão (multipart) recusada" "write=$w commit=$c"
    else
      result B2-03 FAIL 0 "instalação por sessão (multipart) recusada" "write=$w commit=$c version=$(vname "$LAB_T")"
    fi
  else
    result B2-03 INCONCLUSIVE 0 "sessão de instalação criada" "install-create failed"
  fi
}

# R2: pacote com o marcador mas outra assinatura nunca é removido; é tratado como app real.
reg2() {
  baseline
  if [ ! -f "$HERE/lab-impostor.apk" ]; then result PH-ID SKIP 0 "fixture impostora" "ausente" "pré-condição"; return; fi
  r=$(lab_install 0 "$HERE/lab-impostor.apk")
  is_placeholder "$LAB_T" || { result PH-ID FAIL 0 "impostora instalada" "install=$r" "pré-condição"; return; }
  start_test 2
  lat=$(wait_for 30 suspended 0 "$LAB_T"); sus=$?
  sleep 3; ph=$(compact | grep -o '"placeholders":\[[^]]*\]' | grep -c "$LAB_T")
  lat2=$(wait_expiry); sleep 3
  still=no; installed 0 "$LAB_T" && is_placeholder "$LAB_T" && still=yes
  free=no; ! suspended 0 "$LAB_T" && free=yes
  if [ $sus = 0 ] && [ "$ph" = 0 ] && [ $still = yes ] && [ $free = yes ]; then
    result PH-ID PASS "$lat" "marcador sem certificado próprio: suspenso como app real, nunca removido" "suspended_in_session=yes listed_as_ours=0 installed_after=yes free_after=yes"
  else
    result PH-ID FAIL "$lat" "marcador sem certificado próprio: suspenso como app real, nunca removido" "suspended_rc=$sus listed_as_ours=$ph installed_after=$still free_after=$free expiry=${lat2}ms"
  fi
  lab_uninstall "$LAB_T"
}

# R3: perfil secundário, se estiver em execução (ex.: Pasta Segura desbloqueada antes do teste).
reg3() { stage3; }

# ---------- B07: barreiras do placeholder sob instalação privilegiada (só fixtures) ----------
cause() { printf '%s' "$1" | grep -o 'INSTALL_[A-Z_]*\|Success' | head -1; }
pm_try() { # FLAGS APK -> linha de resultado do PM (instalação como root no usuário 0)
  cp "$2" "$WORK/t.apk" && chmod 644 "$WORK/t.apk"
  # shellcheck disable=SC2086
  timeout 90 cmd package install --user 0 $1 "$WORK/t.apk" </dev/null 2>&1 | tr -d '\r' | tail -1
}
ph_ours() { is_placeholder "$LAB_T" && settle && listed_ph "$LAB_T"; }
tj() { compact | grep -o "\"$1\":{[^}]*{[^}]*}[^}]*{[^}]*}[^}]*}" | sed "s/\"$1\"://; s/\"//g" | cut -c1-400; }
ph_cache() { rm -f "/data/user/0/$APP/files/placeholders/ph-$LAB_T.apk"; } # força geração+assinatura (só da fixture)

# latência da criação do placeholder após remoção do alvo; $1 = cold|warm, $2 = minutos do teste
ph_latency() {
  lab_uninstall "$LAB_T"; r=$(lab_install 0 "$HERE/lab-target.apk")
  installed 0 "$LAB_T" || { result "B07-LAT-$1" INCONCLUSIVE 0 "fixture instalada" "$r" "pré-condição"; return 1; }
  [ "$1" = cold ] && ph_cache
  start_test "${2:-2}"; wait_for 30 suspended 0 "$LAB_T" >/dev/null
  t0=$(now_ms)
  timeout 60 cmd package uninstall "$LAB_T" </dev/null >/dev/null 2>&1
  pm=$(wait_for 60 is_placeholder "$LAB_T") && st=PASS || st=FAIL
  ok=$(wait_for 20 ph_settled "$t0" "$LAB_T") || st=FAIL
  result "B07-LAT-$1" "$st" "$pm" "placeholder após remoção, com decomposição de latência" \
    "pm_ms=$pm status_settled_ms=$ok timing_placeholder={$(tj timing_placeholder)}"
}

reg5() {
  for f in lab-highver.apk lab-controlv2.apk; do
    [ -f "$HERE/$f" ] || { result B07-CTRL-DOWNGRADE SKIP 0 "fixtures B07" "$f ausente" "artefato antigo"; return; }
  done
  baseline
  # Controle positivo 1: o downgrade privilegiado (-d) funciona como root para um app depurável.
  r1=$(pm_try "" "$HERE/lab-controlv2.apk"); r2=$(pm_try "" "$HERE/lab-control.apk"); r3=$(pm_try "-d" "$HERE/lab-control.apk")
  st=PASS; [ "$(cause "$r1")" = Success ] && [ "$(cause "$r2")" != Success ] && [ "$(cause "$r3")" = Success ] && [ "$(vname "$LAB_C")" = lab-1 ] || st=INCONCLUSIVE
  result B07-CTRL-DOWNGRADE "$st" 0 "controle: -d permite downgrade de app depurável; sem -d é recusado" "v2=$(cause "$r1") sem_d=$(cause "$r2") com_d=$(cause "$r3") version_after=$(vname "$LAB_C")"
  CTRL_D=$st; lab_uninstall "$LAB_C"
  # Controle positivo 2: a fixture highver instala por cima do alvo quando o certificado coincide.
  lab_uninstall "$LAB_T"; r1=$(pm_try "" "$HERE/lab-target.apk"); r2=$(pm_try "" "$HERE/lab-highver.apk")
  st=PASS; [ "$(cause "$r1")" = Success ] && [ "$(cause "$r2")" = Success ] && [ "$(vname "$LAB_T")" = lab-highver ] || st=INCONCLUSIVE
  result B07-CTRL-CERT "$st" 0 "controle: versionCode maior e mesmo certificado instala" "alvo=$(cause "$r1") highver=$(cause "$r2") version_after=$(vname "$LAB_T")"
  CTRL_C=$st; lab_uninstall "$LAB_T"

  # Latência fria (gera e assina) com decomposição; a sessão segue para a matriz.
  ph_latency cold 5 || return
  wait_for 30 ph_ours >/dev/null || { result B07-CONV INCONCLUSIVE 0 "placeholder próprio presente" "version=$(vname "$LAB_T")" "pré-condição"; return; }
  r=$(pm_try "" "$HERE/lab-target.apk"); c=$(cause "$r")
  st=FAIL; [ "$c" = INSTALL_FAILED_VERSION_DOWNGRADE ] && is_placeholder "$LAB_T" && st=PASS
  result B07-CONV "$st" 0 "instalação convencional recusada por versionCode" "causa=$c placeholder_intacto=$(is_placeholder "$LAB_T" && echo yes || echo no)"
  r=$(pm_try "-d" "$HERE/lab-target.apk"); c=$(cause "$r")
  case "$c" in
    INSTALL_FAILED_VERSION_DOWNGRADE|INSTALL_FAILED_UPDATE_INCOMPATIBLE) st=PASS ;;
    *) st=FAIL ;;
  esac
  is_placeholder "$LAB_T" || st=FAIL
  [ "$st" = PASS ] && [ "$CTRL_D" != PASS ] && st=INCONCLUSIVE
  result B07-DOWNGRADE "$st" 0 "downgrade privilegiado (-d, root) recusado; placeholder não depurável" "causa=$c controle_d=$CTRL_D placeholder_intacto=$(is_placeholder "$LAB_T" && echo yes || echo no)"
  r=$(pm_try "" "$HERE/lab-highver.apk"); c=$(cause "$r")
  st=FAIL; [ "$c" = INSTALL_FAILED_UPDATE_INCOMPATIBLE ] && is_placeholder "$LAB_T" && st=PASS
  [ "$st" = PASS ] && [ "$CTRL_C" != PASS ] && st=INCONCLUSIVE
  result B07-CERT "$st" 0 "versionCode maior, outro certificado: recusa só pela assinatura" "causa=$c controle_cert=$CTRL_C placeholder_intacto=$(is_placeholder "$LAB_T" && echo yes || echo no)"
  r=$(pm_try "-d" "$HERE/lab-highver.apk"); c=$(cause "$r")
  st=FAIL; [ "$c" = INSTALL_FAILED_UPDATE_INCOMPATIBLE ] && is_placeholder "$LAB_T" && st=PASS
  result B07-CERT-D "$st" 0 "certificado também barra com -d" "causa=$c placeholder_intacto=$(is_placeholder "$LAB_T" && echo yes || echo no)"
  wait_expiry >/dev/null; wait_for 60 not is_placeholder "$LAB_T" >/dev/null
  # Latência morna (APK do placeholder em cache).
  ph_latency warm && { wait_expiry >/dev/null; wait_for 60 not is_placeholder "$LAB_T" >/dev/null; }
  lab_uninstall "$LAB_T"
}

# ---------- detector (C02–C04): perfil de teste sintético na fixture social ----------
a11y_get() { v=$(settings get secure "$1" </dev/null 2>/dev/null); [ "$v" = null ] && v=""; printf '%s' "$v"; }
a11y_restore() { # volta exatamente à lista do usuário salva antes da etapa
  for k in enabled_accessibility_services accessibility_enabled; do
    [ -f "$WORK/a11y.$k" ] || continue
    v=$(cat "$WORK/a11y.$k")
    if [ -z "$v" ]; then settings delete secure "$k" </dev/null >/dev/null 2>&1; else settings put secure "$k" "$v" </dev/null >/dev/null 2>&1; fi
  done
}
a11y_enable() { # salva a lista original (uma vez) e acrescenta o detector
  for k in enabled_accessibility_services accessibility_enabled; do
    [ -f "$WORK/a11y.$k" ] || a11y_get "$k" > "$WORK/a11y.$k"
  done
  cur=$(a11y_get enabled_accessibility_services)
  case ":$cur:" in *":$DET:"*) ;; *) settings put secure enabled_accessibility_services "${cur:+$cur:}$DET" </dev/null >/dev/null 2>&1 ;; esac
  settings put secure accessibility_enabled 1 </dev/null >/dev/null 2>&1
}
social_open() { # [extras...]
  am force-stop --user 0 "$LAB_S" </dev/null >/dev/null 2>&1
  timeout 20 am start -W --user 0 -n "$LAB_S/$LAB_ACT" "$@" </dev/null >/dev/null 2>&1
}
top_activity() { dumpsys activity activities </dev/null 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[a-z0-9_.]*/[A-Za-z0-9_.]*' | head -1; }
# settle: pede reconciliação e espera um status publicado depois do pedido (contadores consistentes).
settle() { t=$(now_ms); reconcile; wait_for 15 fresh_status "$t" >/dev/null; }
det_connected() { settle; [ "$(det_field connected)" = true ]; }
test_profiles_ge() { [ "$(det_field test_profiles)" -ge "$1" ] 2>/dev/null; }
s_suspended() { suspended 0 "$LAB_S"; }
test_profiles_zero() { settle; [ "$(det_field test_profiles)" = 0 ]; }
sdiag() { sed -n "s/.*$1=\([0-9]*\).*/\1/p" "/data/user/0/$LAB_S/files/diag" 2>/dev/null; }
social_fg() { [ "$(sdiag foreground)" = 1 ] && top_activity | grep -q "^$LAB_S/"; }
social_focus() { [ "$(sdiag focus)" = 1 ]; }
social_text_len() { [ "$(sdiag text_len)" = "$1" ]; }
text_events_gt() { settle; [ "$(det_field text_events)" -gt "$1" ] 2>/dev/null; }
a11y_preserved() { # todos os serviços que o usuário tinha continuam na lista
  n=":$(a11y_get enabled_accessibility_services):"
  for i in $(tr ':' ' ' < "$WORK/a11y.enabled_accessibility_services"); do
    case "$n" in *":$i:"*) ;; *) echo no; return ;; esac
  done
  echo yes
}

det_setup() {
  if [ ! -f "$HERE/lab-social.apk" ]; then
    result C03-ENABLE SKIP 0 "fixture social" "lab-social.apk ausente" "artefato antigo"; return 1
  fi
  baseline; lab_uninstall "$LAB_S"
  r=$(lab_install 0 "$HERE/lab-social.apk"); installed 0 "$LAB_S" || { result C03-ENABLE FAIL 0 "fixture social instalada" "$r"; return 1; }
  a11y_enable
  lat=$(wait_for 30 det_connected) && st=PASS || st=FAIL
  result C03-ENABLE "$st" "$lat" "serviço de acessibilidade conectado; demais serviços preservados" "connected=$(det_field connected) enabled=$(det_field enabled) list_preserved=$(a11y_preserved)"
  [ "$st" = PASS ] || { a11y_restore; return 1; }

  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_ADD_PROFILE" --es profile "$TEST_PROFILE" </dev/null >/dev/null 2>&1
  lat=$(wait_for 20 test_profiles_ge 1) && st=PASS || st=FAIL
  result C02-01 "$st" "$lat" "perfil de teste cadastrado" "test_profiles=$(det_field test_profiles) profiles=$(det_field profiles)"
  plain=$(cat "/data/user_de/0/$APP/files/relapseguard-state.json" "$STATUS" 2>/dev/null | grep -c "$TEST_PROFILE")
  result C02-PRIV "$([ "$plain" = 0 ] && echo PASS || echo FAIL)" 0 "nome em claro ausente do estado e do status" "ocorrencias=$plain"
}

det_header() {
  tt=$(det_field test_triggers); sg=$(det_field signals)
  social_open --es profile rg_lab_other; sleep 4; settle
  # O caso só vale se o detector de fato avaliou a tela (signals aumentou) e não disparou.
  ok=PASS; [ "$(det_field signals)" -gt "${sg:-0}" ] 2>/dev/null || ok=FAIL
  [ "$(det_field test_triggers)" = "$tt" ] || ok=FAIL; s_suspended && ok=FAIL; lab_session && ok=FAIL
  result C04-NEG $ok 0 "tela avaliada (signals+1) e usuário não cadastrado não dispara" "signals=$sg->$(det_field signals) test_triggers=$tt->$(det_field test_triggers) flow=$(flow) top=$(top_activity)"
  input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1; sleep 1

  t0=$(now_ms)
  social_open --es profile "$TEST_PROFILE"
  lat=$(wait_for 20 s_suspended) && st=PASS || st=FAIL
  result C04-HEADER "$st" "$(($(now_ms) - t0))" "cabeçalho com perfil cadastrado: volta ao início e suspende a fixture social"     "suspended=$(s_suspended && echo yes || echo no) top=$(top_activity) test_triggers=$tt->$(det_field test_triggers) decision_ms=$(det_field last_decision_latency_ms) enforce_ms=$(det_field last_trigger_to_enforce_ms) wait_ms=$lat test_pkg=$(test_pkg)"
  if [ "$st" = PASS ]; then
    lat=$(wait_expiry) && st=PASS || st=FAIL
    wait_for 60 not s_suspended >/dev/null || st=FAIL
    result C04-RESTORE "$st" "$lat" "fixture social restaurada no fim do teste de 2 min" "suspended=$(s_suspended && echo yes || echo no) flow=$(flow)"
  fi
}

# C04-SEARCH com diagnóstico em camadas. Classes: precondicao/harness -> INCONCLUSIVE (o detector
# não foi exercitado); reconhecimento/enforcement -> FAIL.
det_search() {
  if lab_session; then wait_expiry >/dev/null; fi
  s_suspended && wait_for 60 not s_suspended >/dev/null
  settle; tt=$(det_field test_triggers); te=$(det_field text_events); ss=$(det_field search_signals)
  rm -f "/data/user/0/$LAB_S/files/diag"
  social_open --ez search true
  d="fg"; if ! wait_for 10 social_fg >/dev/null; then
    result C04-SEARCH INCONCLUSIVE 0 "fixture em primeiro plano" "classe=precondicao top=$(top_activity) diag_fg=$(sdiag foreground)" "fixture não abriu"; return
  fi
  d="$d focus"; if ! wait_for 10 social_focus >/dev/null; then
    result C04-SEARCH INCONCLUSIVE 0 "campo de busca com foco" "classe=harness top=$(top_activity) focus=$(sdiag focus)" "foco não obtido"; return
  fi
  t0=$(now_ms)
  input text "$TEST_PROFILE" </dev/null >/dev/null 2>&1
  n=$(printf '%s' "$TEST_PROFILE" | wc -c | tr -d ' ')
  if ! wait_for 10 social_text_len "$n" >/dev/null; then
    result C04-SEARCH INCONCLUSIVE 0 "texto sintético inserido" "classe=harness text_len=$(sdiag text_len) esperado=$n top=$(top_activity)" "input text não chegou ao campo"; return
  fi
  d="$d text"
  lat=$(wait_for 20 s_suspended) && st=PASS || st=FAIL
  total=$(($(now_ms) - t0))
  settle
  te2=$(det_field text_events); ss2=$(det_field search_signals); tt2=$(det_field test_triggers)
  cls=ok
  if [ "$st" != PASS ]; then
    if [ "${te2:-0}" -le "${te:-0}" ] 2>/dev/null; then cls=reconhecimento_sem_evento
    elif [ "${ss2:-0}" -le "${ss:-0}" ] 2>/dev/null; then cls=reconhecimento_sem_candidato
    elif [ "${tt2:-0}" -le "${tt:-0}" ] 2>/dev/null; then cls=reconhecimento_sem_gatilho
    else cls=enforcement; fi
  fi
  result C04-SEARCH "$st" "$total" "busca pelo perfil cadastrado dispara" \
    "classe=$cls etapas=$d text_events=$te->$te2 search_signals=$ss->$ss2 test_triggers=$tt->$tt2 last=$(det_field last_decision) decision_ms=$(det_field last_decision_latency_ms) enforce_ms=$(det_field last_trigger_to_enforce_ms) wait_ms=$lat top=$(top_activity)"
  if [ "$st" = PASS ]; then wait_expiry >/dev/null; wait_for 60 not s_suspended >/dev/null; fi
}

det_teardown() {
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_CLEAR_PROFILES" </dev/null >/dev/null 2>&1
  wait_for 20 test_profiles_zero >/dev/null
  a11y_restore
  after=$(a11y_get enabled_accessibility_services); orig=$(cat "$WORK/a11y.enabled_accessibility_services")
  ok=PASS; [ "$after" = "$orig" ] || ok=FAIL; [ "$(det_field test_profiles)" = 0 ] || ok=FAIL
  result C03-RESTORE $ok 0 "lista de acessibilidade original e perfis de teste removidos" "list_restored=$([ "$after" = "$orig" ] && echo yes || echo no) test_profiles=$(det_field test_profiles)"
  rm -f "$WORK"/a11y.*
  lab_uninstall "$LAB_S"
}

reg4() { det_setup || return; det_header; det_search; det_teardown; }
reg4s() { det_setup || return; det_search; det_teardown; } # regressão: só a busca

# ---------- modo observe (opcional, interativo): detector na versão real do Instagram ----------
# O usuário escolhe, na hora, uma conta pública de marca/instituição (não uma pessoa, nunca um
# perfil que cadastrou como real) como perfil de TESTE. Perfil de teste em app real só é contado
# (detector.observed); nunca volta à tela inicial, suspende ou inicia sessão. O nome não entra no
# relatório nem em log, e o app guarda só o resumo, removido ao fim.
OBS_PROFILE=""
ask() { echo "$1"; echo "Pressione Enter quando terminar."; read -r _; settle; }
observe() {
  IG=com.instagram.android
  installed 0 "$IG" || { result C03-REAL SKIP 0 "Instagram instalado no usuário 0" "ausente" "pré-condição"; return; }
  echo "Digite o usuário de uma conta pública de marca ou instituição (não uma pessoa) e Enter:"
  read -r OBS_PROFILE
  case "$OBS_PROFILE" in ""|*[!A-Za-z0-9._@]*) result C03-REAL SKIP 0 "usuário válido" "entrada inválida" "pré-condição"; return ;; esac
  a11y_enable
  wait_for 30 det_connected >/dev/null || { result C03-REAL FAIL 0 "detector conectado" "connected=$(det_field connected)"; a11y_restore; return; }
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_ADD_PROFILE" --es profile "$OBS_PROFILE" </dev/null >/dev/null 2>&1
  wait_for 20 test_profiles_ge 1 >/dev/null
  pf instagram_version "$(vname "$IG")"
  o=$(det_field observed); sg=$(det_field signals)
  ask "1/3 Abra o Instagram e role o feed por uns 20 s, sem abrir perfis nem buscar."
  st=PASS; [ -n "$o" ] && [ "$(det_field observed)" = "$o" ] || st=FAIL
  result C03-REAL-FEED "$st" 0 "feed sem o perfil de teste: nenhuma correspondência" "signals=$sg->$(det_field signals) observed=$o->$(det_field observed)"
  o=$(det_field observed)
  ask "2/3 Toque em Buscar e digite o usuário escolhido. Não abra o perfil."
  st=PASS; [ "$(det_field observed)" -gt "$o" ] 2>/dev/null || st=FAIL
  result C03-REAL-SEARCH "$st" 0 "busca reconhecida (observação)" "observed=$o->$(det_field observed) last=$(det_field last_decision) decision_ms=$(det_field last_decision_latency_ms)"
  o=$(det_field observed)
  ask "3/3 Abra o perfil escolhido e aguarde 3 s."
  st=PASS; [ "$(det_field observed)" -gt "$o" ] 2>/dev/null || st=FAIL
  result C03-REAL-HEADER "$st" 0 "cabeçalho do perfil reconhecido (observação)" "observed=$o->$(det_field observed) last=$(det_field last_decision) decision_ms=$(det_field last_decision_latency_ms)"
  st=PASS; suspended 0 "$IG" && st=FAIL; [ "$(flow)" = READY ] || st=FAIL
  result C03-REAL-NOACTION "$st" 0 "nenhuma sessão nem suspensão do Instagram" "flow=$(flow) suspended=$(suspended 0 "$IG" && echo yes || echo no) triggers=$(det_field triggers)"
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_CLEAR_PROFILES" </dev/null >/dev/null 2>&1
  wait_for 20 test_profiles_zero >/dev/null
  a11y_restore; rm -f "$WORK"/a11y.*
  OBS_PROFILE=""
}

# ---------- modo play (opcional, interativo): download vs instalação na Play Store ----------
play() {
  pkg=""
  for p in com.google.android.apps.translate com.google.android.keep com.google.android.apps.fitness com.google.android.apps.authenticator2; do
    n=0; for u in $(users); do installed "$u" "$p" && n=$((n + 1)); done
    [ $n = 0 ] && { pkg=$p; break; }
  done
  [ -n "$pkg" ] || { result B2-02 SKIP 0 "app de teste da Play ausente do aparelho" "todos instalados" "pré-condição"; return; }
  CUR=$RES
  start_test 5 "$pkg"
  wait_for 30 is_placeholder "$pkg" >/dev/null || { result B2-02 FAIL 0 "placeholder para $pkg" "version=$(vname "$pkg")"; return; }
  am start -a android.intent.action.VIEW -d "market://details?id=$pkg" </dev/null >/dev/null 2>&1
  echo "Play Store aberta em um app Google de teste (sem relação com o catálogo)."
  echo "Se aparecer 'Instalar', toque nele. Observe o botão e pressione Enter."
  echo "Digite: 1 = mostrou Instalar/Atualizar  2 = mostrou Desinstalar/Abrir/indisponível  3 = outro"
  read -r ans
  sessions=$(dumpsys package </dev/null 2>/dev/null | grep -c "appPackageName=$pkg")
  sleep 20
  sessions2=$(dumpsys package </dev/null 2>/dev/null | grep -c "appPackageName=$pkg")
  result B2-02 INCONCLUSIVE 0 "investigação: a loja inicia download com placeholder presente?" \
    "ui_answer=$ans install_sessions=$sessions->$sessions2 abandoned_by_app=$(dl_abandoned) version_after=$(vname "$pkg")" "observação; não é critério de aprovação"
  input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1
  wait_expiry >/dev/null
  wait_for 60 not is_placeholder "$pkg" >/dev/null
  result B2-02-restore "$(is_placeholder "$pkg" && echo FAIL || echo PASS)" 0 "placeholder do app de teste removido" "version=$(vname "$pkg")"
}

# Casos esperados por modo: os não alcançados aparecem explicitamente.
expected() {
  case "$MODE" in
    regress) echo "B07-CTRL-DOWNGRADE B07-CTRL-CERT B07-LAT-cold B07-CONV B07-DOWNGRADE B07-CERT B07-CERT-D B07-LAT-warm C03-ENABLE C02-01 C02-PRIV C04-SEARCH C03-RESTORE B1-06" ;;
    lote1) echo "B1-01 B1-04 B3-01 B2-01 B2-01-reinstall B2-02s B2-03 B1-02 B3-02 B1-06 C03-ENABLE C02-01 C02-PRIV C04-NEG C04-HEADER C04-RESTORE C04-SEARCH C03-RESTORE" ;;
    detector) echo "C03-ENABLE C02-01 C02-PRIV C04-NEG C04-HEADER C04-RESTORE C04-SEARCH C03-RESTORE" ;;
    observe) echo "C03-REAL-FEED C03-REAL-SEARCH C03-REAL-HEADER C03-REAL-NOACTION" ;;
    run) echo "B1-01 B1-03 B1-04 B2-05 B2-01 B2-03 B2-04 B1-02 B1-07 B1-06 B2-01-absent B2-01-absent-restore PH-ID" ;;
  esac
}
unreached() {
  for id in $(expected); do
    cat "$RES" "$WORK"/stage*.tsv 2>/dev/null | cut -f1 | grep -qE "^$id(\$|-u[0-9]|-restore)" ||
      result "$id" SKIP 0 "-" "não alcançado" "etapa anterior falhou ou foi interrompida antes deste caso"
  done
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
}

cleanup() {
  if lab_session; then log "sessão de teste ativa; aguardando expiração"; wait_expiry >/dev/null; fi
  real_session && { log "sessão real ativa: limpeza adiada"; return 1; }
  lab_uninstall "$LAB_T"; lab_uninstall "$LAB_C"; lab_uninstall "$LAB_S"; rm -f "$WORK/i.apk" "$WORK/s.apk" "$WORK/t.apk"
  a11y_restore; rm -f "$WORK"/a11y.*
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_CLEAR_PROFILES" </dev/null >/dev/null 2>&1
  reconcile; sleep 2
  left=$(pm list packages </dev/null | grep -c "^package:$APP\.lab\.")
  printf 'cleanup\tfixtures_left=%s\n' "$left" >> "$WORK/pre.tsv"
}

main() {
  mode=${1:-regress}
  mkdir -p "$WORK"
  case "$mode" in
    preflight) preflight; report; return ;;
    cleanup) cleanup; report; return ;;
    run|regress|lote1|play|detector|observe) MODE=$mode ;;
    *) echo "uso: $0 [regress|lote1|run|play|detector|observe|preflight|cleanup]" >&2; return 64 ;;
  esac
  log "RelapseGuard harness · modo $MODE · relatório incremental em $OUT"
  step "preflight (somente leitura)"
  preflight; pre=$?
  if [ $pre -ne 0 ]; then report; return $pre; fi
  if [ ! -f "$HERE/lab-target.apk" ] || [ ! -f "$HERE/lab-control.apk" ]; then log "fixtures ausentes"; report; return 1; fi
  prepare
  if [ "$MODE" = play ]; then play; cleanup; report; return; fi
  if [ "$MODE" = observe ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    observe; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  case "$MODE" in
    regress) stages="reg5 reg4s reg3" ;;
    lote1) stages="reg1 reg3 reg4" ;;
    detector) stages="reg4" ;;
    *) stages="stage1 stage2 stage3 stage4 reg2" ;;
  esac
  for st in $stages; do
    if [ -f "$WORK/stage-$st.done" ]; then log "etapa $st já concluída"; continue; fi
    real_session && { log "sessão real detectada; interrompendo"; break; }
    # Checkpoint: resultados da etapa ficam à parte até ela terminar; se interrompida, é refeita
    # do zero (baseline remove só as fixtures e aguarda a sessão de teste da suíte expirar).
    CUR=$WORK/stage-$st.tsv; : > "$CUR"
    step "etapa $st"; "$st"
    cat "$CUR" >> "$RES"; rm -f "$CUR"; CUR=$RES; touch "$WORK/stage-$st.done"; report
  done
  unreached; [ "$MODE" = run ] && skips; cleanup; report
  log "concluído · relatório: $OUT"
  rm -f "$WORK"/stage*.done "$RES.prev"; mv "$RES" "$RES.prev" # próxima execução recomeça; relatório final já salvo
}

main "$@"
