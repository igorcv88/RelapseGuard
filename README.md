# RelapseGuard

Barreira voluntária e local de prevenção de recaída. Ao detectar contato com um perfil de risco conhecido ou intenção de aquisição no Instagram, ou mediante acionamento voluntário, inicia uma sessão `LOCKED` de duração pré-configurada (padrão 6 h) que bloqueia simultaneamente o Instagram e serviços de relacionamento, nos dispositivos configurados e na rede doméstica protegida. A sessão expira automaticamente. Não há botão cotidiano de desbloqueio. Reduções de proteção ficam sujeitas a uma carência de 48 h.

Não é diagnóstico, vigilância geral ou substituto de tratamento. Não promete bloqueio inquebrável: o proprietário mantém controle administrativo do aparelho e da recuperação.

## Estado

Planejamento e status por tarefa: [docs/BACKLOG.md](docs/BACKLOG.md), a referência única. Continuidade: [docs/HANDOFF.md](docs/HANDOFF.md). Histórico e evidências: [docs/checkpoints.md](docs/checkpoints.md). Nada é declarado aprovado sem evidência física do aparelho.

| Componente | Estado |
|---|---|
| `core/`: sessão, política com carência, protocolo v1, catálogo, ledger, cobertura, placeholder, regras web, detector (perfis e motor de risco) | Implementado; testes JVM |
| `catalog/services.json` | 23 serviços (Instagram + 22 de relacionamento), 24 pacotes e 27 domínios `official`; 2 domínios `candidate` (nunca aplicados) |
| `android/app`: gatilho manual, enforcer root, watchdog por eventos, placeholders, abandono de download, regras web, modo de teste | Aprovado fisicamente nos escopos registrados (suspensão, instalação, web parcial, Pasta Segura, retorno após reinício, restauração do cofre); pendências no backlog |
| Detector Accessibility + perfis conhecidos (C02–C06) | Aprovado fisicamente no Instagram real `454.0.0.0.55`, inclusive o acionamento em modo experimental de 2 min. Acessibilidade sob demanda aprovada na fixture; no Instagram real, pendente. Ponto pré-envio (C05) parcial |
| `coordinator/`: protocolo v1, envelope autenticado, coordenador SQLite, portal da pessoa de confiança (passkey), ponte MQTT, adaptador AdGuard Home, add-on HAOS | Implementado e testado em CI; sem validação no HA real |
| Sincronização Android (MQTT/TLS) e autoridade de recuperação (A07) verificada no aparelho | Implementado; validação física pendente |
| `windows/`: serviço `rg-agent.exe`, `hosts` + política do Chrome, extensão MV3, Native Messaging, harness PowerShell | Aplicação local e extensão aprovadas fisicamente em 17/12; mudanças de 23/12 e sincronização só com testes automatizados |
| IA contextual | Fase posterior; não bloqueia o MVP determinístico |

## Estrutura

```text
core/         Regras determinísticas em Kotlin/JVM, sem I/O (consumidas pelo app Android)
android/      App Android (:app) e fixtures sintéticas do harness (:fixture)
catalog/      ServiceCatalog versionado com fontes (categorias instagram e dating)
protocol/     JSON Schema do evento de sessão v1 e casos de interoperabilidade
coordinator/  Coordenador (Python): registro, MQTT, portal de custódia, AdGuard, add-on HAOS
windows/      Agente Windows (.NET 8), extensão Chrome, harness PowerShell
device/       Harness físico Android (Termux, root) e scripts de inventário
docs/         Backlog, modelo de ameaça, checkpoints, roteiros físicos, rede e recuperação
```

## Invariantes implementados em `core/`

- Gatilho local inicia sessão imediatamente, sem IA, rede ou coordenador.
- Gatilho repetido, retry ou duplicata durante `LOCKED` não prolonga nem encurta a sessão.
- Sessão e carência de 48 h não dependem do relógio do sistema: contam o tempo monotônico e só creditam o tempo desligado com hora de rede. Sem ela, a sessão pode durar mais, nunca menos, e nunca é infinita.
- Evento remoto expirado não ressuscita. A mesma origem não encadeia sessões. Sessões distintas válidas coexistem e vale a maior, sem encurtar nenhuma.
- O escopo remoto é limitado ao que a política local pré-autoriza.
- O protocolo rejeita campos desconhecidos, de modo que nenhum conteúdo trafega por acréscimo.
- A restauração reverte somente suspensões registradas como próprias, com intenção gravada antes de cada ação.
- Pacotes essenciais e ferramentas de recuperação (KernelSU Manager, Termux, App Manager, Play Store, WhatsApp, telefonia) nunca são suspensos.
- Fallback pós-instalação é `DEGRADED`, nunca contado como veto de instalação.
- O catálogo rejeita colisões e domínios/pacotes de infraestrutura compartilhada (WhatsApp, Play Store, Google, Meta genérico, CDNs).

## Desenvolvimento

```sh
./gradlew :core:test detekt :app:lintDebug :app:assembleRelease :fixture:assembleDebug
(cd coordinator && python3 -m unittest discover -s tests -t .)   # requer o pacote cryptography
dotnet test windows/tests/Core.Tests && dotnet publish windows/src/Agent -c Release
shellcheck -s sh device/android/*.sh
```

Requer JDK 21, Android SDK 36, Python 3.11+ e .NET 8 SDK. Modelo de ameaça: [docs/threat-model.md](docs/threat-model.md). A CI roda os mesmos passos em cada push e PR e publica um APK temporário assinado com o harness e as fixtures. O procedimento de recuperação administrativa (com comandos root) não é publicado: fica fora do Git, em cópia local do proprietário.

## Privacidade

Handles reais, mensagens, capturas, credenciais e inventários do aparelho nunca entram no Git, em issues, na CI ou em relatórios. Testes usam apenas dados sintéticos. Telemetria inexistente.

## Licença

Código disponível para consulta; **todos os direitos reservados**. Cópia, reprodução, adaptação ou incorporação exigem autorização prévia, expressa e por escrito. Fork apenas vinculado à rede do repositório oficial. Ver [LICENSE](LICENSE) e [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
