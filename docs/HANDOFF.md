# Handoff — continuidade a partir da `main`

Documento de transferência, atualizado em 23/12/2026, na integração dos PRs #3 a #6 à `main`. **`docs/BACKLOG.md` é a fonte única de planejamento e status**; este arquivo explica onde está cada coisa, o que foi decidido, o que está aprovado fisicamente e o que não está. Se divergirem, vale o backlog; se o backlog divergir do código, vale o código, e a divergência é um achado a registrar.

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
               regras web, detector (perfis HMAC + RiskEngine), SyncCore (D05), StateStore (estado persistido),
               cofre AEAD (A10)
android/app    App: gatilho manual, Enforcer root (suspensão por usuário/pacote), watchdog por eventos
               (debounce 1,5 s), placeholders, abandono de download, cadeia iptables própria `rg_web`,
               ContextMonitor (Accessibility) e DetectorGuard (liga a acessibilidade só com app monitorado
               aberto), HarnessReceiver (modo teste: 2/5/15 min), SyncClient (MQTT/TLS),
               status.json com decomposição de latência (ReconcileTiming)
android/fixture Fixtures sintéticas: target, control, controlv2, highver, impostor, social (diag de ciclo de vida)
catalog/       services.json versionado com fontes; só `official` é aplicado
protocol/      JSON Schema v1 e casos compartilhados (cases, envelope, recovery, sync) usados por Kotlin, Python e .NET
coordinator/   Python: envelope HMAC por dispositivo, registro SQLite, ponte MQTT, portal WebAuthn do custodiante,
               adaptador AdGuard Home (bloco gerenciado, $client seletivo), add-on HAOS
windows/       .NET 8: serviço rg-agent.exe (SDDL endurecido, hosts + URLBlocklist do Chrome, pipe com ACL),
               extensão MV3 + Native Messaging, harness PowerShell
device/android rg-harness.sh (protocolo 15), inventário, PoC de suspensão, template do placeholder
```

Fluxo do MVP multidispositivo (M3): o gatilho local aplica a proteção na hora, sem rede. O dispositivo publica um evento assinado em `rg/v1/<id>/up`. O coordenador valida o evento (seq estritamente crescente, janela de ±10 min, idempotência), mantém a sessão mais longa sem encurtar nenhuma e distribui `state`. Cada agente confirma com `receipt`. Estado remoto só acrescenta sessões; `end_sessions` só vale com concessão do custodiante verificada no próprio dispositivo.

## 4. Decisões registradas

- **D02 (inventário):** HAOS em Raspberry Pi 4, broker existente, sem DNS próprio, AdGuard não instalado, domínio próprio com proxy. Gateway Vivo MitraStar GPT-2742GX4X5; IPv6 não confirmado. Detalhes sanitizados em `docs/network-d06.md`.
- **D06:** cobertura de LAN via add-on AdGuard Home com regras por cliente (`$client`), sem bloqueio amplo. Capacidades do gateway a observar por checklist, sem presumir funções.
- **E01:** Windows 11 Home, Chrome, usuário com direitos de administrador. Serviço + extensão + IPC autenticado, sem driver; harness em PowerShell.
- **A07:** custodiante via passkey ES256 (Safari no iPhone), chave fixada em cada dispositivo na primeira vez. Troca de custodiante exige concessão do atual ou carência de 48 h.
- **B03/B07 (latência):** a instalação pelo PM leva ≈11 s, constante para `--user 0` e `--user all`, para fixture e placeholder. Nenhuma linha de verificação foi capturada, o que não exclui verificação interna. **Decisão:** limitação registrada; não alterar o escopo entre usuários nem desativar verificadores; investigação adiada para depois da consolidação do MVP.
- **Implantação de HA, AdGuard e MQTT, e IA (17/12):** suspensas por decisão do usuário. Código, testes e CI preservados. Só retomar a pedido dele.
- **Escopo do gatilho (23/12, decisão do usuário):** no gatilho, o Instagram é bloqueado por inteiro, inclusive o Direct, em todas as plataformas cobertas. Não há uso profissional ou urgente a preservar. Restrições de bateria do aparelho são efêmeras e não servem de premissa.
- **Sessão (23/12):** todo gatilho real inicia a sessão completa quando não há sessão protetora ativa; nunca prolonga uma existente.
- **Desativação do agente (23/12):** carência de 48 h, depois confirmação em até 24 h; sem ela, caduca. Confirmada durante sessão, vale ao fim dela, com teto de 24 h. As reduções de política seguem só com a carência de 48 h.
- **Primeira pessoa de confiança (23/12):** aceita com bloqueio permanente ligado; nesse caso vale após 48 h.
- **Estado ilegível (23/12):** nunca sobrescreve o último estado bom. Sem nenhuma fonte legível, o app recomeça restritivo e mantém a saída de 48 h.
- **C04:** o detector não muda por causa das falhas antigas de C04-SEARCH, que vinham do harness.

## 5. Aprovações físicas

Android 17 / SDK 37, KernelSU, e Windows 11 Home. Resumo; evidência por item em `docs/checkpoints.md`.

| Item | Evidência | Commit / protocolo |
|---|---|---|
| B01, B02, B06, A05 | suspensão, watchdog, placeholder, assinatura | rodadas B1/B2 |
| B07, B09 | matriz do placeholder com controles; commit de sessão e multi-APK; recusa de instalação real | `f6fa9f1`, `4825620`, `953daa1` |
| C02, C03, C04, C06 | fixture e Instagram real, sem falso positivo na rolagem; acionamento experimental de 2 min | `feb658a`, `953daa1` |
| B04, B11, B12, A03 | Pasta Segura, web/QUIC sintética, bloqueio permanente de relacionamento, relógio | `5d36687`, `f7363cc`, `953daa1` |
| B14 | bloqueio nativo de desinstalação e persistência após reinício | `428a98e`, `82dead5` |
| Regressão de 23/12 | `regress` + `b14pm`: 17 PASS, 0 FAIL, 1 SKIP | `82dead5`, protocolo 15 |
| B13, A10 | `b14a10close`: 3 PASS (serviço após reinício, restauração do cofre com perfis reconhecidos) | `82dead5`, protocolo 15 |
| C03/B13 | `a11ygate`: 3 PASS (acessibilidade sob demanda, na fixture) | `82dead5`, protocolo 15 |
| Windows E02–E05, E07 | aplicação local, reversão de alterações, extensão, gatilho por perfil sintético | `091fb06`, `aa80ea3` |

Os estados exatos (AP, AP/PAR, PAR) estão no backlog.

## 6. Ainda **não** validado fisicamente (preservar estes estados)

- **Android, só com testes automatizados:** sessão completa por gatilho real nesta versão, confirmação de desativação, primeira pessoa de confiança sob restrição e recuperação de estado ilegível.
- **Android, sem exercício no aparelho:** root ausente por um período após o boot; acessibilidade sob demanda no Instagram real; reinstalação completa (A10); ponto pré-envio (C05); detector em perfil secundário; sincronização MQTT (D05).
- **Windows:** mudanças de 23/12 e sincronização (E06).
- **Coordenador/LAN:** add-on HAOS (D03/D04), AdGuard Home e gateway (D06–D08), validação integrada (D07, H06).
- **Autoridade de recuperação (A07):** passkey no Safari do iPhone e concessão verificada nos agentes.
- **IA contextual:** F01–F06 (fase posterior; não bloqueia o MVP).
- **Revisão final de segurança e privacidade:** H07.

## 7. Limitações conhecidas

- Instalação do placeholder ≈5 s após a remoção do alvo na rodada de 23/12 (≈11 s em 17/12); instalação concorrente nesse intervalo não foi testada.
- Sem garantia contra root livre: o proprietário mantém o controle administrativo, por definição do produto.
- Cobertura web e de download é parcial por desenho (`DEGRADED`); LAN aparece como `NOT_SUPPORTED` até o coordenador ser implantado.
- O módulo `android/app` não tem testes automatizados próprios: as regras ficam em `core/`, e a integração depende de lint e do harness.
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
./gradlew :core:test detekt :app:lintDebug :app:assembleRelease -PexperimentalE2e=true :fixture:assembleDebug
(cd coordinator && RG_REQUIRE_CRYPTO=1 python3 -m unittest discover -s tests -t .)
dotnet test windows/tests/Core.Tests
shellcheck -s sh device/android/*.sh
```

## 9. Roteiros de validação

- **Android:** `docs/physical-testing.md` (protocolo 15). Não repetir casos aprovados; só regressão quando o código correspondente mudar. Harness e APK sempre do mesmo artefato.
- **Windows:** `docs/windows.md` (instalação como administrador, harness PowerShell, fora de sessão real).
- **LAN/HA:** `docs/network-d06.md` (AdGuard Home e checklist do gateway; D07 agrupada depois das validações isoladas).
- **Custódia:** `docs/threat-model.md` §A07 e o portal em `coordinator/relapseguard/web/`.
- **Recuperação administrativa:** procedimento local do proprietário (fora do Git); o fluxo público é o do custodiante (A07) e da carência de 48 h.

## 10. Próxima ordem sugerida

A ordem completa está no backlog §8. Nenhum item abaixo está autorizado só por constar aqui.

1. Windows: instalar o artefato novo e repetir `rg-harness.ps1` (regressão das mudanças de 23/12).
2. Android: medir a acessibilidade sob demanda no Instagram real; rodar `b14a10close` se o root demorar a voltar em algum reinício.
3. Custódia (A07) e coordenador (D03/D04): só quando o usuário retomar a implantação. Antes, revisar o protocolo de cadastro e de concessão.
4. Validação integrada D07/H06 e, por último, build estável. Merge na `main` não é release.
