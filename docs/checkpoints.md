# Checkpoints

## Núcleo, Android e Windows — 23/12/2026 · invariantes de sessão, desativação, custódia e estado

**Origem:** revisão de código. Cada item é uma garantia; as regras do núcleo têm teste automatizado.

- **A02/C01/E02:** gatilho real, manual ou do detector, sempre inicia a sessão completa quando não há sessão protetora ativa. Continua sem prolongar uma sessão existente. Android e Windows.
- **A07/B14:** a carência de 48 h vencida abre uma confirmação de 24 h; sem ela o pedido caduca. Confirmado durante uma sessão, vale ao fim dela, com espera única e teto de 24 h. A concessão do custodiante não muda.
- **D05/E06:** a primeira configuração de sincronização é aceita com bloqueio permanente ligado. Nesse caso, a primeira pessoa de confiança passa a valer após 48 h. Troca e remoção seguem recusadas sob restrição.
- **A04/B13:** estado ilegível nunca é gravado por cima do último estado bom. Até a recuperação, o app opera com estado provisório restritivo. Sem nenhuma fonte legível, recomeça restritivo, guarda o conteúdo antigo à parte e mantém a saída de 48 h.
- **A10/C02:** cada perfil registra o verificador da chave que o gerou. O app informa se o reconhecimento está comprovado, pendente de confirmação ou se exige recadastro.

**Após atualizar:** perfis antigos aparecem como não comprovados. Digitar cada um de novo em "Cadastrar perfil" confirma sem duplicar.

**Evidência física (23/12, `0.5.0-exp`, protocolo 15, build do PR #6 com o conteúdo de `82dead5`, `build_match=yes`, `fixtures_left=0`):** `regress` + `b14pm`, **17 PASS / 0 FAIL / 1 SKIP**.
- Sem regressão em `B07` (controles, matriz e latência de ~5,0 s até o placeholder), `C02`, `C03`, `C04-SEARCH`, `B1-06-u0` e `B14-PM`. `profile_recognition=VERIFIED` no uso normal.
- `B1-06-u150` **SKIP**: usuário 150 não estava em execução e a fixture não foi instalada nele.
- `b14a10close` **3/3 PASS** (após reinício manual): `B13-BOOT-SERVICE` (serviço em primeiro plano, `root=true`, sem abrir o app), `B14-REBOOT-PERSIST` e `A10-VAULT-COLD-RESTORE` (`epoch 1->2`, `test_recognized=yes`, `recognition=VERIFIED`, `fault=false`).
- `a11ygate` **3/3 PASS**: `B13-A11Y-OPEN` 50 ms, `B13-A11Y-HEAL` 600 ms (`heals 0->1`), `B13-A11Y-CLOSE` 1 180 ms (demais serviços preservados).

**Não validado no aparelho:** gatilho real, confirmação de desativação, custódia e estado ilegível (só testes automatizados); root ausente por um período após o boot (`missing_since=0` nesta rodada); acessibilidade sob demanda no Instagram real (usada a fixture social); reinstalação completa, em que a chave do aparelho se perde. Nada validado no Windows real.

## Android C03/B13 — 23/12/2026 · acessibilidade sob demanda e religação do detector

**Origem:** um app de terceiros recusava o aparelho com o detector ligado e a loja encerrou o RelapseGuard à força (registro de saída do sistema); com a acessibilidade desligada, o aviso sumiu (relato do usuário). O teste expôs falha maior: o interruptor de acessibilidade do sistema anulava a carência de 48 h do detector.

- `DetectorGuard` (no `WatchdogService`): liga a acessibilidade só com um app monitorado em primeiro plano, desliga ao sair e a religa se desligada por fora. Consulta o histórico de uso a cada 1 s, só com a tela ligada.
- Permissões concedidas uma vez via root (`WRITE_SECURE_SETTINGS`, acesso ao uso); depois valem também sem root. Sem observar o primeiro plano, a acessibilidade fica sempre ligada (falha fechada).
- O serviço passa a rodar também só pelo detector, quando há perfil cadastrado.
- Ao conectar com o app já aberto, a tela atual é lida uma vez.
- `disable_detector` (custodiante) passa a alterar a política; antes, nada impediria a religação.

**Limites:** primeiros instantes após abrir o app sem detector (medir em `B13-A11Y-OPEN`). Encerramento forçado do RelapseGuard ainda derruba tudo até ele ser aberto de novo.

**Validado depois:** `a11ygate` 3/3 PASS na fixture (23/12, entrada acima). Instagram real pendente.

## Android B13/A10 — 23/12/2026 · serviço e reaplicação quando o root não existe no boot

**Origem:** relato de uso (serviço não sobrevive ao reinício quando o root se perde e é obtido de novo depois). Causa física **não confirmada**: sem log do aparelho. Defeitos abaixo encontrados por leitura do código.

- `WatchdogService` não era `directBootAware`: o início no `LOCKED_BOOT_COMPLETED` era ignorado até o desbloqueio.
- O serviço só subia depois de todos os comandos root; a permissão de iniciar em segundo plano dada pelo boot podia expirar antes. Agora alarme e serviço são garantidos antes do root.
- O retorno do root não gera broadcast e só era percebido no alarme de 5 min. Agora há sondagem apenas enquanto o root falta: 15 s nas 20 primeiras tentativas, depois 60 s, em relógio de uptime (não acorda o aparelho).
- `RootGateway.run` lia a saída antes de avaliar o limite de tempo: um `su` travado prendia a thread única para sempre. O limite agora cobre a leitura.
- O cofre A10 era marcado como inicializado mesmo sem root. Quando o root voltava, a gravação reiniciava a geração e perdia os certificados históricos; após reinstalação, o estado novo sobrescrevia o do cofre. Agora só conta depois de lido, nada é gravado antes disso, e a restauração tardia soma sessões e bloqueio permanente locais.
- Broadcasts de boot e alarme são liberados em até 45 s (limite do sistema: 60 s).

**Validado depois:** `B13-BOOT-SERVICE` PASS (23/12, entrada acima). Root ausente por um período após o boot: não exercitado.

## Android B14/A10 (`dev/android-m1-closure`) — 18/12/2026 · bloqueio nativo `PackageManagerService` aprovado (`b14pm`, 2/2 PASS)

**Commits validados:** `f7363cc` (`b14a10`, run `50398461813`) e `428a98e` (`b14pm`, run `50406844852`, CI 3/3 verde).

**Evidência física (`0.5.0-exp`, `build_match=yes`, `fixtures_left=0`, `user_0=running`, `user_150=running`, `blocked=DATING`):**
- `b14a10` (`f7363cc`, protocolo 10): **4/4 PASS** (`B14-ADMIN-COEXIST`, `A10-VAULT-OK` `vault_ok=true gen=6 dir=700 key=600`, `B11-WEB-QUIC` 40 ms, `B11-WEB-QUIC-RESTORE` `test_domain_rules=0 test_curl_rc=0` preservando `DATING`).
- `b14pm` (`428a98e`, protocolo 11): **2/2 PASS** — `B14-PM-BLOCK-LAB` (`set(true)` → `Failure [DELETE_FAILED_OWNER_BLOCKED]`, `still=yes`; `set(false)` → `Success`, `gone=yes`) e `B14-SELF-PROTECTED` (`pm_uninstall_blocked=true`, `device_owner=no`, `essential_suspended=none`).
- Implementação preservada sem mecanismos redundantes de antidesinstalação; `context_monitor.xml` permanece restrito ao Instagram e `lab.social`.

**Próxima validação agrupada (`b14a10close`, protocolo 12):** persistência após reinício manual (`B14-REBOOT-PERSIST`) + restauração autenticada a frio do cofre AEAD (`A10-VAULT-COLD-RESTORE`, não destrutiva com cópia de segurança).

## Android M1 (`dev/android-m1-closure`) — 18/12/2026 · fechamento `localclose` (Pasta Segura `user 150` + `boot_id`) e Adendo P0 (`B14`/`A10`)

**Commit validado:** `5d36687` (`0.5.0-exp`, protocolo 9, CI verde nos 3 jobs, run `50393707077`).

**Evidência física (`localclose`, `user_150=running`, `blocked=DATING`, `build_match=yes`, `fixtures_left=0`):**
- `B04-U150-INSTALL` **PASS** (80 ms): `cmd package install-existing --user 150` projetou a fixture na Pasta Segura/Knox (`installed for user: 150`), placeholder presente em `user 0` e `user 150`, e suspensão efetiva no usuário 150 (`suspended150=yes`).
- `A03-CLOCK-BOOTID` **PASS**: `boot_id_source=kernel_boot_id`, `exact_alarm=true`, `battery_exempt=true`, `storage_fault=false`, `agent_mode=ACTIVE`.
- `B11-WEB-QUIC` **PASS** (30 ms): `v4=yes`, `v6=yes`, `quic_rules=1`, `quic_flag=true`, `example.org` recusado (`rc=6`), `example.com` preservado (`rc=0`).
- `B13-STORAGE-BAK` **PASS**: `backup_file=yes`, `backup_intact=true`, `essential_suspended=none`.
- `B11-WEB-QUIC-RESTORE` reportou `v4=dirty v6=dirty` por bug de 1 linha no harness (`jget blocked` não casava array JSON multi-linha com `"DATING"`, caindo no ramo que esperava `rg_web` ausente); corrigido em `rg-harness.sh`.

**Adendo P0 incluído no backlog (`B14` e `A10`):** proteção contra desinstalação direta do RelapseGuard e continuidade de estado pós-reinstalação (backup AEAD + tratamento de perda de chaves do AndroidKeyStore). Avaliação investigativa/arquitetural encaminhada ao Carbon antes de implementar mudanças administrativas.

## Android M1/M2 (`dev/android-m1-closure`) — 18/12/2026 · aprovação física `0.5.0-exp` (Instagram real E2E + Play Store/App Manager + `m1m2close`)

**Commit validado:** `953daa1` (`0.5.0-exp`, `versionCode=6`, CI verde nos 3 jobs, run `50378891270`).

**Feito.**
- Blocos C1–C8: `Countdown` soberano no mesmo boot (`elapsedRealtime` + `/proc/sys/kernel/random/boot_id`), `PolicyStore` com concorrência/cancelamento/carências universais de 48 h + `AgentLifecycle` (desativação voluntária local), `SurfaceClassifier` + `CandidateExtractor` anti-ambiguidade + modo experimental de 2 min isolado por `BuildConfig.EXPERIMENTAL_E2E_BUILD` (com limpeza automática em builds estáveis), `Enforcer.mutate()` imediato, `StateRepository` com backup atômico `.bak.json` e modo fail-safe, catálogo v2 (23 serviços), `install-existing` para perfis secundários, par split-APK, fallback seletivo UDP 443 por UID de navegador e sanitização C6.

**Evidência física aprovada pelo proprietário (`0.5.0-exp`, Android 17 / SDK 37, `build_match=yes`, `fixtures_left=0`):**
- **Instagram real (modo experimental de 120 s):**
  - Exposição passiva ao perfil cadastrado durante a rolagem do feed → **PASS** (zero falsos positivos).
  - Abertura deliberada do perfil pelo feed → **PASS** (acionamento efetivo do bloqueio).
  - Pesquisa pelo username no Direct e abertura de conversa → **PASS** (acionamento efetivo do bloqueio; latência adicional ~1–2 s no Direct aceita pelo proprietário; sem otimizações desnecessárias nem LSPosed).
  - Expiração automática da sessão experimental de 120 s e restauração normal do Instagram → **PASS** (política permanente de relacionamento preservada).
- **Instalação real de apps de relacionamento (`datingAlwaysBlocked` ativo):**
  - Tentativas de instalação pela Play Store e pelo App Manager recusadas/bloqueadas sem sucesso → **PASS** (estados visuais variáveis da Play Store não comprometeram a proteção e não motivam alteração na arquitetura de placeholders).
- **Harness `m1m2close` (protocolo 8):**
  - `B09-SPLIT-COMMIT` **PASS** (110 ms, `INSTALL_FAILED_VERSION_DOWNGRADE`, placeholder intacto) e `B09-SPLIT-RESTORE` **PASS**.
  - `B11-WEB-QUIC` **PASS** (40 ms, `v4=yes`, `v6=yes`, `quic_rules=1`, `quic_flag=true`, `example.org` recusado `rc=6`, `example.com` preservado `rc=0`).
  - `B13-STORAGE-BAK` **PASS** (`backup_file=yes`, `backup_intact=true`, `essential_suspended=none`).
  - `B04-U150-INSTALL` **SKIP** (`user_150=not_running`).
  - `B11-WEB-QUIC-RESTORE` acusou `v4=dirty v6=dirty` apenas por assert do harness quando `blocked=DATING` permanente está ativo (cadeia `rg_web` mantida para relacionamento); assert corrigido para o modo `localclose` (protocolo 9).
- *Nota operacional registrada:* erro pontual `"Android System keeps Stopping"` não se repetiu; mantido sem investigação aprofundada por poder ser coincidente com outros serviços simultâneos.

**Não validado / pendente (próxima rodada curta `localclose`, protocolo 9, sem repetir Instagram):**
- Reconhecimento independente do compositor (`DM_COMPOSER`) e interceptação atômica pré-envio (`C05` permanece `PAR`).
- `B04-U150-INSTALL` com Pasta Segura destravada, `B11-WEB-QUIC-RESTORE` seletivo preservando `DATING`, `A03-CLOCK-BOOTID`, e validação na UI de cancelamento de carência de 48 h e desativação voluntária local.

## Android M1 (`dev/android-m1-closure`) — 17/12/2026 · B08 remoção reconfirmada e B09 commit de sessão

**Commit:** `4825620` (CI verde nos 3 jobs, run `50131561963`).

**Feito.**
- `B08` (`Enforcer.kt`): reconfirmação de identidade (`PlaceholderIdentityCheck`, marcador + certificado) no ponto exato da remoção do placeholder.
- `B04` + `B09` (`rg-harness.sh`): modo curto `m1pend` agrupando `B1-06` (usuário 150) e `B09-SESSION-COMMIT` / `B09-SESSION-RESTORE` (sessão `PackageInstaller` sem `--pkg` com `lab-highver.apk`).

**Evidência física (`4825620`, protocolo 7, `build_match=yes`, com `user_150=running`):**
- `B1-06-u0` **PASS** (apply 80 ms, revert 2 370 ms, `cross_user=false` — confirma fallback `own_user` + alarme no Android 17/SDK 37).
- `B1-06-u150` **SKIP** (`not installed` — `cmd package install --user all` não instalou na Pasta Segura/Knox).
- `B1-06-restore` **PASS** (`still_suspended_users=[]`).
- `B09-SESSION-COMMIT` **PASS** (30–80 ms, `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, placeholder intacto).
- `B09-SESSION-RESTORE` **PASS** (remoção na expiração com reconfirmação B08).

## Android C02–C07 + B13 — 17/12/2026 · detector determinístico no Instagram real (`454.0.0.0.55`)

**Commits (`dev/m3-validation`):** `df9a202` (run `50119710187`), `775c84c` (run `50123053268`), `feb658a` (run `50127526456`). CI verde nos 3 jobs.

**Feito.**
- `ContextMonitor` + `context_monitor.xml`: `typeViewFocused`, `flagReportViewIds`, captura síncrona de `event.text`/`event.source` em `TYPE_VIEW_TEXT_CHANGED` (sem armazenar texto), `ContextKind.COMPOSE` (C05: foco no compositor de DM por `viewId` ou metade inferior da tela reavalia cabeçalho sem ler corpo de mensagem e sem LSPosed), exclusão de listas de conteúdo (`RecyclerView`/`ListView`/`GridView`/`HorizontalScrollView`, preservando `ViewPager`) na faixa superior `1/6` de `headerLabels`, `RiskEngine.invalidatePackage` (C06) e `onDestroy()` reportando desconexão imediatamente (B13).
- `A08`/`C07`: adicionado `CoverageStatus.IDLE` em `READY` (exibido como `"inativo (sem sessão)"` na UI em vez de `"não implementado"`), mais estado de conexão e desconexões do detector no cartão da UI.
- Harness protocolo 7 (`igdiag` + `observe` expandido com `C05-REAL-COMPOSE` e limpeza de `$RES` entre execuções): automação de `B13-A11Y-DROP`, `B13-KILL` (fixture sintética de 2 min) e `B13-ESSENTIAL`, mais métricas estruturais sanitizadas no Instagram real.
- `docs/BACKLOG.md` reorganizado: HA/AdGuard/MQTT (`D02–D08`, `E06`) e IA (`F01–F06`) suspensos temporariamente com código/CI preservados.

**Evidência física (aparelho de referência, Android 17 / SDK 37, Instagram `454.0.0.0.55`, `build_match=yes`):**
- **B13 (`df9a202`, `igdiag`):** 3 PASS / 0 FAIL (`B13-A11Y-DROP` `connected=false disconnects=0->1`; `B13-KILL` 12 860 ms `pid=15877->17542` suspensão preservada; `B13-ESSENTIAL` `suspended=none`).
- **Instagram real + C05 + A08 (`feb658a`, `observe`):** **6 PASS / 0 FAIL** (`C03-REAL-FEED` 204 eventos e 0 falsos positivos; `C03-REAL-SEARCH` `0->1`, 188 ms; `C03-REAL-HEADER` `0->1`, 199 ms; `C05-REAL-COMPOSE` `compose_signals 0->1`, `observed_compose 0->1`, `observed_header 1->3`, 205 ms; `C03-REAL-INVALIDATE` `2->4`, 169 ms; `C03-REAL-NOACTION` `flow=READY`, `suspended=no`, `triggers=0`; `coverage_EXECUTION/INSTALL/DOWNLOAD/WEB=IDLE`).

**Não validado:** outros teclados, B04 (usuário 150 em execução), B09–B12, e frentes suspensas (HAOS/AdGuard/MQTT/A07 físico/IA).

## M3 / Windows — 17/12/2026 · validação física Windows 11 Home (E02, E03, E07)

**Commits (`dev/m3-validation`):** `829e6a9` (incorporado da `ccr-10617433-93kfgu`), `44d6116`, `6918ff6`, `5d04e24`, `091fb06`. CI verde nos 3 jobs (run `50103347140`).

**Defeitos corrigidos a partir da validação física:**
- **IPC (`windows/src/Agent/Ipc.cs`, `44d6116`):** `rg-agent status` retornava vazio porque `Ipc.Call` usava `TokenImpersonationLevel.Identification` (insuficiente para `CheckTokenMembership` em `WindowsPrincipal.IsInRole`) e `Ipc.Handle` silenciava exceções sem flush/drain. Corrigido para `TokenImpersonationLevel.Impersonation`, `WindowsIdentity.GetCurrent(ifImpersonating: true)`, `FlushAsync`/`WaitForPipeDrain` e registro sanitizado de `last_ipc_error`.
- **Harness (`windows/harness/rg-harness.ps1`, protocolo 2, `6918ff6`/`5d04e24`/`091fb06`):** preflight rejeita JSON vazio de `status` (evita falso positivo de `@($null.blocked).Count == 1`); `W-HOSTS-RESOLVE` verifica `Resolve-DnsName` (`0.0.0.0`) e controle `example.org` (`GetAddrInfoW` retorna `WSANO_DATA` para `0.0.0.0` no Windows 11); `W-CHROME-POLICY` usa `--do-not-de-elevate` (evita *de-elevation* silenciosa do Chrome sob shell elevado) e testa `example.net` (RFC 2606) com `hosts` temporariamente removido, isolando `HKLM\SOFTWARE\Policies\Google\Chrome\URLBlocklist` (faixa `7701–7899`) e confirmando o controle `example.org`.

**Evidência física (`091fb06`, Windows 11 Home Single Language, protocolo 2, `build_match=true`):**
- Desinstalação limpa em `READY` (`uninstall exit=0`) e reinstalação (`install exit=0`).
- **10 PASS / 0 FAIL / 1 SKIP:** `W-SVC-STOP` (21 ms), `W-SVC-CONFIG` (`exit=5`), `W-KILL` (reinício em 5 598 ms), `W-APPLY` (36 ms), `W-HOSTS-RESOLVE` (`rdns=0.0.0.0`, controle `example.org` preservado), `W-UNINSTALL-GATE` (`exit=3`), `W-CHROME-POLICY` (`policy_only_blocked=True`, `hosts_present=False`, `ctrl_ok=True`), `W-TAMPER-HOSTS` (27 527 ms), `W-TAMPER-POLICY` (29 822 ms), `W-RESTORE` (90 148 ms). `W-EXTENSION` SKIP (`extension=unknown`).

**Evidência física E04/E05 (`aa80ea3`, suíte focada, Windows 11 Home):**
- Suporte a perfil sintético de teste (`profile-add-test rg_lab_*`, `IsTest=true` → 2 min em `example.net`, remoção imediata).
- **8 PASS / 0 FAIL:** `W-EXT-FILES-PRESERVED` (`missing=0` após atualização só do binário), `W-EXT-LIVE` (`pre=True`, reconexão pós-reinício em 29 234 ms), `W-NATIVE-BLOCKED` (75 ms), `W-NATIVE-ADMIN-DENY` (`uninstall`/`policy` → `error=cmd`), `W-PROFILE-PRIV` (rótulo mascarado `r•••••••• (14)`, sem vazamento no `status`/`state.json`), `W-EXT-CONTEXT-NEG`, `W-EXT-CONTEXT-POS` (243 ms, `hosts=True policy=True native_locked=True native_domains=example.net`), `W-PROFILE-TEST-CLEANUP` (`removed=True`, `profiles=0`, restauração `flow=READY`).

**Não validado:** sincronização MQTT com HAOS (E06/D05), concessão A07 `uninstall_agent` e passkey no Safari/iPhone, persistência após reinício real do Windows, add-on HAOS/AdGuard/gateway (D03–D08), validação integrada D07/H06 e pendências Android (C03 real, C05, B04 usuário 150).

## Lote 2 — 17/12/2026 · coordenador, custódia, LAN, sincronização Android e agente Windows

**Validação do Lote 1 (`a0d2241`).** 16 PASS / 1 FAIL (C04-SEARCH) / 1 SKIP (B1-06). Aprovados: B1-01 (80 ms), B1-04 (2 350 ms), B2-01 (13 740 + 1 670 ms), B2-01-reinstall, B2-02s (1 110 ms), B2-03, B1-02, B3-01, B3-02, C03-ENABLE, C02-01, C02-PRIV, C04-NEG, C04-HEADER (880 ms; decisão 158 ms, enforce 785 ms), C04-RESTORE, C03-RESTORE. Circunstância: o preflight registrou `0.2.0-b2` e hash divergente porque o harness começou durante a atualização; resultados aceitos e o preflight corrigido (H05).

**Feito.**
- `e5810d6`: H05 integridade (espera da atualização, hash, versão/protocolo, identidade no relatório); matriz B07 com controles e causa de recusa; tempo por fase da reconciliação; diagnóstico C04-SEARCH; D03 envelope; D04 coordenador.
- `1f37da5`: A07 autoridade de recuperação (passkey do custodiante verificada no dispositivo), portal compatível com Safari/iOS, ponte MQTT, add-on HAOS.
- `b0a4632`: D06 adaptador AdGuard Home; modelo de ameaça; backlog R8/R9.
- `b2d9c07`: D05 cliente Android (MQTT/TLS, AndroidKeyStore, estado só por acréscimo, recuperação no aparelho), 0.4.0-lote2.
- Este checkpoint: E02–E07 agente Windows (.NET 8), extensão MV3, Native Messaging, harness PowerShell; CI publica o pacote Windows.

**Decisões.**
- Quem controla o coordenador não libera nada: concessões são verificadas em cada dispositivo contra a passkey fixada; troca de custodiante só com concessão do atual ou 48 h.
- Estado remoto só acrescenta sessões; encerrar exige concessão ou prazo; `event_id` visto impede reativação.
- LAN: regras seletivas por cliente no AdGuard; sem clientes configurados, nada é aplicado.
- Windows: sem driver; senha de administrador não basta para parar/desinstalar; edição manual revertida e contada; limite de administrador declarado.

**Testes.** Gradle (core, detekt, lint, release, fixtures); Python 19 testes com `cryptography`; .NET 12 testes com os casos de Kotlin/Python; `shellcheck`; sintaxe do harness PowerShell e da extensão.

**Não validado.** Nada do Lote 2 no aparelho, no HA real, no gateway ou no Windows.

## Lote 1 — 17/12/2026 · detector de perfis, contrato v1 interoperável, backlog

Status por tarefa em [BACKLOG.md](BACKLOG.md). Commits: `3f04752`, `2f8a70f` e o checkpoint seguinte.

**Feito.**
- **C02 (perfis):** o usuário digitado vira HMAC-SHA256 com chave não exportável do AndroidKeyStore. O estado guarda só o resumo e um rótulo mascarado (`a… (5)`). A remoção de perfil real aguarda 48 h; a de perfil de teste é imediata. Cadastro na UI.
- **C03 (contexto):** `ContextMonitor` (Accessibility) restrito a `com.instagram.android`, `com.instagram.lite` e à fixture social. Lê só:
  - rótulos curtos do quarto superior da janela (cabeçalho de perfil/conversa);
  - o campo focado (busca).
  Nenhum texto é persistido, enviado ou registrado; só contadores e latências em `status.json`.
- **C04/C06 (risco):** correspondência exata e offline, sem IA.
  - perfil real em app real → volta à tela inicial e sessão `RISK_TRIGGER/KNOWN_PROFILE`;
  - perfil de teste na fixture → teste de 2 min só na fixture;
  - perfil de teste em app real → `Observed` (conta, sem ação);
  - dedupe de 60 s por perfil + janela + tipo.
- **C07/A08:** UI de perfis, detector e saúde. `status.json` ganhou os blocos `detector` e `health`.
- **D01:** decoder estrito em Kotlin e em Python (`coordinator/`), com 38 casos compartilhados (`protocol/fixtures/v1/cases.json`) executados pelos dois na CI. Regras:
  - tipos exatos;
  - UTC com `Z`;
  - escopo sem repetição;
  - chave duplicada recusada;
  - duração restrita às durações da política (teste sintético: 2/5/15 min).
  O JSON Schema foi alinhado.
- **Harness:**
  - etapa do detector no `regress` (e modo `detector`): ativa o serviço preservando a lista de acessibilidade do usuário e a restaura ao fim;
  - modo `observe` (opcional, 3 interações): valida o detector na versão real do Instagram com uma conta pública de marca escolhida na hora, só por contagem; o nome não entra no relatório.
  - sessão real passa a ser reconhecida como `LOCKED` sem pacote de teste.
- **CI:** job Python. O retry de dependências agora funciona (`set +e`).

**Limites.**
- O detector depende do que a Accessibility expõe na versão instalada do Instagram. Por isso o modo `observe` existe antes de qualquer afirmação.
- Não há interrupção pré-envio (C05).
- Um usuário pode desativar o serviço de acessibilidade; a UI e o `status.json` mostram isso.

**Pendente físico.** B2-01, B2-02s, B2-03, B1-04, B3, B1-06, C02–C04 (fixture) e, opcionalmente, `observe` e `play`.

## B2.1 — 17/12/2026 · catálogo verificado, download por sessão, harness robusto

**Evidência física** (`ae936dd`): 8 PASS, 1 FAIL, 1 SKIP. Aprovado:

- eventos (`PACKAGES_UNSUSPENDED` com `QUERY_ALL_PACKAGES`, 2,2 s);
- placeholder após remoção;
- recusa convencional e multipart;
- expiração;
- impostor preservado;
- TLS sintético por `xt_string` e remoção das regras.

O FAIL de B2-01 (`identity_ours=0`) era uma corrida no harness: o status foi lido antes de a reconciliação publicar. O usuário 150 segue não validado (inativo durante os testes).

**Feito.**
- Harness:
  - B2-01 espera um status publicado depois da operação e confere identidade, ledger e eventos;
  - progresso com timestamp desde o início e timeout em operações bloqueantes;
  - catálogo removido do aparelho.
- **Catálogo (fontes oficiais, 17/12/2026):**
  - 19 de 20 pacotes `official`, conferidos na ficha da Play (título, desenvolvedor, package ID), incluindo Taimi (`com.takimi.android`);
  - LOVOO segue `candidate`: desenvolvedor não confirmado;
  - domínios `official` por site oficial, documentação do desenvolvedor ou contato na ficha;
  - `cdninstagram.com`, `instagr.am`, `planetromeo.com`, `romeo.com` e `lovoo.com` seguem `candidate`.
- **Download:** `PackageInstaller.SessionCallback` mais varredura na reconciliação. Uma sessão com `appPackageName` bloqueado é abandonada via root (`cmd package install-abandon`). Cobertura `DEGRADED`.
- **CI:** até 3 tentativas, somente para falhas de resolução de dependências.
- **B3:** o PoC `xt_string` foi preservado. O encaminhamento da arquitetura web a outra sessão foi revogado; B11 continua no fluxo principal.

**Efeito real.** Com o catálogo verificado, uma sessão real passa a:

- instalar placeholders dos apps-alvo ausentes;
- aplicar regras web aos domínios oficiais das categorias bloqueadas;
- abandonar downloads desses pacotes.

**Não validado.** Tudo no aparelho, em especial:

- `install-create --pkg`;
- se a Play Store declara `appPackageName` ao criar a sessão (modo `play`);
- o perfil 150.

## B1.2 + B3 — 17/12/2026 · eventos, identidade do placeholder e web por nome de host

**Evidência física da rodada anterior** (APK `0435754`): 8 PASS, 2 FAIL, 4 SKIP.

- **FAIL:** B1-04 e B2-01.
- **Diagnóstico:** B2-05 só passou porque o reinício do serviço reconcilia. Nenhum evento do Package Manager chegou ao app. Causa provável: visibilidade de pacotes (Android 11+). Sem `QUERY_ALL_PACKAGES`, removida na B1, o sistema filtra `PACKAGE_*` e `PACKAGES_UNSUSPENDED` de pacotes invisíveis ao receptor.

**Feito.**
- `QUERY_ALL_PACKAGES` restaurada, com justificativa.
- Diagnóstico sanitizado em `status.json.events`: modo de registro (`all_users`/`own_user`), contagem por ação, latência do primeiro evento até a reconciliação e visibilidade.
- Fallback em sessão: 15 → 5 min. Eventos continuam sendo o mecanismo principal.
- Placeholder: identidade = marcador **e** certificado da chave AndroidKeyStore (`PlaceholderIdentityCheck`).
  - Marcador com outra assinatura é tratado como app real e nunca removido.
  - Leitura incompleta = inconclusivo, sem ação.
- B3: cadeia própria `rg_web` (iptables/ip6tables) com regras por nome (`WebRules`):
  - SNI TLS → RST;
  - DNS em texto claro → DROP.
  - Aplicada só a domínios verificados e ao domínio de teste RFC 2606.
  - Verificada por contagem de regras e salto; reaplicada se divergir; removida ao fim.
  - Cobertura WEB no máximo `DEGRADED` (QUIC/ECH).
- Catálogo:
  - 6 serviços de relacionamento adicionados como `candidate`;
  - o harness agora coleta título, desenvolvedor e hosts da ficha da Play.
- Harness `regress`:
  - pendências desta rodada, B3 e fixture impostora;
  - B1-01 exige ausência de processo;
  - não alcançados viram `SKIP` explícito.
  - Modo `play` para investigar download.

**Não validado.** Tudo no aparelho, em especial:

- que a visibilidade era a causa;
- `xt_string` disponível no kernel;
- `registerReceiverAsUser` em perfil secundário.

## B1.1 + B2 — 16/12/2026 · watchdog, perfis e barreira de instalação

**Feito.**

*B1.1*
- O watchdog roda fora da UI sempre que há restrição: sessão `LOCKED`, bloqueio permanente da política ou placeholders instalados. Antes, rodava só em `LOCKED`.
- Reinício `START_STICKY` com intent nula agora reconcilia.
- Novos eventos: `PACKAGE_REMOVED` e `PACKAGE_FULLY_REMOVED`.
- Política permanente: fallback de 15 min, antes 60.
- Observação marcada por pacote (`@@pkg`/`@@end`/`@@fail`):
  - pacote lido sem linha do usuário = ausente, tratado como livre;
  - leitura falha ou truncada = **inconclusiva**: não age, não resolve o ledger e marca cobertura `DEGRADED`.
- O inventário exclui perfis cuja listagem falhou, em vez de tratá-los como vazios.
- Perfis: com `INTERACT_ACROSS_USERS` concedida via root, o watchdog recebe eventos de todos os usuários. `registerReceiverAsUser(UserHandle.ALL)` é chamado por reflexão por não estar no SDK público. Se falhar, volta ao usuário 0 + alarme. O status informa o que está ativo.
- `status.json` sanitizado (DE) após cada reconciliação: fluxo, restante, cobertura, alvos, placeholders e latência.
- `HarnessReceiver` não exportado: só root alcança, e só inicia um teste curto ou reconcilia.

*B2*
- Placeholder de instalação: APK inerte com o package ID do alvo e versionCode `2^31−1`, assinado por uma chave AndroidKeyStore própria do aparelho e instalado em todos os perfis. O Package Manager recusa o app real **antes do commit** (assinatura incompatível/downgrade), seja por loja, APK local, split ou sessão.
  - Aplicado só a IDs `official`/`observed_local` e ao pacote de teste. Hoje o catálogo é todo `candidate`, logo instalação = `DEGRADED` para categorias reais.
  - Intenção persistida antes de instalar ou remover.
  - Remoção só quando o `versionName` é o marcador.
- Download, instalação e execução são separados:
  - download não é observável (`NOT_SUPPORTED`);
  - instalação vem do placeholder;
  - execução vem da suspensão, que também cobre o app já instalado ou instalado em outro perfil.
- Fixtures sintéticas `android/fixture` (`lab.target`, `lab.control`) e harness `device/android/rg-harness.sh` com relatório JSON único. Roteiro: `docs/physical-testing.md`.

**Decisões.**
- Placeholder em vez de hook no instalador: não exige LSPosed nem alterações de sistema, é reversível e visível, e falha fechado no PM.
- Sem bloqueio global de loja ou instalador. Apps não alvo instalam e atualizam normalmente (B2-04).
- Verificação de IDs do catálogo: o harness registra o HTTP da página pública da Play Store por ID e a presença local. A promoção de `candidate` exige essa evidência.

**Testes.** `:core:test` com o placeholder assinado e verificado por `ApkVerifier` e os planejadores. Detekt, compilação do app e fixtures. `shellcheck` e simulação do preflight e relatório do harness com stubs.

**Não validado.** Tudo no aparelho, em especial:
- assinatura apksig com chave AndroidKeyStore;
- `cmd package install --user all` do placeholder;
- recusa de reinstalação;
- `registerReceiverAsUser` sob a política de API oculta do Android 17;
- reinício do FGS após término forçado.

## B1 — 16/12/2026 · MVP Android de bloqueio manual privilegiado

**Evidência física recebida** (inventário e teste do usuário; arquivos fora do Git). SM-S938B, Android 17/API 37, One UI 9, build CP2A.260605.016, KernelSU 3.3.0 (UAPI 2), LSPosed 2.2.1, bootloader bloqueado, verified boot green, SELinux enforcing. `cmd package suspend/unsuspend` como root (`u:r:ksu:s0`) suspendeu e restaurou um app de teste, e o sistema exibiu "App isn't available … managed by root". Usuários 0 e 150. Instagram presente só no usuário 0.

**Feito.**
- `core/`:
  - `Countdown` substitui o relógio de parede em sessões e na carência. Conta o tempo monotônico no boot. Credita o tempo desligado só com hora confiável (`currentNetworkTimeClock`) e nunca aumenta o restante.
  - Ledger com intenção prévia (`beginSuspend/beginRestore` → persistir → executar → observar → `resolve`).
  - `ReconcilePlanner` com recusa de pacotes essenciais e de recuperação (`NeverSuspend`).
  - Parsers `PmOutput`, `StateCodec` e modo de teste (2/5/15 min, app único fora do catálogo, sem escopo de categorias).
- `android/app`:
  - Enforcer em thread única.
  - `RootGateway` com operações tipadas (inventário por usuário, observação via `dumpsys`, suspend/unsuspend em lote, appop de alarme exato). Não há API de shell genérico.
  - `WatchdogService`, serviço em primeiro plano apenas durante `LOCKED`, que reage a `PACKAGES_UNSUSPENDED`, `PACKAGE_ADDED`, `PACKAGE_REPLACED` e `PACKAGE_CHANGED` com debounce.
  - Alarme único monotônico (expiração ou 15 min) e reconciliação no boot (`LOCKED_BOOT_COMPLETED`).
  - UI com estado, cobertura por capacidade e por alvo, política e modo de teste.
- Inventário corrigido para presença por usuário via `cmd package list packages --user`, com correspondência exata e primeira ocorrência por usuário.
- CI publica o APK de debug por 3 dias e passa a rodar o lint do Android.

**Decisões.**
- Alvos do catálogo entram somente quando instalados com o package ID exato (observação local). Candidatos não instalados não geram ação, e download e instalação continuam fora do escopo.
- Sem hora confiável após reboot, o tempo desligado não conta: a sessão pode durar mais, nunca menos, e nunca é infinita. Isso resolve a pendência de relógio + reboot da etapa B0, sem depender do HA.
- Watchdog: eventos só do usuário 0. O usuário 150 é coberto pelo alarme de 15 min.
- Root suspende como "root": desinstalar o app não desfaz as suspensões (procedimento de recuperação local, fora do repositório público).

**Testes.** `:core:test` (JVM) e Detekt passando, `:app:assembleDebug` compilado. O lint do Android só roda na CI, porque o Maven limitou as requisições nesta máquina.

**Não validado.** Todo o app no aparelho.

**Sessão física única (ordem).**
1. Conceder root ao app no KernelSU Manager. Abrir o app e conferir "Root: disponível".
2. Modo de teste com o app InstallerX Revived (teste), 2 min. Verificar:
   - suspensão e diálogo ao abrir;
   - expiração automática;
   - abertura normal depois.
3. Teste de 15 min com reboot no meio. Verificar que a suspensão persiste e que o restante não encurta.
4. Watchdog: alteração externa de suspensão durante um teste deve ser revertida automaticamente em segundos no usuário 0, e verificada na cobertura periódica do perfil secundário (usuário 150) se o app estiver instalado lá.
5. Só então, sessão real (`Iniciar proteção agora`) e conferência de Instagram nos usuários presentes.


## B0 — 16/12/2026 · fundação determinística, sem aparelho

**Feito.** Licença, `core/` (sessão, política com carência, protocolo v1, catálogo e validador, ledger de alterações próprias, relatório de cobertura por capacidade), catálogo semente, JSON Schema, scripts de inventário e de PoC de suspensão, CI.

**Decisões.**
- Regras de sessão e política ficam em módulo JVM puro, sem I/O, para serem testáveis fora do aparelho e reutilizadas pelo app Android. O estado é imutável e persistível. O app futuro fornece `Now(wall, elapsedRealtime, boot_id)` e persiste `EngineState`.
- MVP: qualquer gatilho durante `LOCKED` é ignorado (`AlreadyLocked`), inclusive quando o bloqueio veio de outro nó. Isso evita extensão em cascata. Sessões vindas de nós desconectados são aceitas e coexistem.
- Reboot: `restante = âncora − (parede_agora − parede_âncora)`, limitado à âncora; com relógio para trás, conta zero de tempo desligado. Exige `tick()` no boot e periodicamente (sugestão: 1 min com sessão ativa).
- Catálogo: três níveis de evidência. `candidate` nunca é aplicado; `official` e `observed_local` exigem `sources` e `verified_on`. Os package IDs da semente vêm do handoff e de conhecimento prévio, não de verificação. Taimi está sem pacote.
- A carência de 48 h usa relógio de parede. Adiantar o relógio pode antecipar a redução. Mitigação futura: hora confiável via HA/NTP.

**Testes.** `./gradlew test detekt`: 30 testes JVM passando. `shellcheck -s sh device/android/*.sh`: limpo.

**Não validado.** Todo comportamento no aparelho: `pm suspend` sob KernelSU no One UI 9, persistência após reboot, cobertura de perfis 95/150/privado, formato do `dumpsys package` neste build, AICore.

**Próximo bloqueador: inventário físico (ação do usuário).**

```sh
python3 -I device/android/catalog-packages.py catalog/services.json > /tmp/packages.txt
adb push device/android/rg-inventory.sh /tmp/packages.txt /data/local/tmp/
adb shell su -c 'sh /data/local/tmp/rg-inventory.sh /data/local/tmp/packages.txt' > device.inventory.txt
```

Revisar o arquivo antes de compartilhar. Ele não contém serial, contas ou nomes de usuário, mas contém fingerprint do build e versões de apps. Não versionar (`*.inventory.txt` está no `.gitignore`).

Em seguida, PoC de suspensão com um **app sintético** (allowlist contendo só ele), na ordem `apply` → abrir o app → `reboot` → `status` → `restore`. Só depois repetir com o Instagram.

**Ordem após o inventário.**
1. App Android mínimo com enforcer, sendo o helper KernelSU uma operação tipada `suspend/unsuspend(user, pkg)`, sem shell genérico. Inclui gatilho manual e expiração/reboot usando `core`.
2. Detector Accessibility com perfil sintético. Depende do `versionCode` do Instagram e dos IDs de view observados.
3. PoC de instalação: app sintético A como "alvo", instalado via `pm install`, sessão `install-create` e instalador do sistema. Medir separadamente download, commit e primeira execução. Fallback pós-instalação = `DEGRADED`.
4. AICore: teste curto opcional, que não bloqueia.
