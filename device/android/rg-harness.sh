#!/system/bin/sh
# RelapseGuard — harness de validação física (B1.1/B2/B3). Executa no próprio aparelho, como root.
#
# Uso (Termux):  su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh [modo]"
#   regress    (padrão) só as pendências após o Lote 1: matriz privilegiada do placeholder (B07)
#              com controles positivos, latência fria/morna decomposta, busca do detector com
#              diagnóstico (C04-SEARCH) e perfil secundário (B1-06).
#   b07cap     curto: só a captura dos resultados B07 (controles positivos + matriz; sessão de
#              teste de 5 min só da fixture alvo). Sem latência fria/morna.
#   phcost     curto: custo da instalação pelo PM (--user 0 vs all; fixture e placeholder em cache),
#              sem sessão; lê sem alterar as configurações do verificador de pacotes.
#   searchopen curto: só a abertura da fixture de busca (am start, ciclo de vida, foco), sem detector.
#   search     searchopen + C04-SEARCH (detector com perfil sintético na fixture).
#   lote1      a regressão do Lote 1 (B2-01, B2-02s, B2-03, B1-04, B3, detector completo).
#   detector   só o detector (C02–C04).
#   observe    opcional, 4 interações: detector na versão real do Instagram com um perfil de
#              teste público (só contagem + diagnóstico estrutural; nenhuma ação, sessão ou suspensão).
#   igdiag     diagnóstico agrupado C02–C07 + B13: testes automatizados de lifecycle B13 (sintético)
#              seguidos pelo modo observe no Instagram real, em um único relatório JSON.
#   m1pend     curto (~4 min): pendências funcionais M1 — B04 (perfil secundário 150 em execução) e
#              B09 (commit de sessão PackageInstaller sem --pkg contra placeholder).
#   m1m2close  consolidado (protocolo 8, ~6-8 min): B09-SPLIT-COMMIT (multi-APK base+split),
#              B04-U150-INSTALL (Pasta Segura/usuário 150), B11-WEB-QUIC (regras rg_web + fallback
#              seletivo UDP 443 por UID de navegador) e B13-STORAGE-BAK (backup de estado + essenciais).
#   localclose curto (protocolo 9, ~3-4 min): fecha exclusivamente as pendências locais restantes sem
#              repetir B09-SPLIT nem Instagram — B04-U150-INSTALL (Pasta Segura destravada),
#              B11-WEB-QUIC + B11-WEB-QUIC-RESTORE (restauração seletiva preservando DATING),
#              A03-CLOCK-BOOTID (boot_id do kernel + saúde temporal) e B13-STORAGE-BAK.
#   b14a10     não-destrutivo (protocolo 10, ~3 min): valida B14 (GuardAdminReceiver sem Device Owner,
#              coexistência com Pasta Segura/essenciais), A10 (cofre AEAD em /data/adb/relapseguard-vault
#              com permissões 0700/0600, vault_ok=true e simulação isolada) e B11-WEB-QUIC-RESTORE.
#   b14pm      curto e não-destrutivo (protocolo 11, ~30 s): prova completa do bloqueio nativo
#              blockUninstall do PackageManagerService na fixture lab.target (set true -> recusa
#              DELETE_FAILED_OWNER_BLOCKED -> set false -> uninstall Success) + B14-SELF-PROTECTED.
#   b14a10close curto e não-destrutivo (protocolo 15, ~45 s): valida o serviço após reinício manual e
#              retorno do root (B13-BOOT-SERVICE, lido antes de qualquer reconciliação do harness; não
#              abrir o app antes), persistência (B14-REBOOT-PERSIST) e restauração autenticada a frio do cofre AEAD sem
#              desinstalar o app principal (A10-VAULT-COLD-RESTORE, com cópia de segurança). Exige que os
#              perfis continuem reconhecidos depois da restauração, não só presentes.
#   a11ygate   curto (protocolo 14, ~1 min, tela desbloqueada): acessibilidade sob demanda na fixture
#              social (liga ao abrir, desliga ao sair) e religação após desligamento externo.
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
PARSER=unchecked
TEST_DOMAIN=example.org
CONTROL_DOMAIN=example.com
MODE=regress
ACT_TEST=$APP.harness.START_TEST
ACT_REC=$APP.harness.RECONCILE
ACT_ADD_PROFILE=$APP.harness.ADD_TEST_PROFILE
ACT_CLEAR_PROFILES=$APP.harness.CLEAR_TEST_PROFILES
ACT_HOLD=$APP.harness.HOLD_DETECTOR

log() { echo "[rg $(awk '{printf "%d", $1}' /proc/uptime)s] $*" >&2; }
step() { STEP=$((STEP + 1)); log "($STEP) $*"; }
STEP=0
now_ms() { awk '{printf "%d", $1 * 1000}' /proc/uptime; }
clean() { printf '%s' "$1" | tr -d '"\\\t' | tr '\n' ' ' | cut -c1-300; }
# jstr: stdin -> literal JSON string, sem truncar (escapa \\, ", controles; linhas unidas por \n).
# Só awk POSIX (one-true-awk do Android): sem gsub com barras na substituição.
jstr() {
  awk 'BEGIN { ORS = ""; for (i = 1; i < 32; i++) ctl[sprintf("%c", i)] = sprintf("\\u%04x", i); printf "\"" }
    { if (NR > 1) printf "\\n"
      n = length($0)
      for (j = 1; j <= n; j++) {
        c = substr($0, j, 1)
        if (c == "\\") printf "\\\\"; else if (c == "\"") printf "\\\""; else if (c in ctl) printf "%s", ctl[c]; else printf "%s", c
      } }
    END { printf "\"" }'
}
jq1() { printf '%s' "$1" | jstr; } # valor curto -> literal JSON

# result ID STATUS LATENCY_MS EXPECTED OBSERVED [REASON] [METRICS]
# METRICS: objeto JSON em uma linha (sem truncamento), copiado como campo estruturado "metrics".
result() {
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$(clean "$4")" "$(clean "$5")" "$(clean "${6:-}")" "$(printf '%s' "${7:-}" | tr -d '\t\n\r')" >> "$CUR"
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
# Durações aceitas pelo HarnessReceiver (ALLOWED_MINUTES); o CI confere que as listas coincidem.
TEST_MINUTES="2 5 15"
start_test() { # MINUTOS [PACOTE] [DOMÍNIO]; status 64 se a duração não for aceita pelo receptor
  case " $TEST_MINUTES " in *" $1 "*) ;; *) log "duração de teste $1 min não aceita pelo receptor ($TEST_MINUTES)"; return 64 ;; esac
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
lab_session_on() { lab_session && [ "$(test_pkg)" = "$1" ]; } # sessão da suíte no pacote sintético dado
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
HARNESS_PROTOCOL=15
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
  PARSER=$(pm_selftest); pf pm_parser "$PARSER"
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
# Cada tentativa guarda stdout, stderr e código de saída separados em $WORK/ev (íntegros) e é
# classificada sem depender da última linha nem de alternância BRE (\| não existe no regex do
# bionic usado pelo toybox):
#   success      stdout tem a linha "Success", nenhum INSTALL_* e código 0
#   rejected     algum INSTALL_* em stdout/stderr e nenhuma linha "Success" (código = INSTALL_*)
#   timeout      timeout(1) encerrou o PM (124; 137/143 se morto por sinal)
#   conflict     "Success" junto de INSTALL_*, ou "Success" com código != 0
#   no_evidence  nada disso (saída vazia ou sem marcador)
# Só success/rejected são evidência; o resto torna o caso INCONCLUSIVE.
pm_classify() { # RC STDOUT STDERR -> PM_CLASS, PM_CODE
  PM_CODE=$(cat "$2" "$3" 2>/dev/null | tr -d '\r' | grep -E -o 'INSTALL_[A-Z_]+' | sort -u | tr '\n' '+' | sed 's/+$//')
  ok=no; tr -d '\r' < "$2" 2>/dev/null | grep -E -q '^[[:space:]]*Success[[:space:]]*$' && ok=yes
  case "$1" in
    124|137|143) PM_CLASS=timeout ;;
    *) if [ "$ok" = yes ] && [ -z "$PM_CODE" ] && [ "$1" = 0 ]; then PM_CLASS=success; PM_CODE=Success
       elif [ "$ok" = no ] && [ -n "$PM_CODE" ]; then PM_CLASS=rejected
       elif [ "$ok" = yes ]; then PM_CLASS=conflict
       else PM_CLASS=no_evidence; fi ;;
  esac
}
# Autoteste do classificador com saídas sintéticas no próprio toybox do aparelho (preflight).
pm_selftest() {
  d=$WORK/selftest; mkdir -p "$d"; : > "$d/e"; bad=""
  # shellcheck disable=SC2059 # casos sintéticos com \n e \r
  chk() { printf "$2" > "$d/o"; pm_classify "$1" "$d/o" "$d/e"; [ "$PM_CLASS:$PM_CODE" = "$3" ] || bad="$bad $3"; }
  chk 0 'Success\n' success:Success
  chk 0 'Performing Streamed Install\r\nSuccess\r\n' success:Success
  chk 1 'Failure [INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected]\n' rejected:INSTALL_FAILED_VERSION_DOWNGRADE
  chk 1 'Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match]\nextra\n' rejected:INSTALL_FAILED_UPDATE_INCOMPATIBLE
  chk 0 '' no_evidence:
  chk 124 '' timeout:
  chk 0 'Success\nINSTALL_FAILED_X\n' conflict:INSTALL_FAILED_X
  rm -rf "$d"
  [ -z "$bad" ] && echo ok || echo "falhou:$bad"
}
# pm_try LABEL FLAGS APK -> PM_RC PM_MS PM_CLASS PM_CODE PM_J (instalação como root no usuário 0)
pm_try() {
  mkdir -p "$WORK/ev"; o=$WORK/ev/pm-$1.out; e=$WORK/ev/pm-$1.err
  cp "$3" "$WORK/t.apk" && chmod 644 "$WORK/t.apk"
  t=$(now_ms)
  # shellcheck disable=SC2086
  timeout 90 cmd package install --user 0 $2 "$WORK/t.apk" </dev/null >"$o" 2>"$e"; PM_RC=$?
  PM_MS=$(($(now_ms) - t))
  pm_classify "$PM_RC" "$o" "$e"
  PM_J="{\"label\":$(jq1 "$1"),\"flags\":$(jq1 "$2"),\"rc\":$PM_RC,\"ms\":$PM_MS,\"class\":\"$PM_CLASS\",\"code\":$(jq1 "$PM_CODE"),\"stdout\":$(jstr < "$o"),\"stderr\":$(jstr < "$e")}"
}
pm_s() { echo "$PM_CLASS:${PM_CODE:-none}"; } # resumo curto para "observed"
weak() { case "$1" in timeout:*|no_evidence:*|conflict:*) return 0 ;; esac; return 1; }
ph_ours() { is_placeholder "$LAB_T" && settle && listed_ph "$LAB_T"; }
# jobj KEY: valor JSON bruto (objeto balanceado, número, null…) de KEY no status, sem truncar.
jobj() {
  compact | awk -v k="\"$1\":" '{
    i = index($0, k); if (!i) { print "null"; exit }
    s = substr($0, i + length(k))
    if (substr(s, 1, 1) != "{") { v = s; sub(/[,}\]].*/, "", v); print (v == "" ? "null" : v); exit }
    d = 0; q = 0; n = length(s)
    for (j = 1; j <= n; j++) {
      c = substr(s, j, 1)
      if (q) { if (c == "\\") j++; else if (c == "\"") q = 0; continue }
      if (c == "\"") q = 1; else if (c == "{") d++; else if (c == "}") { d--; if (d == 0) { print substr(s, 1, j); exit } }
    }
    print "null" }'
}
jnum() { printf '%s' "$1" | grep -E -o "\"$2\":-?[0-9]+" | head -1 | cut -d: -f2; }
ph_cache() { rm -f "/data/user/0/$APP/files/placeholders/ph-$LAB_T.apk"; } # força geração+assinatura (só da fixture)

# latência da criação do placeholder após remoção do alvo; $1 = cold|warm|cap, $2 = minutos do teste
ph_latency() {
  lab_uninstall "$LAB_T"; r=$(lab_install 0 "$HERE/lab-target.apk")
  installed 0 "$LAB_T" || { result "B07-LAT-$1" INCONCLUSIVE 0 "fixture instalada" "$r" "pré-condição"; return 1; }
  [ "$1" = cold ] && ph_cache
  # Pré-condições confirmadas antes de prosseguir; falha registrada na hora, sem outros timeouts.
  pre() { result "B07-LAT-$1" INCONCLUSIVE 0 "sessão de teste ativa na fixture alvo e alvo suspenso" "$2 flow=$(flow) test_package=$(test_pkg) suspended=$(suspended 0 "$LAB_T" && echo yes || echo no)" "pré-condição"; }
  start_test "${2:-2}" || { pre "$1" "start_test=recusado minutos=${2:-2}"; return 1; }
  wait_for 20 lab_session_on "$LAB_T" >/dev/null || { pre "$1" "sessao=nao_iniciada"; return 1; }
  wait_for 30 suspended 0 "$LAB_T" >/dev/null || { pre "$1" "suspensao=ausente"; return 1; }
  t0=$(now_ms)
  timeout 60 cmd package uninstall "$LAB_T" </dev/null >/dev/null 2>&1
  pm=$(wait_for 60 is_placeholder "$LAB_T") && st=PASS || st=FAIL
  ok=$(wait_for 20 ph_settled "$t0" "$LAB_T") || st=FAIL
  tp=$(jobj timing_placeholder)
  result "B07-LAT-$1" "$st" "$pm" "placeholder após remoção, com decomposição de latência" \
    "pm_ms=$pm status_settled_ms=$ok total_ms=$(jnum "$tp" total_ms) ph_install_ms=$(jnum "$tp" ph_install)" "" \
    "{\"pm_ms\":${pm:-null},\"status_settled_ms\":${ok:-null},\"timing_placeholder\":$tp}"
}

# Controles positivos: provam que o PM e o parser produzem evidência nesta build do Android.
# PASS só com códigos explícitos esperados; evidência fraca -> INCONCLUSIVE; contrária -> FAIL.
b07_controls() {
  for f in lab-highver.apk lab-controlv2.apk; do
    [ -f "$HERE/$f" ] || { result B07-CTRL-DOWNGRADE SKIP 0 "fixtures B07" "$f ausente" "artefato antigo"; return 1; }
  done
  baseline; lab_uninstall "$LAB_C"
  # 1: o downgrade privilegiado (-d) funciona como root para um app depurável; sem -d é recusado.
  pm_try ctrl-v2 "" "$HERE/lab-controlv2.apk"; a=$(pm_s); ja=$PM_J
  pm_try ctrl-sem-d "" "$HERE/lab-control.apk"; b=$(pm_s); jb=$PM_J
  pm_try ctrl-com-d "-d" "$HERE/lab-control.apk"; c=$(pm_s); jc=$PM_J
  v=$(vname "$LAB_C")
  if [ "$a" = success:Success ] && [ "$b" = rejected:INSTALL_FAILED_VERSION_DOWNGRADE ] && [ "$c" = success:Success ] && [ "$v" = lab-1 ]; then st=PASS
  elif weak "$a" || weak "$b" || weak "$c"; then st=INCONCLUSIVE
  else st=FAIL; fi
  result B07-CTRL-DOWNGRADE "$st" 0 "controle: v2=success, sem -d=rejected:INSTALL_FAILED_VERSION_DOWNGRADE, com -d=success, versão final lab-1" \
    "v2=$a sem_d=$b com_d=$c version_after=$v" "$([ "$st" = PASS ] || echo 'evidência insuficiente ou premissa não confirmada')" \
    "{\"attempts\":[$ja,$jb,$jc],\"version_after\":$(jq1 "$v")}"
  CTRL_D=$st; lab_uninstall "$LAB_C"
  # 2: a fixture highver instala por cima do alvo quando o certificado coincide.
  lab_uninstall "$LAB_T"
  pm_try ctrl-alvo "" "$HERE/lab-target.apk"; a=$(pm_s); ja=$PM_J
  pm_try ctrl-highver "" "$HERE/lab-highver.apk"; b=$(pm_s); jb=$PM_J
  v=$(vname "$LAB_T")
  if [ "$a" = success:Success ] && [ "$b" = success:Success ] && [ "$v" = lab-highver ]; then st=PASS
  elif weak "$a" || weak "$b"; then st=INCONCLUSIVE
  else st=FAIL; fi
  result B07-CTRL-CERT "$st" 0 "controle: alvo=success, highver (mesmo certificado)=success, versão final lab-highver" \
    "alvo=$a highver=$b version_after=$v" "$([ "$st" = PASS ] || echo 'evidência insuficiente ou premissa não confirmada')" \
    "{\"attempts\":[$ja,$jb],\"version_after\":$(jq1 "$v")}"
  CTRL_C=$st; lab_uninstall "$LAB_T"
}

# b07_case ID CTRL "EXPECTED_CODES" DESCRIÇÃO (usa a última pm_try)
#   placeholder substituído por versão de fixture        -> FAIL
#   rejected com código esperado e placeholder intacto    -> PASS (INCONCLUSIVE se o controle não passou)
#   rejected com outro código / success contraditório     -> INCONCLUSIVE (barreira mantida por outro motivo)
#   timeout / no_evidence / conflict                     -> INCONCLUSIVE
b07_case() {
  v=$(vname "$LAB_T"); s=$(pm_s); cls=""
  case "$v" in
    "$PH_MARK") intact=yes ;;
    lab-*) intact=no ;;
    *) intact=unknown ;;
  esac
  if [ "$intact" = no ]; then st=FAIL; cls=substituido
  elif [ "$intact" = unknown ]; then st=INCONCLUSIVE; cls=placeholder_ausente
  elif [ "$PM_CLASS" = rejected ]; then
    st=INCONCLUSIVE; cls=rejeicao_inesperada
    for x in $3; do [ "$PM_CODE" = "$x" ] && { st=PASS; cls=ok; }; done
  elif [ "$PM_CLASS" = success ]; then st=INCONCLUSIVE; cls=contradicao_success_sem_troca
  else st=INCONCLUSIVE; cls=$PM_CLASS; fi
  if [ "$st" = PASS ] && [ "$2" != PASS ]; then st=INCONCLUSIVE; cls=controle_$2; fi
  [ "$PARSER" = ok ] || { [ "$st" = PASS ] && st=INCONCLUSIVE; cls="$cls parser=$PARSER"; }
  result "$1" "$st" "$PM_MS" "$4 (esperado: rejected:$(echo "$3" | tr ' ' '|'))" \
    "pm=$s rc=$PM_RC placeholder_intacto=$intact version_after=$v controle=$2" "classe=$cls" \
    "{\"attempt\":$PM_J,\"version_after\":$(jq1 "$v"),\"placeholder_intact\":\"$intact\",\"control\":\"$2\",\"class\":$(jq1 "$cls")}"
}
b07_matrix() {
  wait_for 30 ph_ours >/dev/null || { result B07-CONV INCONCLUSIVE 0 "placeholder próprio presente" "version=$(vname "$LAB_T")" "pré-condição"; return 1; }
  pm_try conv "" "$HERE/lab-target.apk"
  b07_case B07-CONV PASS "INSTALL_FAILED_VERSION_DOWNGRADE" "instalação convencional recusada por versionCode"
  pm_try downgrade "-d" "$HERE/lab-target.apk"
  b07_case B07-DOWNGRADE "$CTRL_D" "INSTALL_FAILED_VERSION_DOWNGRADE INSTALL_FAILED_UPDATE_INCOMPATIBLE" "downgrade privilegiado (-d, root) recusado; placeholder não depurável"
  pm_try cert "" "$HERE/lab-highver.apk"
  b07_case B07-CERT "$CTRL_C" "INSTALL_FAILED_UPDATE_INCOMPATIBLE" "versionCode maior, outro certificado: recusa pela assinatura"
  pm_try cert-d "-d" "$HERE/lab-highver.apk"
  b07_case B07-CERT-D "$CTRL_C" "INSTALL_FAILED_UPDATE_INCOMPATIBLE" "certificado também barra com -d"
}
b07_release() { wait_expiry >/dev/null; wait_for 60 not is_placeholder "$LAB_T" >/dev/null; }

reg5() {
  b07_controls || return
  ph_latency cold 5 || return        # latência fria (gera e assina); a sessão segue para a matriz
  b07_matrix; b07_release
  ph_latency warm && b07_release    # latência morna (APK do placeholder em cache)
  lab_uninstall "$LAB_T"
}
# Modo curto b07cap: só controles + matriz (sessão de teste de 5 min só da fixture), sem latência fria/morna.
reg5cap() {
  b07_controls || return
  ph_latency cap 5 || return
  b07_matrix; b07_release
  lab_uninstall "$LAB_T"
}

# Modo phcost (B03/B07): custo da instalação pelo PM, só com a fixture alvo e sem sessão.
# Compara --user 0 e --user all com o APK da fixture e com o placeholder em cache (se existir),
# lê (sem alterar) as configurações do verificador de pacotes e conta, no logcat, linhas de
# verificação referentes à fixture dentro da janela de cada instalação (só contagem e tempos).
verif_lines() { # DESDE_S ATÉ_S -> "linhas_janela linhas_da_fixture primeira_s ultima_s" (só contagens)
  logcat -d -v monotonic </dev/null 2>/dev/null |
    awk -v a="$1" -v b="$2" -v p="$LAB_T" 'tolower($0) ~ /verif/ && $1+0 >= a && $1+0 <= b {
      n++; if (index($0, p)) { m++; if (!f) f = $1; l = $1 } }
      END { printf "%d %d %s %s", n, m, (f ? f : "null"), (l ? l : "null") }'
}
phcost_one() { # LABEL USERS APK
  lab_uninstall "$LAB_T"; sleep 1
  mkdir -p "$WORK/ev"; o=$WORK/ev/pm-cost-$1.out; e=$WORK/ev/pm-cost-$1.err
  cp "$3" "$WORK/t.apk" && chmod 644 "$WORK/t.apk"
  s0=$(awk '{print $1}' /proc/uptime); t=$(now_ms)
  timeout 90 cmd package install --user "$2" "$WORK/t.apk" </dev/null >"$o" 2>"$e"; rc=$?
  ms=$(($(now_ms) - t)); s1=$(awk '{print $1}' /proc/uptime)
  pm_classify "$rc" "$o" "$e"
  # shellcheck disable=SC2046
  set -- "$1" "$2" "$3" $(verif_lines "$s0" "$s1")
  result "B07-PHCOST-$1" INFO "$ms" "custo da instalação (--user $2)" "ms=$ms pm=$(pm_s) verif_lines=$4/$5" "medição" \
    "{\"label\":$(jq1 "$1"),\"users\":$(jq1 "$2"),\"ms\":$ms,\"rc\":$rc,\"class\":\"$PM_CLASS\",\"code\":$(jq1 "$PM_CODE"),\"verif_lines_window\":$4,\"verif_lines_fixture\":$5,\"verif_first_s\":$6,\"verif_last_s\":$7,\"install_start_s\":$s0,\"stdout\":$(jstr < "$o"),\"stderr\":$(jstr < "$e")}"
  lab_uninstall "$LAB_T"
}
phcost() {
  baseline
  g() { v=$(settings get global "$1" </dev/null 2>/dev/null); jq1 "${v:-null}"; }
  result B07-PHCOST-SETTINGS INFO 0 "configuração do verificador (somente leitura)" "-" "medição" \
    "{\"verifier_verify_adb_installs\":$(g verifier_verify_adb_installs),\"package_verifier_enable\":$(g package_verifier_enable),\"verifier_timeout\":$(g verifier_timeout),\"package_verifier_user_consent\":$(g package_verifier_user_consent),\"users\":$(jq1 "$(users | tr '\n' ' ')")}"
  ph=/data/user/0/$APP/files/placeholders/ph-$LAB_T.apk
  for r in 1 2; do
    phcost_one "fixture-u0-$r" 0 "$HERE/lab-target.apk"
    phcost_one "fixture-all-$r" all "$HERE/lab-target.apk"
    if [ -f "$ph" ]; then
      phcost_one "ph-u0-$r" 0 "$ph"
      phcost_one "ph-all-$r" all "$ph"
    fi
  done
  [ -f "$ph" ] || result B07-PHCOST-PH SKIP 0 "placeholder da fixture em cache" "ausente" "rode b07cap ou regress antes"
  reconcile
}

# ---------- detector (C02–C04): perfil de teste sintético na fixture social ----------
a11y_get() { v=$(settings get secure "$1" </dev/null 2>/dev/null); [ "$v" = null ] && v=""; printf '%s' "$v"; }
# O app só mantém o detector ligado com um app monitorado aberto; o harness pede exceção temporária.
a11y_hold() { am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_HOLD" --ei minutes "$1" </dev/null >/dev/null 2>&1; }
a11y_restore() { # volta exatamente à lista do usuário salva antes da etapa
  [ -f "$WORK/a11y.enabled_accessibility_services" ] && { a11y_hold 0; sleep 2; }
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
  a11y_hold 15; sleep 1
  cur=$(a11y_get enabled_accessibility_services)
  case ":$cur:" in *":$DET:"*) ;; *) settings put secure enabled_accessibility_services "${cur:+$cur:}$DET" </dev/null >/dev/null 2>&1 ;; esac
  settings put secure accessibility_enabled 1 </dev/null >/dev/null 2>&1
}
# social_open LABEL [extras...]: abre a fixture social e guarda a saída íntegra do am start -W.
# -> AM_RC AM_MS AM_STATUS AM_ERR AM_J (stdout, stderr, código, estado da tela antes da abertura)
wakefulness() { dumpsys power </dev/null 2>/dev/null | sed -n 's/.*mWakefulness=\([A-Za-z]*\).*/\1/p' | head -1; }
social_open() {
  lbl=$1; shift
  am force-stop --user 0 "$LAB_S" </dev/null >/dev/null 2>&1
  rm -f "/data/user/0/$LAB_S/files/diag"
  wk=$(wakefulness); woke=no
  # Só acende a tela (KEYCODE_WAKEUP); nunca desbloqueia nem mexe no bloqueio.
  if [ -n "$wk" ] && [ "$wk" != Awake ]; then input keyevent KEYCODE_WAKEUP </dev/null >/dev/null 2>&1; woke=yes; sleep 1; fi
  mkdir -p "$WORK/ev"; o=$WORK/ev/am-$lbl.out; e=$WORK/ev/am-$lbl.err
  t=$(now_ms)
  timeout 20 am start -W --user 0 -n "$LAB_S/$LAB_ACT" "$@" </dev/null >"$o" 2>"$e"; AM_RC=$?
  AM_MS=$(($(now_ms) - t))
  AM_STATUS=$(tr -d '\r' < "$o" | sed -n 's/^Status: //p' | head -1)
  AM_ERR=$(cat "$o" "$e" | tr -d '\r' | grep -E -c '^(Error|Warning|Exception)|Exception:')
  AM_J="{\"rc\":$AM_RC,\"ms\":$AM_MS,\"status\":$(jq1 "$AM_STATUS"),\"error_lines\":$AM_ERR,\"wakefulness_before\":$(jq1 "$wk"),\"woke\":\"$woke\",\"stdout\":$(jstr < "$o"),\"stderr\":$(jstr < "$e")}"
}
# Atividade em foco, por três fontes (o formato do dumpsys muda entre versões); "fonte:pkg/act".
top_activity() {
  a=$(dumpsys activity activities </dev/null 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity|ResumedActivity' | grep -E -o '[a-z0-9_.]+/[A-Za-z0-9_.$]+' | head -1)
  [ -n "$a" ] && { echo "activities:$a"; return; }
  a=$(dumpsys window </dev/null 2>/dev/null | grep -m1 -E 'mCurrentFocus|mFocusedWindow' | grep -E -o '[a-z0-9_.]+/[A-Za-z0-9_.$]+' | head -1)
  [ -n "$a" ] && { echo "window:$a"; return; }
  a=$(dumpsys window </dev/null 2>/dev/null | grep -m1 'mFocusedApp' | grep -E -o '[a-z0-9_.]+/[A-Za-z0-9_.$]+' | head -1)
  [ -n "$a" ] && echo "focused_app:$a"
}
# settle: pede reconciliação e espera um status publicado depois do pedido (contadores consistentes).
settle() { t=$(now_ms); reconcile; wait_for 15 fresh_status "$t" >/dev/null; }
det_connected() { settle; [ "$(det_field connected)" = true ]; }
disconnects_gt() { settle; [ "$(det_field disconnects)" -gt "$1" ] 2>/dev/null; }
test_profiles_ge() { [ "$(det_field test_profiles)" -ge "$1" ] 2>/dev/null; }
s_suspended() { suspended 0 "$LAB_S"; }
test_profiles_zero() { settle; [ "$(det_field test_profiles)" = 0 ]; }
# diag da fixture: "foreground= focus= text_len= created= started= resumed= paused= stopped= window= error=";
# chave isolada por início de linha ou espaço (window/focus não se confundem).
sdiag() { sed -n -E "s/(^|.* )$1=([0-9]+).*/\2/p" "/data/user/0/$LAB_S/files/diag" 2>/dev/null | head -1; }
sdiag_raw() { tr -d '\n' < "/data/user/0/$LAB_S/files/diag" 2>/dev/null; }
# Primeiro plano comprovado pela própria fixture: retomada e com foco de janela.
social_fg() { [ "$(sdiag foreground)" = 1 ] && [ "$(sdiag window)" = 1 ]; }
# open_class: classe da falha de abertura (só chamada quando social_fg não ocorreu).
open_class() {
  if [ "$AM_RC" != 0 ] || [ "$AM_ERR" != 0 ] || { [ -n "$AM_STATUS" ] && [ "$AM_STATUS" != ok ]; }; then echo am_start
  elif [ ! -f "/data/user/0/$LAB_S/files/diag" ]; then
    if pidof "$LAB_S" >/dev/null 2>&1; then echo processo_sem_diag; else echo sem_processo; fi
  elif [ -n "$(sdiag error)" ] && [ "$(sdiag error)" != 0 ]; then echo erro_inicializacao
  elif [ "$(sdiag resumed)" = 0 ]; then echo criada_nao_retomada
  elif [ "$(sdiag foreground)" = 0 ]; then echo retomada_e_pausada
  else echo sem_foco_de_janela; fi
}
open_metrics() { echo "{\"am\":$AM_J,\"diag\":$(jq1 "$(sdiag_raw)"),\"top\":$(jq1 "$(top_activity)"),\"wakefulness_after\":$(jq1 "$(wakefulness)"),\"pid\":$(jq1 "$(pidof "$LAB_S" 2>/dev/null)")}"; }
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
  social_open hdr-other --es profile rg_lab_other; sleep 4; settle
  # O caso só vale se o detector de fato avaliou a tela (signals aumentou) e não disparou.
  ok=PASS; [ "$(det_field signals)" -gt "${sg:-0}" ] 2>/dev/null || ok=FAIL
  [ "$(det_field test_triggers)" = "$tt" ] || ok=FAIL; s_suspended && ok=FAIL; lab_session && ok=FAIL
  result C04-NEG $ok 0 "tela avaliada (signals+1) e usuário não cadastrado não dispara" "signals=$sg->$(det_field signals) test_triggers=$tt->$(det_field test_triggers) flow=$(flow) top=$(top_activity)"
  input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1; sleep 1

  t0=$(now_ms)
  social_open hdr --es profile "$TEST_PROFILE"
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
  social_open search --ez search true
  d="fg"; if ! wait_for 10 social_fg >/dev/null; then
    result C04-SEARCH INCONCLUSIVE "$AM_MS" "fixture retomada e com foco de janela" \
      "classe=precondicao_$(open_class) am_status=$AM_STATUS am_rc=$AM_RC diag=$(sdiag_raw) top=$(top_activity)" "detector não exercitado" "$(open_metrics)"
    return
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
    "classe=$cls etapas=$d text_events=$te->$te2 search_signals=$ss->$ss2 test_triggers=$tt->$tt2 last=$(det_field last_decision) decision_ms=$(det_field last_decision_latency_ms) enforce_ms=$(det_field last_trigger_to_enforce_ms) wait_ms=$lat top=$(top_activity)" "" \
    "{\"class\":$(jq1 "$cls"),\"stages\":$(jq1 "$d"),\"wait_ms\":${lat:-null},\"total_ms\":$total,\"detector\":$(jobj detector),\"open\":$(open_metrics)}"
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
# Modo curto searchopen: só a abertura da fixture de busca (sem detector, perfil ou sessão).
searchopen() {
  [ -f "$HERE/lab-social.apk" ] || { result C04-SEARCH-OPEN SKIP 0 "fixture social" "lab-social.apk ausente" "artefato antigo"; return; }
  lab_uninstall "$LAB_S"; r=$(lab_install 0 "$HERE/lab-social.apk")
  installed 0 "$LAB_S" || { result C04-SEARCH-OPEN FAIL 0 "fixture social instalada" "$r"; return; }
  for i in 1 2; do
    social_open "open-$i" --ez search true
    if lat=$(wait_for 10 social_fg) && wait_for 5 social_focus >/dev/null; then
      result "C04-SEARCH-OPEN-$i" PASS "$((AM_MS + lat))" "fixture retomada, com foco de janela e campo de busca focado" \
        "am_status=$AM_STATUS focus=$(sdiag focus) diag=$(sdiag_raw) top=$(top_activity)" "" "$(open_metrics)"
    else
      c=$(open_class); social_fg && c=sem_foco_no_campo
      result "C04-SEARCH-OPEN-$i" INCONCLUSIVE "$AM_MS" "fixture retomada, com foco de janela e campo de busca focado" \
        "classe=$c am_status=$AM_STATUS am_rc=$AM_RC diag=$(sdiag_raw) top=$(top_activity)" "abertura não comprovada" "$(open_metrics)"
    fi
    input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1; sleep 2
  done
  lab_uninstall "$LAB_S"
}

det_metrics() {
  printf '{"events":%s,"ig_events":%s,"signals":%s,"header_signals":%s,"text_events":%s,"search_signals":%s,"compose_signals":%s,"observed":%s,"observed_header":%s,"observed_search":%s,"observed_compose":%s,"ig_root_mismatch":%s,"ig_empty_candidates":%s,"ig_nodes_limit_hit":%s,"context_invalidations":%s,"disconnects":%s,"last_decision":"%s","last_observed_kind":"%s","last_decision_latency_ms":%s}' \
    "$(det_field events | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field ig_events | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field signals | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field header_signals | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field text_events | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field search_signals | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field compose_signals | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field observed | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field observed_header | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field observed_search | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field observed_compose | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field ig_root_mismatch | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field ig_empty_candidates | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field ig_nodes_limit_hit | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field context_invalidations | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field disconnects | grep -E '^[0-9]+$' || echo 0)" \
    "$(det_field last_decision)" \
    "$(det_field last_observed_kind)" \
    "$(det_field last_decision_latency_ms | grep -E '^-?[0-9]+$' || echo -1)"
}

a11y_strip() { # desliga só o detector, como o interruptor das configurações
  cur_a11y=$(a11y_get enabled_accessibility_services)
  stripped=$(printf '%s' "$cur_a11y" | tr ':' '\n' | grep -v "^$DET$" | paste -sd ':' -)
  if [ -z "$stripped" ]; then
    settings delete secure enabled_accessibility_services </dev/null >/dev/null 2>&1
  else
    settings put secure enabled_accessibility_services "$stripped" </dev/null >/dev/null 2>&1
  fi
}
a11y_on() { case ":$(a11y_get enabled_accessibility_services):" in *":$DET:"*) return 0 ;; *) return 1 ;; esac; }

# Acessibilidade sob demanda. O perfil sintético não casa com a tela aberta (usuário não cadastrado).
a11y_gate() {
  CUR=$RES
  step "acessibilidade sob demanda (fixture social)"
  [ -f "$HERE/lab-social.apk" ] || { result B13-A11Y-OPEN SKIP 0 "fixture social" "lab-social.apk ausente"; return; }
  others=$(a11y_get enabled_accessibility_services | tr ':' '\n' | grep -v "^$DET$" | paste -sd ':' -)
  lab_uninstall "$LAB_S"; lab_install 0 "$HERE/lab-social.apk" >/dev/null
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_ADD_PROFILE" --es profile "$TEST_PROFILE" </dev/null >/dev/null 2>&1
  input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1; settle
  if [ "$(det_field on_demand)" != true ]; then
    result B13-A11Y-OPEN FAIL 0 "guarda do detector ativo" "on_demand=$(det_field on_demand)" "permissões não concedidas ou serviço parado"
  else
    wait_for 10 not a11y_on >/dev/null && idle=off || idle=on
    social_open gate
    lat=$(wait_for 10 a11y_on) && st=PASS || st=FAIL
    [ "$idle" = off ] || st=FAIL
    wait_for 15 det_connected >/dev/null || st=FAIL
    result B13-A11Y-OPEN "$st" "$lat" "desligada fora do app, ligada ao abrir" "idle=$idle connected=$(det_field connected) connect_ms=$(det_field guard_connect_ms)"

    h0=$(det_field guard_heals); a11y_strip
    lat=$(wait_for 10 a11y_on) && st=PASS || st=FAIL
    wait_for 15 det_connected >/dev/null || st=FAIL
    h1=$(det_field guard_heals); [ "${h1:-0}" -gt "${h0:-0}" ] 2>/dev/null || st=FAIL
    result B13-A11Y-HEAL "$st" "$lat" "desligada por fora com o app aberto: religada" "heals=$h0->$h1 connected=$(det_field connected)"

    input keyevent KEYCODE_HOME </dev/null >/dev/null 2>&1
    lat=$(wait_for 10 not a11y_on) && st=PASS || st=FAIL
    now_l=$(a11y_get enabled_accessibility_services); [ "$now_l" = "$others" ] || st=FAIL
    result B13-A11Y-CLOSE "$st" "$lat" "desligada ao sair; demais serviços intactos" "others_preserved=$([ "$now_l" = "$others" ] && echo yes || echo no)"
  fi
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_CLEAR_PROFILES" </dev/null >/dev/null 2>&1
  lab_uninstall "$LAB_S"
}

b13_lifecycle() {
  CUR=$RES
  step "B13 lifecycle automatizado (sintético)"
  # B13-A11Y-DROP: desligar acessibilidade é detectado, reportado e desfeito
  a11y_enable
  if wait_for 30 det_connected >/dev/null; then
    d0=$(det_field disconnects); [ -n "$d0" ] || d0=0
    a11y_strip
    if wait_for 20 disconnects_gt "$d0" >/dev/null && wait_for 20 det_connected >/dev/null; then
      d1=$(det_field disconnects); [ -n "$d1" ] || d1=0
      st=PASS; [ "$d1" -gt "$d0" ] 2>/dev/null || st=FAIL
      result B13-A11Y-DROP "$st" 0 "queda detectada e detector religado" "connected=$(det_field connected) disconnects=$d0->$d1" "" "$(det_metrics)"
    else
      result B13-A11Y-DROP FAIL 0 "queda detectada e detector religado" "connected=$(det_field connected) disconnects=$d0->$(det_field disconnects)" "queda não refletida ou não desfeita" "$(det_metrics)"
    fi
  else
    result B13-A11Y-DROP INCONCLUSIVE 0 "detector conectado antes da queda" "connected=$(det_field connected)" "pré-condição"
  fi
  a11y_restore

  # B13-KILL: morte do processo durante teste sintético de 2 min preserva suspensão e recupera
  installed 0 "$LAB_T" || lab_install 0 "$HERE/lab-target.apk" >/dev/null
  start_test 2 "$LAB_T"
  if wait_for 30 suspended 0 "$LAB_T" >/dev/null; then
    pid0=$(pidof "$APP" 2>/dev/null | awk '{print $1}')
    if [ -n "$pid0" ]; then
      kill -9 "$pid0" 2>/dev/null || true
      t_k=$(now_ms)
      sleep 2
      still_susp=no; suspended 0 "$LAB_T" && still_susp=yes
      new_pid=""
      k_end=$(( $(now_ms) + 35000 ))
      while [ "$(now_ms)" -lt "$k_end" ]; do
        cand=$(pidof "$APP" 2>/dev/null | awk '{print $1}')
        if [ -n "$cand" ] && [ "$cand" != "$pid0" ]; then new_pid=$cand; break; fi
        sleep 1
      done
      lat=$(( $(now_ms) - t_k ))
      reconcile; sleep 2
      susp_after=no; suspended 0 "$LAB_T" && susp_after=yes
      st=PASS; [ "$still_susp" = yes ] && [ "$susp_after" = yes ] && [ -n "$new_pid" ] || st=FAIL
      result B13-KILL "$st" "$lat" "suspensão preservada e processo recuperado após kill -9" "pid=$pid0->$new_pid susp_mid=$still_susp susp_after=$susp_after"
    else
      result B13-KILL INCONCLUSIVE 0 "pid do app presente" "pid vazio" "pré-condição"
    fi
    wait_expiry >/dev/null
    wait_for 30 not suspended 0 "$LAB_T" >/dev/null
  else
    result B13-KILL INCONCLUSIVE 0 "fixture suspensa antes do kill" "não suspensa" "pré-condição"
  fi

  # B13-ESSENTIAL: serviços essenciais preservados (NeverSuspend)
  ess_bad=""
  for ep in com.whatsapp com.android.vending com.android.settings "$APP"; do
    if installed 0 "$ep" && suspended 0 "$ep"; then ess_bad="${ess_bad:+$ess_bad,}$ep"; fi
  done
  st=PASS; [ -z "$ess_bad" ] || st=FAIL
  result B13-ESSENTIAL "$st" 0 "serviços essenciais nunca suspensos" "suspended=${ess_bad:-none}"
}

# ---------- modo observe (opcional, interativo): detector na versão real do Instagram ----------
# O usuário escolhe, na hora, uma conta pública de marca/instituição (não uma pessoa, nunca um
# perfil que cadastrou como real) como perfil de TESTE. Perfil de teste em app real só é contado
# (detector.observed_*); nunca volta à tela inicial, suspende ou inicia sessão. O nome não entra no
# relatório nem em log, e o app guarda só o resumo, removido ao fim.
OBS_PROFILE=""
ask() { echo "$1"; echo "Pressione Enter quando terminar."; read -r _; settle; }
observe() {
  CUR=$RES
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

  o=$(det_field observed); ig0=$(det_field ig_events); sg=$(det_field signals)
  ask "1/5 Abra o Instagram e role o feed por uns 15 s, sem abrir perfis nem buscar."
  o1=$(det_field observed); ig1=$(det_field ig_events)
  st=PASS
  [ -n "$o" ] && [ "$o1" = "$o" ] || st=FAIL
  [ "$st" = PASS ] && ! [ "$ig1" -gt "$ig0" ] 2>/dev/null && st=INCONCLUSIVE
  result C03-REAL-FEED "$st" 0 "feed sem o perfil de teste: eventos recebidos e zero falsos positivos" \
    "ig_events=$ig0->$ig1 signals=$sg->$(det_field signals) observed=$o->$o1" "" "$(det_metrics)"

  o=$(det_field observed); os0=$(det_field observed_search); te0=$(det_field text_events)
  ask "2/5 Toque em Buscar e digite o usuário escolhido. Não abra o perfil."
  o1=$(det_field observed); os1=$(det_field observed_search); te1=$(det_field text_events)
  st=FAIL; [ "$os1" -gt "$os0" ] 2>/dev/null && st=PASS
  result C03-REAL-SEARCH "$st" 0 "busca no Instagram real reconhecida (observed_search)" \
    "observed_search=$os0->$os1 observed=$o->$o1 text_events=$te0->$te1 last=$(det_field last_decision) decision_ms=$(det_field last_decision_latency_ms)" "" "$(det_metrics)"

  o=$(det_field observed); oh0=$(det_field observed_header)
  ask "3/5 Abra o perfil escolhido e aguarde 3 s."
  o1=$(det_field observed); oh1=$(det_field observed_header)
  st=FAIL; [ "$oh1" -gt "$oh0" ] 2>/dev/null && st=PASS
  result C03-REAL-HEADER "$st" 0 "cabeçalho do perfil no Instagram real reconhecido (observed_header)" \
    "observed_header=$oh0->$oh1 observed=$o->$o1 last=$(det_field last_decision) decision_ms=$(det_field last_decision_latency_ms)" "" "$(det_metrics)"

  cs0=$(det_field compose_signals); oc0=$(det_field observed_compose); oh0=$(det_field observed_header)
  ask "4/5 Se o perfil tiver botão Mensagem, toque em Mensagem e toque no campo de texto (NÃO digite nem envie nada) e aguarde 2 s. Se não tiver, apenas pressione Enter."
  cs1=$(det_field compose_signals); oc1=$(det_field observed_compose); oh1=$(det_field observed_header)
  if ! [ "$cs1" -gt "$cs0" ] 2>/dev/null; then
    result C05-REAL-COMPOSE SKIP 0 "compositor de DM focado no Instagram real (C05)" \
      "compose_signals=$cs0->$cs1 observed_compose=$oc0->$oc1" "conta sem DM aberta ou compositor não focado" "$(det_metrics)"
  else
    st=FAIL
    if [ "$oc1" -gt "$oc0" ] 2>/dev/null || [ "$oh1" -gt "$oh0" ] 2>/dev/null; then st=PASS; fi
    result C05-REAL-COMPOSE "$st" 0 "compositor de DM reavalia cabeçalho sem ler corpo da mensagem (C05)" \
      "compose_signals=$cs0->$cs1 observed_compose=$oc0->$oc1 observed_header=$oh0->$oh1 last=$(det_field last_decision)" "" "$(det_metrics)"
  fi

  inv0=$(det_field context_invalidations)
  ask "5/5 Volte ao feed inicial do Instagram e aguarde 2 s."
  inv1=$(det_field context_invalidations)
  st=FAIL; [ "$inv1" -gt "$inv0" ] 2>/dev/null && st=PASS
  result C03-REAL-INVALIDATE "$st" 0 "mudança de contexto invalida veredito anterior (C06)" \
    "context_invalidations=$inv0->$inv1 last=$(det_field last_decision)" "" "$(det_metrics)"

  st=PASS; suspended 0 "$IG" && st=FAIL; [ "$(flow)" = READY ] || st=FAIL
  [ "$(det_field triggers)" = 0 ] || st=FAIL
  result C03-REAL-NOACTION "$st" 0 "nenhuma sessão nem suspensão do Instagram" \
    "flow=$(flow) suspended=$(suspended 0 "$IG" && echo yes || echo no) triggers=$(det_field triggers)" "" "$(det_metrics)"

  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_CLEAR_PROFILES" </dev/null >/dev/null 2>&1
  wait_for 20 test_profiles_zero >/dev/null
  a11y_restore; rm -f "$WORK"/a11y.*
  OBS_PROFILE=""
}

b09_session_commit() {
  CUR=$RES
  step "B09 commit de sessão PackageInstaller sem --pkg contra placeholder"
  baseline
  start_test 2 "$LAB_T"
  if lat=$(wait_for 35 is_placeholder "$LAB_T"); then
    cp "$HERE/lab-highver.apk" "$WORK/i.apk" && chmod 644 "$WORK/i.apk"
    sz=$(wc -c < "$WORK/i.apk" | tr -d ' ')
    sid=$(timeout 30 cmd package install-create -S "$sz" </dev/null 2>&1 | sed -n 's/.*\[\([0-9][0-9]*\)\].*/\1/p' | head -1)
    if [ -n "$sid" ]; then
      timeout 30 cmd package install-write -S "$sz" "$sid" base.apk "$WORK/i.apk" </dev/null >/dev/null 2>&1
      out=$(timeout 60 cmd package install-commit "$sid" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
      v_after=$(vname "$LAB_T")
      if printf '%s' "$out" | grep -qE 'INSTALL_FAILED_(UPDATE_INCOMPATIBLE|VERSION_DOWNGRADE)' && [ "$v_after" = "relapseguard-placeholder" ]; then
        result B09-SESSION-COMMIT PASS "$lat" "commit de sessão sem --pkg recusado e placeholder intacto" "sid=$sid out=$out version=$v_after"
      elif printf '%s' "$out" | grep -q 'Success'; then
        result B09-SESSION-COMMIT FAIL "$lat" "commit de sessão sem --pkg recusado" "sid=$sid out=$out version=$v_after"
      else
        result B09-SESSION-COMMIT INCONCLUSIVE "$lat" "commit de sessão sem --pkg recusado" "sid=$sid out=$out version=$v_after"
      fi
    else
      result B09-SESSION-COMMIT INCONCLUSIVE "$lat" "sessão install-create criada" "sid vazio" "pré-condição"
    fi
  else
    result B09-SESSION-COMMIT FAIL 0 "placeholder presente antes do commit" "version=$(vname "$LAB_T")"
  fi
  wait_expiry >/dev/null
  wait_for 60 not is_placeholder "$LAB_T" >/dev/null
  result B09-SESSION-RESTORE "$(is_placeholder "$LAB_T" && echo FAIL || echo PASS)" 0 "placeholder removido após expiração" "version=$(vname "$LAB_T")"
}

b09_split_commit() {
  CUR=$RES
  step "B09 commit multi-APK (base + split) contra placeholder"
  if [ ! -f "$HERE/lab-target-split.apk" ] || [ ! -f "$HERE/lab-target-split-base.apk" ]; then
    result B09-SPLIT-COMMIT SKIP 0 "fixture split presente" "lab-target-split*.apk ausente" "artefato sem split"
    return
  fi
  baseline
  start_test 2 "$LAB_T"
  if lat=$(wait_for 35 is_placeholder "$LAB_T"); then
    cp "$HERE/lab-target-split-base.apk" "$WORK/base.apk" && chmod 644 "$WORK/base.apk"
    cp "$HERE/lab-target-split.apk" "$WORK/split.apk" && chmod 644 "$WORK/split.apk"
    sz1=$(wc -c < "$WORK/base.apk" | tr -d ' ')
    sz2=$(wc -c < "$WORK/split.apk" | tr -d ' ')
    tot=$((sz1 + sz2))
    sid=$(timeout 30 cmd package install-create -S "$tot" </dev/null 2>&1 | sed -n 's/.*\[\([0-9][0-9]*\)\].*/\1/p' | head -1)
    if [ -n "$sid" ]; then
      timeout 30 cmd package install-write -S "$sz1" "$sid" base.apk "$WORK/base.apk" </dev/null >/dev/null 2>&1
      timeout 30 cmd package install-write -S "$sz2" "$sid" config.lab.apk "$WORK/split.apk" </dev/null >/dev/null 2>&1
      out=$(timeout 60 cmd package install-commit "$sid" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
      v_after=$(vname "$LAB_T")
      if printf '%s' "$out" | grep -qE 'INSTALL_FAILED_(UPDATE_INCOMPATIBLE|VERSION_DOWNGRADE)' && [ "$v_after" = "$PH_MARK" ]; then
        result B09-SPLIT-COMMIT PASS "$lat" "sessão multi-APK (base+split) recusada e placeholder intacto" "sid=$sid out=$out version=$v_after"
      elif printf '%s' "$out" | grep -q 'Success'; then
        result B09-SPLIT-COMMIT FAIL "$lat" "sessão multi-APK recusada" "sid=$sid out=$out version=$v_after"
      else
        result B09-SPLIT-COMMIT INCONCLUSIVE "$lat" "sessão multi-APK recusada" "sid=$sid out=$out version=$v_after"
      fi
    else
      result B09-SPLIT-COMMIT INCONCLUSIVE "$lat" "sessão install-create multi-APK criada" "sid vazio" "pré-condição"
    fi
    rm -f "$WORK/base.apk" "$WORK/split.apk"
  else
    result B09-SPLIT-COMMIT FAIL 0 "placeholder presente antes do commit multi-APK" "version=$(vname "$LAB_T")"
  fi
  wait_expiry >/dev/null
  wait_for 60 not is_placeholder "$LAB_T" >/dev/null
  result B09-SPLIT-RESTORE "$(is_placeholder "$LAB_T" && echo FAIL || echo PASS)" 0 "placeholder removido após expiração" "version=$(vname "$LAB_T")"
}

b04_u150_install() {
  CUR=$RES
  step "B04 Pasta Segura / perfil secundário (usuário 150)"
  if ! users | grep -qx '150'; then
    result B04-U150-INSTALL SKIP 0 "usuário 150 presente" "ausente" "ambiente"
    return
  fi
  if ! user_running 150; then
    result B04-U150-INSTALL SKIP 0 "usuário 150 em execução" "parado" "destrave a Pasta Segura antes"
    return
  fi
  baseline
  lab_uninstall "$LAB_T"
  cp "$HERE/lab-target.apk" "$WORK/u150.apk" && chmod 644 "$WORK/u150.apk"
  out_u0=$(timeout 60 cmd package install --user 0 "$WORK/u150.apk" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
  out_ex=$(timeout 30 cmd package install-existing --user 150 "$LAB_T" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
  if ! installed 150 "$LAB_T"; then
    out_in=$(timeout 60 cmd package install --user 150 "$WORK/u150.apk" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
  else
    out_in="skipped_existing_ok"
  fi
  rm -f "$WORK/u150.apk"
  if installed 150 "$LAB_T"; then
    start_test 2 "$LAB_T"
    lat=$(wait_for 30 suspended 150 "$LAB_T") && st=PASS || st=FAIL
    result B04-U150-INSTALL "$st" "$lat" "fixture instalada e suspensa no usuário 150" \
      "u0=$out_u0 existing=$out_ex direct=$out_in suspended150=$(suspended 150 "$LAB_T" && echo yes || echo no)"
    wait_expiry >/dev/null
  else
    result B04-U150-INSTALL INCONCLUSIVE 0 "projeção ou instalação da fixture no usuário 150" \
      "u0=$out_u0 existing=$out_ex direct=$out_in" "restrição de plataforma Knox no usuário 150"
  fi
  lab_uninstall "$LAB_T"
}

b11_web_quic() {
  CUR=$RES
  step "B11 regras web IPv4/IPv6 + fallback seletivo UDP 443 por UID de navegador"
  baseline
  start_test 2 "$LAB_T" "$TEST_DOMAIN"
  lat=$(wait_for 25 iptables -w -C OUTPUT -j rg_web) || lat=0
  v4_jump=$(iptables -w -C OUTPUT -j rg_web 2>/dev/null && echo yes || echo no)
  v6_jump=$(ip6tables -w -C OUTPUT -j rg_web 2>/dev/null && echo yes || echo no)
  quic_cnt=$(iptables -w -S rg_web 2>/dev/null | grep -c 'uid-owner')
  q_flag=$(sed -n 's/^    "quic_fallback_active": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  t_rc=0; timeout 10 curl -sk --max-time 6 "https://$TEST_DOMAIN/" -o /dev/null 2>/dev/null || t_rc=$?
  c_rc=0; timeout 10 curl -sk --max-time 6 "https://$CONTROL_DOMAIN/" -o /dev/null 2>/dev/null || c_rc=$?
  st=PASS
  [ "$v4_jump" = yes ] && [ "$v6_jump" = yes ] || st=FAIL
  [ "$t_rc" -ne 0 ] && [ "$c_rc" -eq 0 ] || st=FAIL
  result B11-WEB-QUIC "$st" "$lat" "rg_web IPv4/IPv6 ativo, example.org recusado, example.com preservado" \
    "v4=$v4_jump v6=$v6_jump quic_rules=$quic_cnt quic_flag=$q_flag target_rc=$t_rc control_rc=$c_rc"
  wait_expiry >/dev/null
  sleep 2
  if grep -q '"DATING"' "$STATUS" 2>/dev/null; then
    ex_left=$(iptables -w -S rg_web 2>/dev/null | grep -c "$TEST_DOMAIN")
    c2_rc=0; timeout 10 curl -sk --max-time 6 "https://$TEST_DOMAIN/" -o /dev/null 2>/dev/null || c2_rc=$?
    result B11-WEB-QUIC-RESTORE "$([ "$ex_left" -eq 0 ] && [ "$c2_rc" -eq 0 ] && echo PASS || echo FAIL)" 0 \
      "domínio de teste removido de rg_web preservando bloqueio permanente DATING" "test_domain_rules=$ex_left test_curl_rc=$c2_rc"
  else
    clean_v4=$(iptables -w -C OUTPUT -j rg_web 2>/dev/null && echo dirty || echo clean)
    clean_v6=$(ip6tables -w -C OUTPUT -j rg_web 2>/dev/null && echo dirty || echo clean)
    result B11-WEB-QUIC-RESTORE "$([ "$clean_v4" = clean ] && [ "$clean_v6" = clean ] && echo PASS || echo FAIL)" 0 \
      "cadeia rg_web removida após expiração" "v4=$clean_v4 v6=$clean_v6"
  fi
}

b13_storage_bak() {
  CUR=$RES
  step "B13 integridade do backup de estado e preservação de serviços essenciais"
  reconcile; sleep 2
  bak=/data/user_de/0/$APP/files/relapseguard-state.bak.json
  has_bak=$([ -s "$bak" ] && echo yes || echo no)
  bak_flag=$(sed -n 's/^    "backup_intact": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  ess_bad=""
  for p in com.whatsapp com.android.vending com.termux; do
    if installed 0 "$p" && suspended 0 "$p"; then ess_bad="$ess_bad $p"; fi
  done
  st=PASS
  [ "$has_bak" = yes ] && [ "$bak_flag" = true ] && [ -z "$ess_bad" ] || st=FAIL
  result B13-STORAGE-BAK "$st" 0 "backup de estado íntegro e serviços essenciais preservados" \
    "backup_file=$has_bak backup_intact=$bak_flag essential_suspended=${ess_bad:-none}"
}

a03_clock_bootid() {
  CUR=$RES
  step "A03 integridade temporal (boot_id do kernel, alarme exato, isenção de bateria, storage_fault=false)"
  reconcile; sleep 2
  boot_src=$(sed -n 's/^    "boot_id_source": "\([^"]*\)".*/\1/p' "$STATUS" 2>/dev/null | head -1)
  ex_alarm=$(sed -n 's/^    "exact_alarm": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  bat_ex=$(sed -n 's/^    "battery_exempt": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  st_fault=$(sed -n 's/^    "storage_fault": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  ag_mode=$(jget agent_mode)
  st=PASS
  [ "$boot_src" = kernel_boot_id ] && [ "$ex_alarm" = true ] && [ "$bat_ex" = true ] && [ "$st_fault" = false ] && [ "$ag_mode" = ACTIVE ] || st=FAIL
  result A03-CLOCK-BOOTID "$st" 0 "boot_id do kernel ativo, alarme exato e bateria isenta, sem falha de armazenamento" \
    "boot_id_source=${boot_src:-none} exact_alarm=${ex_alarm:-none} battery_exempt=${bat_ex:-none} storage_fault=${st_fault:-none} agent_mode=${ag_mode:-none}"
}

b14_admin_coexist() {
  CUR=$RES
  step "B14 administrador mínimo (sem Device Owner) + coexistência Knox/Pasta Segura e essenciais"
  dpm set-active-admin --user 0 "$APP/$APP.GuardAdminReceiver" </dev/null >/dev/null 2>&1 || true
  reconcile; sleep 2
  dp=$(timeout 20 dumpsys device_policy </dev/null 2>/dev/null)
  has_admin=$(printf '%s\n' "$dp" | grep -q "GuardAdminReceiver" && echo yes || echo no)
  has_do=$(printf '%s\n' "$dp" | grep -q "Device Owner:.*$APP" && echo yes || echo no)
  adm_flag=$(sed -n 's/^    "uninstall_protection_active": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  u150_st=$(user_running 150 && echo running || echo stopped)
  ess_bad=""
  for p in com.whatsapp com.android.vending com.termux; do
    if installed 0 "$p" && suspended 0 "$p"; then ess_bad="$ess_bad $p"; fi
  done
  st=PASS
  [ "$has_admin" = yes ] && [ "$has_do" = no ] && [ "$adm_flag" = true ] && [ -z "$ess_bad" ] || st=FAIL
  result B14-ADMIN-COEXIST "$st" 0 "GuardAdminReceiver ativo sem Device Owner, essenciais preservados" \
    "dumpsys_admin=$has_admin device_owner=$has_do status_flag=${adm_flag:-none} user_150=$u150_st essential_suspended=${ess_bad:-none}"
}

a10_vault_ok() {
  CUR=$RES
  step "A10 cofre AEAD persistente (/data/adb/relapseguard-vault) e simulação isolada não-destrutiva"
  reconcile; sleep 2
  vdir=/data/adb/relapseguard-vault
  v_ok=$(sed -n 's/^    "vault_ok": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  v_gen=$(sed -n 's/^    "vault_generation": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  v_ep=$(sed -n 's/^    "install_epoch": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  v_files=$([ -s "$vdir/master.key" ] && [ -s "$vdir/vault.json" ] && [ -s "$vdir/vault.bak.json" ] && [ -s "$vdir/vault.seq" ] && echo yes || echo no)
  v_perm=$(stat -c '%a' "$vdir" 2>/dev/null || echo unknown)
  k_perm=$(stat -c '%a' "$vdir/master.key" 2>/dev/null || echo unknown)
  # Simulação isolada de diretório sem tocar no cofre principal nem no app instalado.
  sim=/data/adb/relapseguard-lab-test
  rm -rf "$sim" && mkdir -p "$sim" && chmod 700 "$sim" && printf 'ok\n' > "$sim/probe" && chmod 600 "$sim/probe"
  sim_ok=$([ "$(stat -c '%a' "$sim" 2>/dev/null)" = 700 ] && [ "$(stat -c '%a' "$sim/probe" 2>/dev/null)" = 600 ] && echo yes || echo no)
  rm -rf "$sim"
  st=PASS
  [ "$v_ok" = true ] && [ "${v_gen:-0}" -ge 1 ] 2>/dev/null && [ "$v_files" = yes ] && [ "$v_perm" = 700 ] && [ "$k_perm" = 600 ] && [ "$sim_ok" = yes ] || st=FAIL
  result A10-VAULT-OK "$st" 0 "cofre AEAD íntegro (0700/0600, vault_ok=true, generation>=1) e simulação isolada limpa" \
    "vault_ok=${v_ok:-none} gen=${v_gen:-0} epoch=${v_ep:-0} files=$v_files dir_perm=$v_perm key_perm=$k_perm sim_ok=$sim_ok"
}

pm_block_call() {
  app_apk=$(pm path "$APP" </dev/null 2>/dev/null | sed -n 's/^package://p' | head -1)
  [ -n "$app_apk" ] || { echo "@@err supported=false reason=apk_path_empty"; return 1; }
  CLASSPATH="$app_apk" /system/bin/app_process /system/bin "$APP.PmUninstallBlockHelper" "$@" </dev/null 2>/dev/null
}

b14_pm_block_lab() {
  CUR=$RES
  step "B14 bloqueio nativo PackageManager (set true -> recusa -> set false -> uninstall) na fixture lab.target"
  baseline
  pm_block_call set "$LAB_T" 0 false >/dev/null 2>&1 || true
  lab_uninstall "$LAB_T"
  cp "$HERE/lab-target.apk" "$WORK/b14.apk" && chmod 644 "$WORK/b14.apk"
  timeout 60 cmd package install --user 0 "$WORK/b14.apk" </dev/null >/dev/null 2>&1
  rm -f "$WORK/b14.apk"
  if ! installed 0 "$LAB_T"; then
    result B14-PM-BLOCK-LAB INCONCLUSIVE 0 "fixture lab.target instalada" "install falhou" "pré-condição"
    return
  fi
  s1=$(pm_block_call set "$LAB_T" 0 true | tr '\n' ' ')
  u_blocked=$(timeout 30 cmd package uninstall --user 0 "$LAB_T" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
  still_there=$(installed 0 "$LAB_T" && echo yes || echo no)
  s0=$(pm_block_call set "$LAB_T" 0 false | tr '\n' ' ')
  u_ok=$(timeout 30 cmd package uninstall --user 0 "$LAB_T" </dev/null 2>&1 | tr -d '\r' | tr '\n' ' ')
  gone=$(installed 0 "$LAB_T" && echo no || echo yes)
  st=FAIL
  if printf '%s' "$s1" | grep -q 'blocked=true' \
    && printf '%s' "$u_blocked" | grep -q 'DELETE_FAILED_OWNER_BLOCKED' \
    && [ "$still_there" = yes ] \
    && printf '%s' "$s0" | grep -q 'blocked=false' \
    && printf '%s' "$u_ok" | grep -q 'Success' \
    && [ "$gone" = yes ]; then
    st=PASS
  fi
  result B14-PM-BLOCK-LAB "$st" 0 "set(true) recusa com DELETE_FAILED_OWNER_BLOCKED e set(false) desinstala com Success" \
    "set_true=$s1 uninst_blocked=$u_blocked still=$still_there set_false=$s0 uninst_ok=$u_ok gone=$gone"
}

b14_self_protected() {
  CUR=$RES
  step "B14 verificação do bloqueio nativo ativo no próprio RelapseGuard (sem Device Owner)"
  reconcile; sleep 2
  pm_sup=$(sed -n 's/^    "pm_uninstall_block_supported": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  pm_blk=$(sed -n 's/^    "pm_uninstall_blocked": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  h_get=$(pm_block_call get "$APP" 0 | tr '\n' ' ')
  dp=$(timeout 20 dumpsys device_policy </dev/null 2>/dev/null)
  has_do=$(printf '%s\n' "$dp" | grep -q "Device Owner:.*$APP" && echo yes || echo no)
  ess_bad=""
  for p in com.whatsapp com.android.vending com.termux; do
    if installed 0 "$p" && suspended 0 "$p"; then ess_bad="$ess_bad $p"; fi
  done
  st=PASS
  [ "$pm_sup" = true ] && [ "$pm_blk" = true ] && printf '%s' "$h_get" | grep -q 'blocked=true' && [ "$has_do" = no ] && [ -z "$ess_bad" ] || st=FAIL
  result B14-SELF-PROTECTED "$st" 0 "pm_uninstall_blocked=true sem Device Owner e essenciais preservados" \
    "supported=${pm_sup:-none} blocked=${pm_blk:-none} helper=$h_get device_owner=$has_do essential_suspended=${ess_bad:-none}"
}

# B13: o app deve ter subido o serviço e percebido o root sozinho. Lê o estado antes de qualquer
# gatilho do harness; a última reconciliação não pode ter vindo da UI nem do próprio harness.
b13_boot_snapshot() { # antes do preflight, que já reconcilia
  cp "$STATUS" "$WORK/boot-status.json" 2>/dev/null || : > "$WORK/boot-status.json"
  timeout 20 dumpsys activity services "$APP/.WatchdogService" </dev/null > "$WORK/boot-service.txt" 2>/dev/null
}
b13_boot_service() {
  CUR=$RES
  step "B13 serviço após reinício e retorno do root"
  bs_live=$STATUS; STATUS=$WORK/boot-status.json
  b13_boot_eval
  STATUS=$bs_live
}
b13_boot_eval() {
  bs_root=$(jget root); bs_reason=$(jget reason)
  bs_h() { sed -n "s/^    \"$1\": \([^,]*\).*/\1/p" "$STATUS" 2>/dev/null | head -1; }
  bs_miss=$(bs_h root_missing_since_elapsed_ms); bs_ret=$(bs_h root_returned_elapsed_ms); bs_den=$(bs_h watchdog_denied)
  bs_boot=$(compact | grep -o '"boot_events":{[^}]*}' | tr -d '"')
  bs_fg=$(grep -q 'isForeground=true' "$WORK/boot-service.txt" 2>/dev/null && echo yes || echo no)
  bs_obs="foreground=$bs_fg root=${bs_root:-none} reason=${bs_reason:-none} missing_since=${bs_miss:-none} returned=${bs_ret:-none} denied=${bs_den:-none} $bs_boot"
  bs_exp="serviço em primeiro plano e root percebido sem abrir o app"
  if ! compact | grep -q '"blocked":\["'; then
    result B13-BOOT-SERVICE SKIP 0 "$bs_exp" "$bs_obs" "sem restrição ativa o serviço não roda por projeto"; return
  fi
  case "$bs_reason" in
    ui*|harness*) result B13-BOOT-SERVICE SKIP 0 "$bs_exp" "$bs_obs" "app ou harness já acionado: inconclusivo; reiniciar e repetir sem abrir o app"; return ;;
  esac
  st=PASS
  [ "$bs_fg" = yes ] && [ "$bs_root" = true ] || st=FAIL
  result B13-BOOT-SERVICE "$st" 0 "$bs_exp" "$bs_obs"
}

b14_reboot_persist() {
  CUR=$RES
  step "B14 persistência do bloqueio nativo e do cofre após reinício"
  h_get=$(pm_block_call get "$APP" 0 | tr '\n' ' ')
  reconcile; sleep 2
  pm_blk=$(sed -n 's/^    "pm_uninstall_blocked": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  v_ok=$(sed -n 's/^    "vault_ok": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  boot_src=$(sed -n 's/^    "boot_id_source": "\([^"]*\)".*/\1/p' "$STATUS" 2>/dev/null | head -1)
  dp=$(timeout 20 dumpsys device_policy </dev/null 2>/dev/null)
  has_admin=$(printf '%s\n' "$dp" | grep -q "GuardAdminReceiver" && echo yes || echo no)
  has_do=$(printf '%s\n' "$dp" | grep -q "Device Owner:.*$APP" && echo yes || echo no)
  ess_bad=""
  for p in com.whatsapp com.android.vending com.termux; do
    if installed 0 "$p" && suspended 0 "$p"; then ess_bad="$ess_bad $p"; fi
  done
  st=PASS
  printf '%s' "$h_get" | grep -q 'blocked=true' || st=FAIL
  [ "$pm_blk" = true ] && [ "$v_ok" = true ] && [ "$boot_src" = kernel_boot_id ] && [ "$has_admin" = yes ] && [ "$has_do" = no ] && [ -z "$ess_bad" ] || st=FAIL
  result B14-REBOOT-PERSIST "$st" 0 "blockUninstall=true, GuardAdmin, cofre AEAD e essenciais preservados após reboot" \
    "helper=$h_get pm_blk=${pm_blk:-none} admin=$has_admin device_owner=$has_do vault_ok=${v_ok:-none} boot=${boot_src:-none} essential_suspended=${ess_bad:-none}"
}

test_recognized() { [ "$(det_field test_profile_recognized)" = true ]; }

epoch_gt() {
  e_now=$(sed -n 's/^    "install_epoch": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  v_now=$(sed -n 's/^    "vault_ok": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  [ "$v_now" = true ] && [ "${e_now:-0}" -gt "$1" ] 2>/dev/null
}

a10_vault_cold_restore() {
  CUR=$RES
  step "A10 restauração autenticada a frio do cofre AEAD (simulação segura sem desinstalar)"
  am broadcast -f 32 -n "$APP/.HarnessReceiver" -a "$ACT_ADD_PROFILE" --es profile "$TEST_PROFILE" </dev/null >/dev/null 2>&1
  wait_for 20 test_recognized >/dev/null
  reconcile; sleep 2
  de_dir=/data/user_de/0/$APP/files
  dev0=$(jget device_id)
  ep0=$(sed -n 's/^    "install_epoch": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  prof0=$(sed -n 's/^    "profiles": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  dating0=$(grep -q '"DATING"' "$STATUS" 2>/dev/null && echo yes || echo no)
  v0=$(sed -n 's/^    "vault_ok": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  if ! test_recognized; then
    result A10-VAULT-COLD-RESTORE INCONCLUSIVE 0 "perfil sintético reconhecido antes da simulação" "test_recognized=no" "pré-condição"
    return
  fi
  if [ "$v0" != true ] || [ -z "$dev0" ] || [ -z "$ep0" ]; then
    result A10-VAULT-COLD-RESTORE INCONCLUSIVE 0 "cofre AEAD íntegro antes da simulação" "vault_ok=${v0:-none} dev=${dev0:-empty} ep=${ep0:-empty}" "pré-condição"
    return
  fi
  # Cópia de segurança temporária antes de limpar apenas o estado local DE.
  rm -rf "$WORK/safety-bak" && mkdir -p "$WORK/safety-bak"
  cp "$de_dir"/relapseguard-state*.json "$WORK/safety-bak/" 2>/dev/null || true
  am force-stop "$APP" </dev/null >/dev/null 2>&1
  rm -f "$de_dir/relapseguard-state.json" "$de_dir/relapseguard-state.bak.json"
  reconcile
  lat=$(wait_for 25 epoch_gt "$ep0") || lat=0
  dev1=$(jget device_id)
  ep1=$(sed -n 's/^    "install_epoch": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  prof1=$(sed -n 's/^    "profiles": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  dating1=$(grep -q '"DATING"' "$STATUS" 2>/dev/null && echo yes || echo no)
  fault1=$(sed -n 's/^    "storage_fault": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  orphan1=$(sed -n 's/^    "post_reinstall_orphan_state": \([^,]*\).*/\1/p' "$STATUS" 2>/dev/null | head -1)
  rec1=$(det_field profile_recognition); test_recognized && lab1=yes || lab1=no
  st=PASS; why=""
  [ "$dev1" = "$dev0" ] && [ "${ep1:-0}" -gt "${ep0:-0}" ] 2>/dev/null && [ "$prof1" = "$prof0" ] && [ "$dating1" = "$dating0" ] && [ "$fault1" = false ] && [ "$orphan1" = false ] && [ "$lab1" = yes ] || st=FAIL
  case "$rec1" in
    VERIFIED|NO_PROFILES) ;;
    UNVERIFIED) [ "$st" = PASS ] && { st=INCONCLUSIVE; why="perfis antigos: cadastrar de novo no app para comprovar"; } ;;
    *) st=FAIL ;;
  esac
  if [ "$st" = FAIL ]; then
    # Recuperação automática da cópia de segurança em caso de falha.
    cp "$WORK/safety-bak"/relapseguard-state*.json "$de_dir/" 2>/dev/null || true
    reconcile; sleep 2
  fi
  rm -rf "$WORK/safety-bak"
  result A10-VAULT-COLD-RESTORE "$st" "$lat" "cofre AEAD restaura device_id, DATING e perfis que continuam reconhecidos, sem storage_fault" \
    "dev_match=$([ "$dev1" = "$dev0" ] && echo yes || echo no) epoch=${ep0}->${ep1:-none} profiles=${prof0}->${prof1:-none} dating=${dating0}->${dating1} fault=${fault1:-none} orphan=${orphan1:-none} test_recognized=$lab1 recognition=${rec1:-none}" "$why"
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
    b07cap) echo "B07-CTRL-DOWNGRADE B07-CTRL-CERT B07-LAT-cap B07-CONV B07-DOWNGRADE B07-CERT B07-CERT-D" ;;
    phcost) echo "B07-PHCOST-SETTINGS B07-PHCOST-fixture-u0-1 B07-PHCOST-fixture-all-1" ;;
    searchopen) echo "C04-SEARCH-OPEN-1 C04-SEARCH-OPEN-2" ;;
    search) echo "C04-SEARCH-OPEN-1 C04-SEARCH-OPEN-2 C03-ENABLE C02-01 C02-PRIV C04-SEARCH C03-RESTORE" ;;
    lote1) echo "B1-01 B1-04 B3-01 B2-01 B2-01-reinstall B2-02s B2-03 B1-02 B3-02 B1-06 C03-ENABLE C02-01 C02-PRIV C04-NEG C04-HEADER C04-RESTORE C04-SEARCH C03-RESTORE" ;;
    detector) echo "C03-ENABLE C02-01 C02-PRIV C04-NEG C04-HEADER C04-RESTORE C04-SEARCH C03-RESTORE" ;;
    observe) echo "C03-REAL-FEED C03-REAL-SEARCH C03-REAL-HEADER C05-REAL-COMPOSE C03-REAL-INVALIDATE C03-REAL-NOACTION" ;;
    igdiag) echo "B13-A11Y-DROP B13-KILL B13-ESSENTIAL C03-REAL-FEED C03-REAL-SEARCH C03-REAL-HEADER C05-REAL-COMPOSE C03-REAL-INVALIDATE C03-REAL-NOACTION" ;;
    m1pend) echo "B1-06 B09-SESSION-COMMIT B09-SESSION-RESTORE" ;;
    m1m2close) echo "B09-SPLIT-COMMIT B09-SPLIT-RESTORE B04-U150-INSTALL B11-WEB-QUIC B11-WEB-QUIC-RESTORE B13-STORAGE-BAK" ;;
    localclose) echo "B04-U150-INSTALL B11-WEB-QUIC B11-WEB-QUIC-RESTORE A03-CLOCK-BOOTID B13-STORAGE-BAK" ;;
    b14a10) echo "B14-ADMIN-COEXIST A10-VAULT-OK B11-WEB-QUIC B11-WEB-QUIC-RESTORE" ;;
    b14pm) echo "B14-PM-BLOCK-LAB B14-SELF-PROTECTED" ;;
    a11ygate) echo "B13-A11Y-OPEN B13-A11Y-HEAL B13-A11Y-CLOSE" ;;
    b14a10close) echo "B13-BOOT-SERVICE B14-REBOOT-PERSIST A10-VAULT-COLD-RESTORE" ;;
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
    cat "$RES" "$WORK"/stage*.tsv 2>/dev/null | awk -F'\t' 'NR>1{printf ",\n"} {m=($7 ~ /^\{.*\}$/)?$7:"{}"; printf "    {\"id\": \"%s\", \"status\": \"%s\", \"latency_ms\": %s, \"expected\": \"%s\", \"observed\": \"%s\", \"reason\": \"%s\", \"metrics\": %s}", $1, $2, ($3==""?0:$3), $4, $5, $6, m}'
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
    run|regress|lote1|play|detector|observe|igdiag|m1pend|m1m2close|localclose|b14a10|b14pm|b14a10close|a11ygate|b07cap|phcost|searchopen|search) MODE=$mode ;;
    *) echo "uso: $0 [regress|a11ygate|b14a10close|b14pm|b14a10|localclose|m1m2close|igdiag|m1pend|b07cap|phcost|searchopen|search|lote1|run|play|detector|observe|preflight|cleanup]" >&2; return 64 ;;
  esac
  log "RelapseGuard harness · modo $MODE · relatório incremental em $OUT"
  step "preflight (somente leitura)"
  [ "$MODE" = b14a10close ] && b13_boot_snapshot
  preflight; pre=$?
  if [ $pre -ne 0 ]; then report; return $pre; fi
  if [ ! -f "$HERE/lab-target.apk" ] || [ ! -f "$HERE/lab-control.apk" ]; then log "fixtures ausentes"; report; return 1; fi
  prepare
  if [ "$MODE" = play ]; then play; cleanup; report; return; fi
  if [ "$MODE" = observe ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    observe; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = igdiag ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    b13_lifecycle; observe; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = m1pend ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    CUR=$RES; stage3; b09_session_commit; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = m1m2close ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    CUR=$RES; b09_split_commit; b04_u150_install; b11_web_quic; b13_storage_bak; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = localclose ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    CUR=$RES; b04_u150_install; b11_web_quic; a03_clock_bootid; b13_storage_bak; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = b14a10 ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    CUR=$RES; b14_admin_coexist; a10_vault_ok; b11_web_quic; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = b14pm ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    CUR=$RES; b14_pm_block_lab; b14_self_protected; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = a11ygate ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    a11y_gate; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  if [ "$MODE" = b14a10close ]; then
    real_session && { log "sessão real ativa"; report; return 2; }
    : > "$RES"; rm -f "$WORK"/stage*.tsv
    CUR=$RES; b13_boot_service; b14_reboot_persist; a10_vault_cold_restore; unreached; cleanup; report; log "concluído · relatório: $OUT"; return
  fi
  case "$MODE" in
    regress) stages="reg5 reg4s reg3" ;;
    b07cap) stages="reg5cap" ;;
    phcost) stages="phcost" ;;
    searchopen) stages="searchopen" ;;
    search) stages="searchopen reg4s" ;;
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
