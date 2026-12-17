# Handoff — continuidade a partir da `main`

Documento de transferência, escrito no encerramento do Lote 2 (17/12/2026), quando o PR #1 foi integrado à `main`. O documento não substitui o backlog: **`docs/BACKLOG.md` é a fonte única de planejamento e status**. Este arquivo explica onde está cada coisa, o que foi decidido, o que está aprovado fisicamente e o que não está.

## 1. Como continuar

1. Partir da `main` atualizada, numa **nova branch de desenvolvimento**. Não trabalhar direto na `main`.
2. Ler, nesta ordem: `docs/BACKLOG.md` (§1, §2, §3, §6, §8), `docs/threat-model.md` e depois este arquivo.
3. Atualizar só os IDs existentes no backlog (A/B/C/D/E/F/H). Os IDs de teste físico (B1-xx, B2-xx, B07-*, C0x-*) são outra numeração. A cada checkpoint, registrar estado, commit, evidência e bloqueador, e acrescentar uma linha no §7.
4. CI verde não muda nada para AP. AP exige evidência do aparelho enviada pelo usuário.
5. Não fazer merge nem publicar release estável sem autorização explícita.

## 2. Regras não negociáveis (resumo; texto integral no backlog §6 e no modelo de ameaça)

- **Repositório público:** só especificações técnicas sanitizadas, código e fixtures sintéticas. Nada de inventários reais, dados pessoais, logs privados, fotos com identificadores (serial, MAC, GPON) ou credenciais.
- **Assinatura:** a identidade e o package ID `io.github.igorcv88.relapseguard` são fixos. A assinatura é feita só no CI, com os secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` e `KEY_PASSWORD`, sem fallback de debug. Nunca versionar chave.
- **Aparelho:** não alterar root, bootloader, firmware, recovery, SELinux nem componentes gráficos. Sem reboot ou soft reboot automático e sem reiniciar o SurfaceFlinger.
- **Escopo de bloqueio:** não bloquear globalmente a Play Store, instaladores, domínios compartilhados ou toda a rede. Sem hooks genéricos invasivos, interceptação de TLS, persistência oculta, antidesinstalação irreversível ou monitoramento de terceiros. Preservar WhatsApp, telefonia, saúde, autenticação, trabalho e recuperação legítima.
- **Identificadores:** só IDs e domínios com evidência oficial ou observação local; nunca inventar.
- **Testes:** só com fixtures sintéticas (`io.github.igorcv88.relapseguard.lab.*`, `rg_lab_profile`, example.org/.net). Nada destrutivo em apps reais, nenhuma sessão real de 6 h na suíte e nenhum teste mutável durante sessão real. O harness não pode virar ferramenta de desativação.
- **Modelo de ameaça (R9):** o adversário é o próprio usuário em episódio de impulso. No Windows, a senha de administrador digitada numa interface convencional não basta para liberar. Liberação antecipada exige a passkey do custodiante (A07) ou a carência de 48 h. Nada de drivers de kernel, mudanças de boot chain ou mecanismos furtivos.
- **Licença:** todos os direitos reservados; forks permitidos só quando vinculados ao repositório oficial.

## 3. Arquitetura

```text
core/          Kotlin/JVM sem I/O: sessão (monotônica + hora de rede), política com carência de 48 h,
               protocolo v1, catálogo, ledger, cobertura, placeholder (montagem e assinatura v2),
               regras web, detector (perfis HMAC + RiskEngine), SyncCore (D05)
android/app    App: gatilho manual, Enforcer root (suspensão por usuário/pacote), watchdog por eventos
               (debounce 1,5 s), placeholders, abandono de download, cadeia iptables própria `rg_web`,
               ContextMonitor (Accessibility), HarnessReceiver (modo teste: 2/5/15 min), SyncClient (MQTT/TLS),
               status.json com decomposição de latência (ReconcileTiming)
android/fixture Fixtures sintéticas: target, control, controlv2, highver, impostor, social (diag de ciclo de vida)
catalog/       services.json versionado com fontes; só `official` é aplicado
protocol/      JSON Schema v1 e casos compartilhados (cases, envelope, recovery, sync) usados por Kotlin, Python e .NET
coordinator/   Python: envelope HMAC por dispositivo, registro SQLite, ponte MQTT, portal WebAuthn do custodiante,
               adaptador AdGuard Home (bloco gerenciado, $client seletivo), add-on HAOS
windows/       .NET 8: serviço rg-agent.exe (SDDL endurecido, hosts + URLBlocklist do Chrome, pipe com ACL),
               extensão MV3 + Native Messaging, harness PowerShell
device/android rg-harness.sh (protocolo 6), inventário, PoC de suspensão, template do placeholder
```

Fluxo do MVP multidispositivo (M3): o gatilho local aplica a proteção na hora, sem rede. O dispositivo publica um evento assinado em `rg/v1/<id>/up`. O coordenador valida o evento (seq estritamente crescente, janela de ±10 min, idempotência), mantém a sessão mais longa sem encurtar nenhuma e distribui `state`. Cada agente confirma com `receipt`. Estado remoto só acrescenta sessões; `end_sessions` só vale com concessão do custodiante verificada no próprio dispositivo.

## 4. Decisões registradas

- **D02 (inventário):** HAOS em Raspberry Pi 4, broker existente, sem DNS próprio, AdGuard não instalado, domínio próprio com proxy. Gateway Vivo MitraStar GPT-2742GX4X5; IPv6 não confirmado. Detalhes sanitizados em `docs/network-d06.md`.
- **D06:** cobertura de LAN via add-on AdGuard Home com regras por cliente (`$client`), sem bloqueio amplo. Capacidades do gateway a observar por checklist, sem presumir funções.
- **E01:** Windows 11 Home, Chrome, usuário com direitos de administrador. Serviço + extensão + IPC autenticado, sem driver; harness em PowerShell.
- **A07:** custodiante via passkey ES256 (Safari no iPhone), chave fixada em cada dispositivo na primeira vez. Troca de custodiante exige concessão do atual ou carência de 48 h.
- **B03/B07 (latência):** a instalação pelo PM leva ≈11 s, constante para `--user 0` e `--user all`, para fixture e placeholder. Nenhuma linha de verificação foi capturada, o que não exclui verificação interna. **Decisão:** limitação registrada; não alterar o escopo entre usuários nem desativar verificadores; investigação adiada para depois da consolidação do MVP.
- **C04:** o detector não muda por causa das falhas antigas de C04-SEARCH, que vinham do harness.

## 5. Aprovações físicas (aparelho de referência, Android 17 / SDK 37, KernelSU)

| Item | Evidência | Commit / protocolo |
|---|---|---|
| B01, B02, B06, A05 | suspensão, watchdog, placeholder de fixture ausente, assinatura | rodadas B1/B2 |
| B2-01 / B07 matriz | placeholder após remoção: convencional → VERSION_DOWNGRADE; `-d`, outro certificado e outro certificado com `-d` → UPDATE_INCOMPATIBLE; controles positivos; placeholder intacto | `f6fa9f1`, protocolo 6 (7 PASS) |
| C02, C03 (fixture), C04, C06 sintéticos | cadastro HMAC, privacidade, acessibilidade preservada/restaurada, cabeçalho (880 ms), negativo, busca (decisão 8 ms, enforcement 664 ms, total 1 000 ms) | `a0d2241`, `73cd615` |
| H01, H05 | integridade da build (hash/protocolo), parser do PM (`pm_parser=ok`), captura estruturada | `73cd615` |

Escopo: só fixtures sintéticas e usuário 0. Os estados exatos (AP, AP/PAR, PAR) estão no backlog.

## 6. Ainda **não** validado fisicamente (preservar estes estados)

- **Android:**
  - Instagram real (`observe`, C03);
  - ponto pré-envio (C05);
  - usuário 150 / Pasta Segura (B04; B1-06 sempre SKIP por `not_running`);
  - APKs reais/split e lojas (B09, B10);
  - web seletiva consolidada (B11);
  - catálogo aplicado à política real (B12);
  - robustez de lifecycle (B13);
  - política permanente combinada com temporária (B03);
  - sincronização MQTT no aparelho (D05).
- **Coordenador/LAN:** add-on HAOS instalado (D03/D04), AdGuard Home e gateway (D06–D08), validação integrada (D07, H06).
- **Windows:** E02–E07. O artefato e o harness estão prontos; nada rodou em máquina real.
- **Recovery Authority (A07):** registro de passkey no Safari do iPhone, concessão verificada no Android e no Windows, carência de 48 h.
- **IA contextual:** F01–F06 (fase posterior; não bloqueia o MVP).
- **Revisão final de segurança e privacidade:** H07.

## 7. Limitações conhecidas

- Instalação do placeholder ≈11 s após a remoção do alvo (janela em que outra instalação concorrente não foi testada).
- Sem garantia contra root livre: o proprietário mantém o controle administrativo, por definição do produto.
- Coberturas aparecem como `NOT_SUPPORTED` no status em READY: é o rótulo de READY sem sessão, não falha (a confirmar ao revisar A08).
- Executável Windows sem assinatura de código: o SmartScreen pode alertar.
- `docs/recovery.md` (recuperação administrativa com comandos root) **não é público**: está no `.gitignore` por decisão do usuário e existe só em cópia local. Não recriar, resumir nem citar seus comandos em arquivos versionados. Versões antigas permanecem no histórico do Git até eventual reescrita autorizada.

## 8. Artefatos (CI, por commit)

| Artefato | Conteúdo |
|---|---|
| `RelapseGuard-signed-<sha>` | APK assinado, fixtures, `rg-harness.sh`, `build-info.txt` (versão, commit, hash, protocolo do harness) |
| `RelapseGuard-windows-<sha>` | `rg-agent.exe` win-x64 self-contained, extensão, `rg-harness.ps1`, `build-info.txt` |
| `relapseguard-coordinator-addon` | add-on HAOS empacotado |

Jobs do CI:
- **Core/Android:** testes do núcleo, Detekt, lint, release assinado, shellcheck, durações do harness × `ALLOWED_MINUTES` e lista do catálogo.
- **Windows:** casos compartilhados, publish cruzado e parse do harness.
- **Coordenador:** testes Python com `RG_REQUIRE_CRYPTO=1`.

O repositório usa objetos git SHA-256; o SourceLink do .NET está desativado por isso.

Comandos locais de verificação:

```sh
./gradlew :core:test detekt :app:lintDebug :app:assembleRelease :fixture:assembleDebug
(cd coordinator && RG_REQUIRE_CRYPTO=1 python3 -m unittest discover -s tests -t .)
dotnet test windows/tests/Core.Tests
shellcheck -s sh device/android/*.sh
```

## 9. Roteiros de validação

- **Android:** `docs/physical-testing.md`. Harness protocolo 6 com modos `regress`, `b07cap`, `phcost`, `searchopen`, `search`, `lote1`, `run`, `detector`, `observe`, `play`, `preflight` e `cleanup`. Não repetir casos aprovados; só regressão quando o código correspondente mudar.
- **Windows:** `docs/windows.md` (instalação como administrador, harness PowerShell, fora de sessão real).
- **LAN/HA:** `docs/network-d06.md` (AdGuard Home e checklist do gateway; D07 agrupada depois das validações isoladas).
- **Custódia:** `docs/threat-model.md` §A07 e o portal em `coordinator/relapseguard/web/`.
- **Recuperação administrativa:** procedimento local do proprietário (fora do Git); o fluxo público é o do custodiante (A07) e da carência de 48 h.

## 10. Próxima ordem sugerida (do backlog §8)

1. Windows: instalar o artefato e rodar `rg-harness.ps1` (E07).
2. Home Assistant: instalar o add-on e conferir o broker (D03/D04), depois o AdGuard Home (D06).
3. Recovery Authority (A07): passkey no iPhone, concessão no Android e no Windows.
4. Validação integrada D07/H06 (Android + Windows + LAN).
5. Android: `observe` com conta institucional pública (C03), C05 e B04 quando o usuário 150 estiver em execução.
