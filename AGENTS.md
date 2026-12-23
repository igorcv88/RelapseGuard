# RelapseGuard: instruções para agentes

Proteção voluntária contra recaída: sessões temporárias que suspendem apps e filtram acesso em Android (root), Windows e LAN. Documentação, comentários e UI em pt-BR. O repositório é **público**.

## Onde está o contrato técnico

- `docs/BACKLOG.md`: fonte única de planejamento e status. Os IDs são estáveis; §6 traz as regras de validação e segurança.
- `docs/threat-model.md`: adversário, limites declarados e autoridade de recuperação (A07).
- `docs/HANDOFF.md`: arquitetura, decisões registradas, artefatos do CI. Consultar conforme a tarefa.
- `docs/physical-testing.md`, `docs/windows.md`, `docs/network-d06.md`: roteiros por plataforma.
- `protocol/`: esquema v1 e casos compartilhados por Kotlin, Python e .NET. Uma mudança de contrato vale para as três implementações.

## Invariantes de segurança e privacidade

- Nada de inventários reais, dados pessoais, mensagens, capturas, logs privados, credenciais ou identificadores de aparelho e rede no Git, no CI ou em PRs.
- `docs/recovery.md` é privado e ignorado pelo Git. Não recriar, resumir nem citar seus comandos. Também não documentar receitas de contorno.
- Package ID `io.github.igorcv88.relapseguard` e identidade de assinatura são fixos. Assinatura só no CI, sem fallback de debug; nunca versionar chave.
- Não alterar root, bootloader, cadeia de boot, firmware, recovery, SELinux ou componentes gráficos. Sem reboot, soft reboot ou reinício do SurfaceFlinger automáticos.
- Sem driver de kernel, mecanismo furtivo, persistência oculta, interceptação de TLS, monitoramento de terceiros ou antidesinstalação irreversível. A recuperação administrativa legítima permanece possível.

## Requisitos funcionais não negociáveis

- O adversário é o próprio usuário em episódio de impulso. Liberação antecipada exige concessão do custodiante, verificada **no dispositivo**, ou carência de 48 h. Senha de administrador não basta.
- Coordenador e estado remoto só acrescentam sessões e nunca encurtam uma; não são autoridade de liberação. `end_sessions` só vale com a concessão verificada.
- A aplicação é local e funciona sem rede e sem IA. Gatilho duplicado não prolonga a sessão.
- Bloqueio restrito aos alvos: nunca a Play Store, instaladores, domínios compartilhados ou a rede inteira. Preservar WhatsApp, telefonia, saúde, autenticação, trabalho e suspensões feitas por terceiros.
- IDs de pacote e domínios só com evidência oficial ou observação local. No catálogo, entradas `candidate` nunca são aplicadas.
- O que não puder ser impedido deve ser detectado e informado. Cobertura parcial aparece como parcial; não prometer inviolabilidade.

## Validação

- CI verde não aprova comportamento físico: o estado `AP` exige evidência do aparelho enviada pelo usuário. Separar PASS, FAIL, SKIP e INCONCLUSIVE.
- Testes usam só fixtures sintéticas (`io.github.igorcv88.relapseguard.lab.*`, `rg_lab_profile`, `example.org`/`.net`). Nenhum teste mutável durante sessão real; o harness não pode virar ferramenta de desativação.

```sh
./gradlew :core:test detekt :app:lintDebug :app:assembleRelease :fixture:assembleDebug
(cd coordinator && RG_REQUIRE_CRYPTO=1 python3 -m unittest discover -s tests -t .)
dotnet test windows/tests/Core.Tests
shellcheck -s sh device/android/*.sh
```

`assembleRelease` gera um APK sem assinatura; o CI assina depois, fora do Gradle. O Git deste repositório usa objetos SHA-256, o que quebra ferramentas que supõem SHA-1.

## Entrega

- Trabalhar em branch com PR, nunca direto na `main`. Merge e release estável só com autorização explícita.
- Ao fechar um checkpoint, atualizar no backlog os IDs existentes: estado, commit, evidência e bloqueador.
