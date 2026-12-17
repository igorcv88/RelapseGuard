# RelapseGuard — Backlog mestre

Referência única e permanente de planejamento e status. Os IDs (A/B/C/D/E/F/H) são estáveis e não se confundem com os IDs de teste físico (B1-xx, B2-xx, B3-xx, C0x-xx). A cada checkpoint atualizar: estado, commit, evidência e bloqueador. Versão sanitizada para o repositório público: sem inventário do aparelho, dados pessoais ou logs.

**Baseline do plano:** 16/12/2026, PR #1, HEAD `ae936dd`. **Última atualização:** 17/12/2026, Lote 1 (ver §8).

## 1. Estado real e limites

- Aparelho de referência: Android com root (KernelSU), bootloader bloqueado, Verified Boot verde, SELinux enforcing. Preservar esse ambiente; nenhuma alteração de boot chain, SELinux ou recovery.
- Existem: núcleo, assinatura persistente, app Android, suspensão, watchdog, placeholders, PoC de rede, harness físico, detector determinístico de perfis (Lote 1) e o contrato v1 com implementação de referência em Python. Não existem ainda: integração HA, agente Windows, classificador semântico.
- Última evidência física (`ae936dd`): 8 PASS / 1 FAIL / 1 SKIP; detalhes em `docs/checkpoints.md`. O FAIL de B2-01 foi atribuído a leitura prematura do status (corrigido no harness, a confirmar).
- Sem validação de proteção contra root livre, garantia de interrupção pré-envio, download ou cobertura web completa. A recuperação administrativa legítima permanece acessível. PoC sintético não aprova serviços reais.

## 2. Estados, prioridades e marcos

Estados: **AP** = aprovado fisicamente no escopo indicado; **IMP** = implementado, sem aprovação física suficiente; **PAR** = parcial/PoC com limitação ou evidência inconclusiva; **PEND** = não implementado ou não demonstrado; **BLOQ** = depende de informação/decisão essencial. Uma tarefa não muda para AP por CI verde. Documentação e testes exclusivamente JVM podem ser concluídos por revisão/CI sem teste físico quando não dependem de dispositivo. P0 = necessário ao marco correspondente ou segurança; P1 = necessário à cobertura completa do produto; P2 = opcional/pós-MVP. Prioridade não determina abertura de sessão nova.

| Marco | Entrega | Gate (critério para encerrar) | Estado |
|---|---|---|---|
| M0 | Fundação + suspensão manual | Core testado, APK assinado, suspensão/restauração e boot observados | Base aprovada; pendências em M1 |
| M1 | Android manual utilizável | Catálogo real verificado; execução, instalação, rede e estado de cobertura testados; recuperação e regressões; download seletivo implementado ou limitação explícita | Em andamento |
| M2 | Android automático | Detector determinístico de perfis/contexto e gatilho integrado; latência e falsos positivos medidos em laboratório; limite pré-envio explícito | Implementado; validação física pendente |
| M3 | MVP multidispositivo | HA coordena agentes; Android e Windows aplicam localmente; LAN autorizada validada; expiração e sincronização offline/reconexão testadas | Pendente |
| M4 | IA contextual e consolidação | Provedor escolhido com benchmark sintético, fallback determinístico, UI e segurança final, validação física | Pendente |

M1/M2 podem compartilhar a mesma build e sessão física. M3 começa pelo contrato e adaptadores que independem do ambiente enquanto se obtêm dados do HA/Windows. M4 não atrasa o MVP determinístico. Gate não permite declarar concluída capacidade explicitamente não suportada: aceite de limitação pelo usuário é distinto de implementação.

## 3. Backlog mestre

### A — Fundação, estado e operação (M0/M1)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| A01 | P0 | AP/IMP | Inventário físico root, PM, perfis, boot e AICore instalado; evidências existentes; AICore inferência fica em F01 | — |
| A02 | P0 | IMP | Motor determinístico, sessão 6 h (4/6/8/12/24 h), política, carência 48 h, duplicatas e eventos expirados; testes JVM e integração real. Não prolongar por duplicata/gatilho na sessão **17/12:** Contrato v1 agora fecha a duração nas durações da política (teste sintético só 2/5/15 min). | — |
| A03 | P0 | PAR | Countdown monotônico + hora confiável, boot offline e carência. Boot da suspensão observado; integridade do prazo e carência em falhas ainda não completamente medidos | A02 |
| A04 | P0 | AP/PAR | Ledger prévio de suspensão e reconciliação; preservação de suspensão alheia aprovada; falhas de armazenamento, observação inconclusiva e recuperação de intenção pendente ainda exigem cobertura | A02 |
| A05 | P0 | AP | CI, assinatura fixa com secrets sem prefixo RG_, verificação de certificado, checksum e artefatos temporários; atualização in-place | — |
| A06 | P1 | IMP | Retry limitado do Gradle apenas para erros transitórios Maven; preservar erro real e não ocultar falhas **17/12:** Retry só para erros de dependência; `set +e` corrigido (o `-e` do Actions abortava o laço). Comprovação automática depende de um 429 real. | A05 |
| A07 | P0 | PAR | Recuperação administrativa explícita, inclusive falha de app/chave/ledger, sem perda de dados de terceiros. Documentação existe; testar com fixtures, sem automatizar desativação real | A03,A04 |
| A08 | P0 | IMP | Diagnóstico do estado de saúde, falhas de enforcer e reconciliação; distinguir indisponibilidade de ausência; mostrar cobertura real e não prometer inviolabilidade **17/12:** `status.json` com blocos `health` (alarme exato, isenção de bateria), `events`, `detector`, `web`, `download`; UI de saúde com fallback de perfis declarado. Sem validação física. | A02,A04 |
| A09 | P1 | IMP | Privacidade: nenhum conteúdo, identificadores reais, credenciais ou logs pessoais no Git/CI; validar também nos novos módulos **17/12:** Detector: só resumo HMAC (chave AndroidKeyStore) e rótulo mascarado; harness verifica ausência do nome em claro (C02-PRIV). | Todos |

### B — Enforcement Android (M1)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| B01 | P0 | AP | Suspensão por usuário/package via KernelSU; bloqueio de abertura sem processo, expiração e retorno à normalidade; preservar dados | A04 |
| B02 | P0 | AP | Watchdog em segundo plano e reconciliação por evento no user 0: 2,22 s. Recuperação por restart observada separadamente. Regressão só quando código relevante mudar | B01 |
| B03 | P0 | PAR | Política permanente e temporária: serviço contínuo implementado, teste combinado ainda não feito. Expirar sessão não remove restrição permanente; aplicar alterações futuras após carência | A02,B02 |
| B04 | P0 | PAR | Perfis/clones: usuário 150 não testado; registro efetivo own_user. Medir perfil ativo e inativo, instalação e reconciliação; declarar fallback quando não houver eventos **17/12:** Fallback sem eventos de outros perfis declarado na UI (A08). Usuário 150 segue não testado; B1-06 no `regress` exige o perfil em execução. | B02 |
| B05 | P0 | IMP | Catálogo curado: verificar IDs/título/desenvolvedor e domínios em fontes oficiais fora do harness; incluir Taimi e demais serviços de relacionamento relevantes; variantes e sites/web apps; sem CDNs amplas **17/12:** 19/20 pacotes `official` (ficha da Play: título, desenvolvedor, ID), inclusive Taimi `com.takimi.android`; LOVOO `candidate`. 21 domínios `official`; `cdninstagram.com`, `instagr.am`, `planetromeo.com`, `romeo.com`, `lovoo.com` `candidate`. Fontes em `catalog/services.json` (`bf6ac82`). | — |
| B06 | P0 | AP | Placeholder de fixture inicialmente ausente: geração no aparelho, recusa de instalação e remoção automática aprovadas | A04 |
| B07 | P0 | PAR | Placeholder após remoção do alvo: recusa de reinstalação e commit aprovadas, identidade/status inconclusivos. Sincronizar harness e comprovar certificado + ledger + publicação posterior; medir janela **17/12:** H02 implementado (`bf6ac82`); aguarda B2-01 físico. | B06,H02 |
| B08 | P0 | AP/PAR | Identidade de placeholder: impostor preservado fisicamente; verificar identidade novamente no ponto de remoção e recuperar chave/estado de forma segura | B06,A07 |
| B09 | P0 | PAR | Instalação local e por sessão: commit de fixture aprovado (uma base). Split real/APKM/XAPK, Galaxy Store, Play Store, variantes e perfis ainda não comprovados. Sem desinstalar apps reais | B05,B07,B04 |
| B10 | P0 | IMP | Download seletivo: verificar ponto de controle por produto na Play Store e outros canais aplicáveis, sem bloquear loja/CDN inteira. Medir início/transferência, commit e execução separadamente; se inviável, documentar **17/12:** Sessão do PackageInstaller com `appPackageName` bloqueado é abandonada (callback + varredura); `DOWNLOAD` no máximo `DEGRADED`. B2-02s no `regress`; modo `play` opcional verifica se a Play Store declara o pacote (`bf6ac82`). | B05 |
| B11 | P0 | PAR | Web/rede: xt_string TLS sintético aprovado e restauração comprovada. Consolidar solução seletiva e medir cobertura IPv4/IPv6, Wi-Fi/móvel, DNS/navegadores/protocolos atuais, conexões existentes, sem MITM nem bloqueio compartilhado; declarar limitações **17/12:** PoC `xt_string` mantido (SNI/DNS claro; QUIC/ECH não cobertos). Sem mudança neste lote. | B05 |
| B12 | P0 | PAR | Aplicar catálogo verificado a política real; confirmação explícita de opção permanente; teste controlado de serviços e controles não alvo, sem iniciar sessão longa automaticamente **17/12:** O código já aplica IDs e domínios `official` à política real. Falta o teste controlado com serviço real, que depende de decisão do usuário (não é automatizado). | B03,B05,B07,B11 |
| B13 | P0 | PAR | Robustez de lifecycle: serviço/processo, perda de privilégios, indisponibilidade, reinício, restauração de regras próprias e proteção essencial. Sem mecanismos ocultos ou irreversíveis; custódia voluntária opcional | A07,A08,B02 |

### C — Detecção, gatilhos e interface Android (M2)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| C01 | P0 | IMP | Gatilho manual integrado: modo teste aprovado; sessão real e cobertura por categoria a validar após B12 | A02,B12 |
| C02 | P0 | IMP | Cadastro local protegido de perfis conhecidos, normalização exata, ID estável quando legitimamente observável, edição sob política de carência; sem exibir identificadores em logs/notificações **17/12:** Núcleo (`3f04752`): normalização exata, `ProfileRegistry` só com resumo + rótulo mascarado, remoção de perfil real sob carência de 48 h, teste imediata. App (`2f8a70f`): HMAC-SHA256 com chave não exportável do AndroidKeyStore; cadastro e remoção na UI. | A02,A09 |
| C03 | P0 | IMP | ContextMonitor Accessibility com escopo Instagram; identificar pesquisa/perfil/conversa/composição em fixture e versão real; ignorar contexto alheio; medir latência; não assumir interceptação atômica **17/12:** `ContextMonitor` (Accessibility) restrito a Instagram + fixture social: rótulos do quarto superior (perfil/conversa) e campo focado (busca); nenhum texto persistido ou logado. Versão real do Instagram: modo `observe` (perfil de teste só conta, sem ação). | C02 |
| C04 | P0 | IMP | RiskEngine determinístico: correspondência inequívoca de perfil/contexto, deduplicação, gatilho imediato, integração ao Enforcer; controle negativo clínico/educativo e atividade comum, sem palavra isolada como regra **17/12:** `RiskEngine`: correspondência exata, dedupe por perfil+janela (60 s), gatilho real → `RISK_TRIGGER/KNOWN_PROFILE`; teste → sessão de 2 min só na fixture social; perfil de teste em app real → `Observed` (sem ação). Volta à tela inicial no gatilho. | C02,C03,A02 |
| C05 | P1 | PEND | Ponto de controle antes de ação de envio: validar observação vs interrupção real; LSPosed estreito somente se indispensável e compatível; nenhuma mensagem real em testes | C03,C04 |
| C06 | P0 | IMP | Detecção e proteção sem IA, offline, outras entradas/teclados; mudança de contexto invalida veredito anterior **17/12:** Determinístico, offline, sem IA; busca lida por `TYPE_VIEW_TEXT_CHANGED` (independe do teclado); janela/tipo diferente não herda veredito. | C04 |
| C07 | P0 | PAR | UI existente: ampliar configuração, duração, proteção permanente explícita, carência, countdown, saúde/cobertura por capacidade, mensagens de erro e recuperação; não ter botão normal de cancelamento antecipado **17/12:** UI: cadastro de perfis (rótulo mascarado), remoção com carência, estado do detector, ativação via root/atalho de acessibilidade, saúde (A08). Sem botão de cancelamento antecipado. | A02,A08,B12,C02 |
| C08 | P2 | PEND | OCR localizado ou GboardPatches opcional somente se evidência justificar; não dependência do MVP | C03,C05 |

### D — Home Assistant, protocolo e LAN (M3)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| D01 | P0 | IMP | Contrato v1 existente: validar escopo, versão, origem, IDs únicos, validade, prazo máximo, idempotência e compatibilidade entre linguagens; sem conteúdo privado **17/12:** Decoder estrito (tipos exatos, UTC `Z`, escopo sem repetição, chave duplicada recusada, durações fechadas) em Kotlin e Python (`coordinator/`), 38 casos compartilhados em `protocol/fixtures/v1/cases.json`; CI roda os dois. Fechável por CI. | A02 |
| D02 | P0 | BLOQ | Inventário HA/Raspberry Pi: tipo de instalação, broker/DNS, acesso remoto, router/gateway, IPv6 e escopo autorizado. Uma coleta curta; não inventar ambiente **17/12:** Coleta curta solicitada ao usuário no Lote 1. | — |
| D03 | P0 | PEND | Transporte autenticado (MQTT/HTTPS conforme ambiente), TLS, credenciais por agente/ACL, estado persistente, confirmação e health; não expor broker/admin livre | D01,D02 |
| D04 | P0 | PEND | Coordenador HA: eventos válidos, sessões concorrentes sem encurtar outra, replay/duplicata, expiração, reinício e recuperação; outbox com validade | D01,D03 |
| D05 | P0 | PEND | Cliente Android: aplicação local imediata sem HA, publicar evento, receber estado e confirmar; operação offline e reconciliação ao reconectar | D03,D04,A02 |
| D06 | P0 | PEND | Adaptador AdGuard/gateway seletivo: manter regras alheias, aplicar a segmento/dispositivos autorizados, restaurar alterações próprias; não confundir DNS com bloqueio universal | D02,D04,B05 |
| D07 | P0 | PEND | Validar LAN com dispositivo autorizado sem agente, entrada de novo dispositivo no segmento, gatilho Android em rede móvel, expiração e preservação de serviços essenciais | D05,D06 |
| D08 | P1 | PEND | Estado por dispositivo/capacidade: aplicado, pendente, offline, falhou; notificação opcional consentida sem dados pessoais | D04,D05,C07 |

### E — Windows e navegação desktop (M3)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| E01 | P0 | BLOQ | Confirmar versão Windows, navegadores utilizados, permissões administrativas e rede. Projetar contrato/testes genéricos enquanto isso **17/12:** Coleta curta solicitada ao usuário no Lote 1. | — |
| E02 | P0 | PEND | Agente Windows Service: estado local, prazo, política, autenticação, reconciliação e operação offline; instalação/uninstall e recuperação explícitas | D01,E01 |
| E03 | P0 | PEND | Enforcement seletivo por domínio/serviço e aplicações pertinentes, políticas de navegador quando cabíveis; evitar bloqueio IP compartilhado ou driver próprio; registrar limites | E02,B05 |
| E04 | P0 | PEND | Extensão de navegadores configurados, restrita a superfícies Instagram, URLs/SPAs/perfis/conversas; IPC Native Messaging autenticado e validação de mensagens | E01,C02,D01 |
| E05 | P0 | PEND | Gatilhos web determinísticos e acionamento manual no Windows; mesma política e integração local, sem depender de Android ou IA | E02,E04,C04 |
| E06 | P0 | PEND | Sincronização Windows–HA–Android, confirmação/expiração, rede externa e desconexão; clientes sem agente fora da cobertura explícita | E02,D04,D05 |
| E07 | P1 | PEND | Harness Windows automatizado: fixtures/domínios sintéticos, controle não alvo, UI só quando necessário, sessão privada/PWA/navegadores suportados e restauração | E03,E05,E06 |

### F — IA contextual (M4; PoC opcional sem bloquear M1–M3)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| F01 | P1 | PAR | AICore instalado; PoC curto de disponibilidade/modelo/inferência sintética em foreground e com Instagram foreground; bootloader bloqueado não prova suporte; não contornar restrições | A01 |
| F02 | P1 | PEND | Corpus sintético PT-BR com intenção, ambiguidade, negativos clínicos/educativos e avaliação separada; medir FP/FN e indisponibilidade | C04 |
| F03 | P1 | PEND | Benchmark mínimo de runtime local e 2–3 candidatos no máximo; medir latência fria/quente, RAM, bateria, térmica, parsing e qualidade; escolher suficiente | F01,F02 |
| F04 | P1 | PEND | Classificação contextual com schema, veredito associado ao contexto, timeout e fallback determinístico; saída não aciona shell nem muda regras | C04,F03 |
| F05 | P1 | PEND | Integração pré-envio quando comprovada, invalidar veredito antigo, sem fila de envio; diferenciar observação/interrupção/confirmação | C05,F04 |
| F06 | P2 | PEND | Provedor remoto/self-hosted opcional somente após avaliação de privacidade, custo, termos, consentimento e credenciais; sem conteúdo pessoal em serviço que o use para treinamento | F03,F04 |

### H — Validação, consolidação e entrega (transversal)

| ID | Pri. | Estado | Tarefa e critério de aceite | Depende de |
|---|---|---|---|---|
| H01 | P0 | AP/PAR | Harness Termux com fixtures, relatório JSON, checkpoints e checksums; regressões físicas já comprovadas; manter isolamento **17/12:** Modos `regress`, `run`, `detector`, `observe`, `play`, `preflight`, `cleanup`. | A05 |
| H02 | P0 | IMP | Corrigir B2-01: aguardar status novo correlacionado ao evento, não apenas existência do placeholder. Separar prova do evento, identidade/ledger e efeito PM **17/12:** B2-01 espera status publicado após a remoção e confere identidade (marcador + certificado), ledger e eventos (`bf6ac82`). | B06,H01 |
| H03 | P0 | IMP | Remover catálogo do caminho padrão, progresso inicial/por etapa, timeouts, falha/skip explícitos, retomada por versão, limpeza verificada. Catálogo em tarefa independente **17/12:** Catálogo fora do aparelho; progresso com timestamp; timeouts; SKIP explícito para casos não alcançados; checkpoints por etapa; relatório incremental (`bf6ac82`). | H01 |
| H04 | P0 | PAR | Harness de M1: fixtures e controles para novas capacidades; testes caros já aprovados só regressão se mudança; cobertura real e perfis conforme disponibilidade **17/12:** `regress` agrupa as pendências de M1 (B2-01, B2-02s, B2-03, B1-04, B3, B1-06). | B03–B13,H02,H03 |
| H05 | P0 | IMP | Harness detector sintético: classificação/contexto, latência até bloqueio, sem enviar mensagens reais; integrar casos de proteção **17/12:** Etapa `reg4`/modo `detector`: C03-ENABLE, C02-01, C02-PRIV, C04-NEG, C04-HEADER (latência até suspensão), C04-RESTORE, C04-SEARCH, C03-RESTORE; modo `observe` para a versão real (C03-REAL-*). Validado só com stubs. | C03–C06,H04 |
| H06 | P0 | PEND | Harness integrado HA/Windows/LAN: evento, ACK, expiração, falhas de rede/energia/reconexão e preservação de estado/regras | D07,E07 |
| H07 | P0 | PEND | Revisão final de segurança/privacidade e recuperação voluntária; regressões, instalação, atualização e documentação; avaliar limitações remanescentes | A07–A09,H04–H06 |
| H08 | P0 | PAR | Atualizar README/PR/checkpoints, critérios de cobertura e limitações; release estável só após aprovação física e autorização explícita de merge **17/12:** README, checkpoints e descrição do PR atualizados no Lote 1. | H07 |

## 4. Ordem de execução: lotes, não novas sessões por tarefa

### Lote 1 — Android funcional + início de detecção (AGORA, Opus)

1. Corrigir H02/H03 e A06; B05 em paralelo lógico fora do aparelho. Não gastar nova instalação só para correção do harness.
2. Consolidar B03/B04/B07–B13. Usar evidência física existente e manter o PoC web enquanto evolui para solução seletiva. Investigar download sem prometer prevenção onde não houver mecanismo comprovado.
3. Implementar C02–C04/C06 e a integração com C07, sem esperar que cada pendência de rede seja resolvida para escrever código independente. C05 fica condicionada ao diagnóstico do detector. Preparar H04/H05 juntos.
4. Entregar checkpoint, CI e APK assinado com harness incremental. Uma sessão física agrupada: pendências anteriores + capacidades novas. Não forçar reboot, não usar contas/perfis reais no laboratório. Resultado físico fecha itens individualmente; falha pontual não impede trabalho independente.
5. Ao mesmo tempo, solicitar uma única coleta curta de D02/E01 quando útil; não parar Android por falta dela. Iniciar contrato D01 e testes de interoperabilidade sem scaffolding desnecessário.

### Lote 2 — HA + Windows + cobertura cruzada (Opus, mesma sessão se orçamento permitir)

D01–D08 e E01–E07. Primeiro contrato e coordenador, depois clientes Android/Windows, extensão e adaptador LAN. Componentes independentes podem avançar sem aguardar um ao outro; o teste integrado só ocorre com todos disponíveis. Entrega do MVP determinístico M3: gatilho manual e perfil conhecido, proteção local, propagação autenticada, restauração e status por capacidade. Agrupar em uma validação física integrada Android/PC/HA. Não obrigar IA ou serviço pago.

### Lote 3 — Revisão integrada e IA (após MVP ou bloqueador concreto)

F01 pode ser PoC oportunista. F02–F05 e H07/H08 depois de haver sistema determinístico funcional. F06 é opcional. Revisão de cobertura e arquitetura por Neon somente se o volume de problemas justificar nova contextualização; Carbon apenas para questões de alta complexidade concretas que tenham evidência e tentativas anteriores. Nenhuma troca de modelo automática.

## 5. Disciplina de trabalho e divisão de modelos

- Opus mantém responsabilidade de implementação e integração, incluindo Android, HA, Windows e IA básica. Aproveitar cache; abrir sessão nova apenas por limite real ou mudança ampla de objetivo.
- Neon: agrupar questões intermediárias de arquitetura/compatibilidade que mereçam revisão; entregar pacote curto de contexto, questões abertas e critérios. Não usar uma sessão separada para cada componente.
- Carbon: reservar para invariantes difíceis de segurança/concorrência, inconsistências não resolvidas e decisões de arquitetura de alto impacto. Encaminhar somente o problema isolado, código relevante, evidências e restrições. Sem conteúdo pessoal ou dump inteiro do repo.
- Ao encontrar bloqueio, registrar ID da tarefa, hipótese, evidência, decisão necessária; continuar tarefas independentes. Não confundir limitação inerente de root ou ausência de API com defeito de implementação. Não tentar tornar recuperação administrativa impossível.
- Work in progress: um lote principal de integração; checkpoints por componente com commits recuperáveis. Manter PR #1 aberto; novos PRs somente se separação de escopo/CI for útil e sem quebrar dependências. Não fazer merge ou publicar release estável sem autorização.
- Cada entrega atualiza este backlog (status, commit, evidência, bloqueador), PR e checkpoint. Não criar novos handoffs para cada falha; escrever adendo só quando houver mudança de requisito/decisão. Um status resumido por lote: concluído / validado / pendente / próxima ação humana.

## 6. Regras de validação e segurança não negociáveis

O harness é executado no dispositivo real, com fixtures sintéticas, preflight, checksums, progresso e relatório único em Download. Automatizar observação e ações de laboratório; pedir intervenção manual só quando a plataforma exigir. Não executar teste mutável durante sessão real. Nenhuma receita de contorno em serviços reais. Não fazer reboot automático, soft reboot ou restart de SurfaceFlinger. Agrupar teste de boot opcional apenas se propriedade nova exigir. Confirmar critérios positivos e negativos e limpeza, separar PASS/FAIL/SKIP/INCONCLUSIVE; CI não prova comportamento físico. Usar IDs de teste B1/B2/B3 existentes; acrescentar B4/C/D conforme necessário.

Preservar WhatsApp, telefonia, saúde, autenticação, trabalho e recuperação legítima; nenhuma alteração de boot chain, SELinux ou recovery, nenhum mecanismo furtivo, antidesinstalação irreversível, monitoramento de terceiros ou bloqueio amplo de serviços compartilhados. Restrições limitadas e consentidas, não diagnóstico clínico. A política é local-first e independente de IA; dados reais fora de Git e de relatórios. Custódia externa somente voluntária. Limitações explícitas de root, dispositivos externos, protocolos e agentes offline. Sem promessa de inviolabilidade.

## 7. Registro de checkpoints do Lote 1

| Data | Commit | Conteúdo | CI | Evidência física |
|---|---|---|---|---|
| 17/12/2026 | `bf6ac82` | H02, H03, A06, B05, B10 | verde (push após reexecução; PR verde) | pendente |
| 17/12/2026 | `3f04752` | C02/C04 núcleo; correção do retry (A06) | verde | — (JVM) |
| 17/12/2026 | `2f8a70f` | C02–C04/C06/C07/A08 no app; fixture social; harness H05 | build, assinatura e artefato ok; shellcheck falhou (SC2086), corrigido no checkpoint seguinte | pendente |
| 17/12/2026 | ver PR | D01 (Kotlin + Python, casos compartilhados), modo `observe`, backlog | ver PR | pendente |

## 8. Próximos passos

1. Sessão física agrupada (usuário): `regress` (B2-01, B2-02s, B2-03, B1-04, B3, B1-06 e detector C02–C04 na fixture social); opcional `observe` (3 interações no Instagram real, sem ação) e `play`.
2. Coleta curta D02/E01 (usuário), destrava D03–D08 e E02–E07.
3. Lote 2 sem depender da coleta: coordenador (D04) sobre `coordinator/` (registro de sessões, replay/duplicata, expiração, outbox) com testes; cliente Android de publicação (D05) atrás de uma interface de transporte.
4. B11: QUIC (UDP 443) recusado só para UIDs de navegadores durante restrição, avaliado como melhoria opcional; WEB permanece `DEGRADED`.
5. C05 depende do resultado do `observe` (o que o Accessibility vê na versão real).
