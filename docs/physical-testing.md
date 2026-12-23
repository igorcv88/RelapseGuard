# Roteiro de validação física · Android (protocolo 15)

Execução automática, sem ADB e sem reboot, com cerca de 12 min no `regress` (modos curtos: 1–6 min). Não toca apps reais e não usa sessão real. A matriz completa aprovada na rodada anterior não é repetida.

## Antes

1. Instale `RelapseGuard-<sha>.apk` do artefato de CI por cima da versão anterior. Mesma chave, mesmo package ID.
2. Abra o RelapseGuard uma vez.
3. **Não** inicie uma sessão real. Se houver uma ativa, o harness só faz a leitura e encerra.
4. Extraia o artefato em `/sdcard/Download/RelapseGuard-lab/`, substituindo os arquivos anteriores.
5. Opcional, para B1-06: deixe o perfil secundário (usuário 150) **em execução**, por exemplo abrindo e desbloqueando a Pasta Segura. Se ele estiver parado, B1-06 sai como `SKIP`.

## Executar (Termux)

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh"
```

Mantenha a tela desbloqueada. Não é preciso tocar em nada. Para retomar após interrupção, rode o mesmo comando.

## Rodada atual (protocolo 15, aprovada em 23/12)

| Modo | Duração | Preparo | Valida |
|---|---|---|---|
| `regress` | ~12 min | tela desbloqueada | B07, C02, C03, C04-SEARCH, B1-06 |
| `b14pm` | ~30 s | nenhum | bloqueio nativo de desinstalação, na fixture, e proteção do próprio app |
| `b14a10close` | ~45 s | reiniciar, esperar o root, aguardar 1 min sem abrir o app | serviço após reinício, persistência, restauração do cofre com perfis reconhecidos |
| `a11ygate` | ~1 min | tela desbloqueada, sem tocar | acessibilidade sob demanda, na fixture |

Harness e APK devem vir do mesmo artefato (`build_match=yes`). Depois de atualizar o app a partir de uma versão anterior a 23/12, digite cada perfil de novo em "Cadastrar perfil". Copie o relatório com outro nome antes de rodar o próximo modo. Não repita modos aprovados sem mudança no código correspondente.

Outros modos:

- `b07cap`, `phcost`, `searchopen`, `search`: modos curtos de rodadas anteriores (abaixo).
- `run`: matriz completa B1/B2 da rodada anterior.
- `detector`: só a etapa do detector.
- `observe`: detector no Instagram real, com 3 interações (abaixo).
- `cleanup`: remove só as fixtures.
- `play`: investigação de download (abaixo).

## Enviar

Somente `/sdcard/Download/RelapseGuard_Physical_Validation.json`. Ele não contém nomes, contas, mensagens ou logs.

## Rodada anterior (protocolo 7, aprovada): pendências funcionais M1 (`m1pend`: B04 usuário 150 + B09 commit de sessão)

1. Antes de executar, **abra e desbloqueie a Pasta Segura** (usuário 150) uma vez para deixá-la em execução (`user_150: running`).
2. No Termux, execute (~4 min, sem toque, sem sessão real):
   ```sh
   su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh m1pend"
   ```
   Valida:
   - `B1-06-u0` / `B1-06-u150` / `B1-06-restore` (B04): suspensão, reversão por evento/reconciliação e restauração no usuário 0 e no usuário 150.
   - `B09-SESSION-COMMIT` / `B09-SESSION-RESTORE` (B09): commit de sessão `PackageInstaller` **sem `--pkg`** (usando `lab-highver.apk`) recusado pelo placeholder, com placeholder intacto e removido após expiração.
3. Envie `/sdcard/Download/RelapseGuard_Physical_Validation.json`.

## Rodada anterior (protocolo 7, aprovada): diagnóstico agrupado `igdiag` (B13 + Instagram real)

Executa em uma única rodada, fora de sessão real e sem disparar restrições reais no Instagram:
1. **Automatizado (sem toque, ~3 min):** `B13-A11Y-DROP` (queda de acessibilidade detectada no `status.json`), `B13-KILL` (`kill -9` durante teste sintético de 2 min na fixture `lab.target`, preservando suspensão e recuperando o processo) e `B13-ESSENTIAL` (serviços essenciais preservados).
2. **Interativo no Instagram real (5 passos curtos, ~2 min):** informa em tempo de execução uma conta pública institucional/de marca (nunca pessoa, nunca gravada em arquivo ou log). Coleta `C03-REAL-FEED`, `C03-REAL-SEARCH`, `C03-REAL-HEADER`, `C05-REAL-COMPOSE` (foco no compositor de DM sem digitar/enviar), `C03-REAL-INVALIDATE` (C06) e `C03-REAL-NOACTION`, com métricas estruturais sanitizadas (`ig_events`, `header_signals`, `text_events`, `search_signals`, `compose_signals`, `observed_header/search/compose`, `ig_root_mismatch`, `ig_empty_candidates`, `ig_nodes_limit_hit`, `context_invalidations`).

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh igdiag"
```

Ao final, envie `/sdcard/Download/RelapseGuard_Physical_Validation.json`.

## Rodada anterior (`73cd615` / `f6fa9f1` validados): `b07cap` (já aprovado, não repetir)

Aprovados em `73cd615` e não repetidos: `searchopen`, `search` (C04-SEARCH), `phcost` (medição registrada), controles B07, H01/H05, C02/C03. Falta só a matriz B07, que não rodou porque o `b07cap` pedia uma sessão de 3 min, duração que o receptor não aceita (2, 5 ou 15). Agora usa 5 min e só prossegue com sessão de teste ativa na fixture alvo e alvo suspenso; senão registra a pré-condição na hora.

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh b07cap"       # ~8 min, sessão de teste de 5 min só da fixture
```

Fora de sessão real. Não é preciso tocar no aparelho.

Referência dos modos curtos:

| Modo | Casos | Critério |
|---|---|---|
| preflight (todos) | `pm_parser` | Autoteste do classificador de saída do PM no toybox do aparelho (`ok` ou lista de casos que falharam). Sem `ok`, nenhum caso B07 da matriz sai PASS |
| `b07cap` | B07-CTRL-DOWNGRADE, B07-CTRL-CERT | Controles positivos com códigos explícitos: v2=`success`, sem `-d`=`rejected:INSTALL_FAILED_VERSION_DOWNGRADE`, com `-d`=`success`, versão final `lab-1`; alvo e highver=`success`, versão final `lab-highver`. Evidência fraca → INCONCLUSIVE; contrária → FAIL |
| `b07cap` | B07-CONV, B07-DOWNGRADE, B07-CERT, B07-CERT-D | PASS só com `rejected` + código esperado + placeholder intacto + controle PASS. Placeholder trocado por versão de fixture → FAIL. `timeout`, `no_evidence`, `conflict`, código inesperado ou controle sem PASS → INCONCLUSIVE |
| `phcost` | B07-PHCOST-* (INFO) | Medição: tempo de `cmd package install` com `--user 0` e `--user all`, para o APK da fixture e para o placeholder em cache; leitura (sem alteração) de `verifier_*`; contagem de linhas de verificação do logcat na janela (só números) |
| `searchopen` | C04-SEARCH-OPEN-1/-2 | Fixture retomada, com foco de janela e campo de busca focado, comprovado pelo `files/diag` da própria fixture; senão INCONCLUSIVE com a classe (`am_start`, `sem_processo`, `processo_sem_diag`, `erro_inicializacao`, `criada_nao_retomada`, `retomada_e_pausada`, `sem_foco_de_janela`, `sem_foco_no_campo`) |
| `search` | C04-SEARCH-OPEN-*, C03-ENABLE, C02-01, C02-PRIV, C04-SEARCH, C03-RESTORE | Como em `regress`; precondição agora classificada como acima |

Captura (B07/C04): stdout, stderr e código de saída de cada `cmd package install` e `am start -W` ficam íntegros em `/data/local/tmp/rg-harness/ev/` e no campo estruturado `metrics` de cada resultado (sem truncamento). A classificação lê todas as linhas, usa `grep -E` (o `\|` em BRE não existe no regex do bionic) e distingue `success`, `rejected`, `timeout` (124/137/143), `conflict` e `no_evidence`. Latências (`B07-LAT-*`) trazem `timing_placeholder` completo em `metrics`.

## Modo `regress` (harness protocolo 6)

Mesma composição da rodada anterior, com a captura nova. Só usar se os modos curtos não bastarem.

| Caso | Critério |
|---|---|
| B07-CTRL-*, B07-CONV/DOWNGRADE/CERT/CERT-D | Como em `b07cap` |
| B07-LAT-cold / -warm | Latência por fase, com `timing_placeholder` em `metrics` |
| C03-ENABLE, C02-01, C02-PRIV, C04-SEARCH, C03-RESTORE | Detector, com precondição classificada |
| B1-06 | Só com o perfil secundário em execução; senão `SKIP` |

O modo `lote1` repete a matriz completa da rodada anterior, se necessário.

A identidade do placeholder (PH-ID, aprovada) fica no modo `run`.

Windows: ver `docs/windows.md` (harness PowerShell, ~4 min). Coordenador/LAN: validação integrada D07 depois das validações isoladas (`docs/network-d06.md`).

Durante a etapa do detector a tela muda sozinha (fixture abrindo e voltando ao início). Não toque no aparelho.

O progresso aparece desde o início, com timestamp. Comandos que podem bloquear têm timeout. O relatório é gravado após cada caso.

A verificação do catálogo não roda mais no aparelho: foi feita no ambiente de desenvolvimento com fontes oficiais.

## Modo `observe` (opcional, três interações)

Verifica o que o detector enxerga na **versão real** do Instagram, sem nenhuma ação:

1. O harness pede um usuário de uma **conta pública de marca ou instituição** (não uma pessoa, nunca um perfil que você cadastrou como real). Ele vira perfil de teste. Perfil de teste no Instagram real só é contado.
2. Role o feed por 20 s: nenhuma correspondência esperada (C03-REAL-FEED).
3. Busque o usuário sem abrir o perfil (C03-REAL-SEARCH).
4. Abra o perfil (C03-REAL-HEADER).
5. Conferido ao fim: nenhuma sessão nem suspensão (C03-REAL-NOACTION). Perfil de teste removido e lista de acessibilidade restaurada.

O nome digitado não vai para o relatório nem para logs.

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh observe"
```

## Modo `play` (opcional, uma interação)

O modo `play` investiga se a Play Store ainda **baixa** um app quando existe placeholder. Recusar a instalação no commit não equivale a impedir o download.

Como funciona:

1. Usa como pacote de teste um app Google que **não** está instalado: Tradutor, Keep, Fit ou Authenticator.
2. Instala o placeholder e abre a ficha.
3. Pede que você diga qual botão aparece. Se aparecer "Instalar", toque nele.
4. Mede as sessões de instalação criadas.

O resultado é sempre `INCONCLUSIVE` (observação), e o placeholder é removido ao fim.

## Modo curto `localclose` (protocolo 9, ~3–4 min)

Fecha exclusivamente as pendências locais restantes do Android sem repetir `B09-SPLIT`, `b07cap`, `phcost` nem testes do Instagram já aprovados:

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh localclose"
```

Casos executados:
- `B04-U150-INSTALL`: testa projeção/instalação e suspensão na Pasta Segura (destrave a Pasta Segura antes de executar).
- `B11-WEB-QUIC` + `B11-WEB-QUIC-RESTORE`: valida regras `rg_web` (IPv4/IPv6 + fallback seletivo UDP 443 por UID) e remoção seletiva de `example.org` preservando o bloqueio permanente `DATING` quando ativo.
- `A03-CLOCK-BOOTID`: confirma `boot_id_source=kernel_boot_id`, `exact_alarm=true`, `battery_exempt=true`, `storage_fault=false` e `agent_mode=ACTIVE`.
- `B13-STORAGE-BAK`: confirma integridade do backup de estado e preservação de serviços essenciais.

## Modo consolidado `m1m2close` (protocolo 8)

Valida em uma única execução curta os itens novos sem repetir matrizes já aprovadas (`b07cap`/`phcost`):

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh m1m2close"
```

Casos executados:
- `B09-SPLIT-COMMIT`: sessão multi-APK (`lab-target.apk` + `lab-target-split.apk`) recusada pelo placeholder antes do commit, seguida de remoção na expiração (`B09-SPLIT-RESTORE`).
- `B04-U150-INSTALL`: se o usuário 150 (Pasta Segura) estiver em execução, testa projeção/instalação e suspensão da fixture no usuário 150 e registra o comportamento real do container Knox.
- `B11-WEB-QUIC`: verifica regras `rg_web` (IPv4/IPv6), fallback seletivo de UDP 443 restrito aos UIDs de navegadores instalados, recusa de `example.org`, preservação de `example.com` e limpeza completa na restauração.
- `B13-STORAGE-BAK`: verifica integridade da cópia de segurança do estado e preservação de serviços essenciais.

## Limites conhecidos

- **Web (B11):** filtragem seletiva por domínio na camada monitorada (sem interceptação TLS nem bloqueio amplo de IPs compartilhados); a cobertura WEB é declarada como parcial (`DEGRADED`).
- **Domínios curtos:** a regra de subdomínio casa a substring `.dominio` no SNI.
- **Detector (C03–C05):** depende dos metadados estruturais expostos pela acessibilidade na versão instalada do Instagram. Diferencia reconhecimento antecipado do compositor (`ContextKind.COMPOSE`), acionamento da proteção e intervenção atômica anterior ao envio (esta última não é garantida sem mecanismo de interceptação no app alvo). Indisponibilidade do serviço de acessibilidade aparece na UI e no `status.json`.
- **Download (B10):** sessões do PackageInstaller que declaram um pacote bloqueado são abandonadas assim que aparecem; transferência anterior à abertura da sessão ou sem declaração do pacote mantém `DOWNLOAD` como parcial (`DEGRADED`).
