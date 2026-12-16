# RelapseGuard

Barreira voluntária e local de prevenção de recaída. Ao detectar contato com um perfil de risco conhecido ou intenção de aquisição no Instagram, ou mediante acionamento voluntário, inicia uma sessão `LOCKED` de duração pré-configurada (padrão 6 h) que bloqueia simultaneamente o Instagram e serviços de relacionamento, nos dispositivos configurados e na rede doméstica protegida. A sessão expira automaticamente. Não há botão cotidiano de desbloqueio. Reduções de proteção ficam sujeitas a uma carência de 48 h.

Não é diagnóstico, vigilância geral ou substituto de tratamento. Não promete bloqueio inquebrável: o proprietário mantém controle administrativo do aparelho e da recuperação.

## Estado

**Sessão B1.1/B2: watchdog independente da UI, cobertura de perfis e barreira de instalação por placeholder, aguardando validação física pelo harness (`docs/physical-testing.md`). B1.2/B3: correção de eventos, identidade do placeholder por certificado e bloqueio web por nome de host em validação.** B1: A suspensão nativa via KernelSU foi aprovada fisicamente com um app de teste. O app em si ainda não foi testado no aparelho.

| Componente | Estado |
|---|---|
| `core/`: sessão, política, protocolo v1, catálogo, registro de alterações próprias, cobertura | Implementado, coberto por testes JVM |
| `catalog/services.json` | Semente; **todo identificador é `candidate`** e nunca é aplicado até ser verificado |
| `device/android/`: inventário só de leitura e PoC de suspensão | Executados no aparelho; inventário corrigido após falsos negativos |
| `android/app`: gatilho manual, enforcer root, watchdog, expiração/reboot, modo de teste, UI mínima | Implementado; **não validado no aparelho** |
| Detector Accessibility e perfis conhecidos | Próxima rodada, após a validação do enforcer |
| Prevenção de download/instalação | Não iniciada; requer PoC no build real |
| Home Assistant, LAN, desktop, IA | Fases C a E |

O checkpoint atual e o próximo bloqueador estão em [docs/checkpoints.md](docs/checkpoints.md).

## Estrutura

```text
core/       Regras determinísticas em Kotlin/JVM, sem I/O (consumidas pelo app Android)
android/    App Android (módulo :app)
catalog/    ServiceCatalog versionado (categorias instagram e dating)
protocol/   JSON Schema do evento de sessão v1
device/     Scripts para o aparelho: inventário sanitizado e PoC de suspensão
docs/       Arquitetura, decisões e checkpoints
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
./gradlew :core:test detekt :app:lintDebug :app:assembleDebug
shellcheck -s sh device/android/*.sh
```

Requer JDK 21 e Android SDK 36. A CI roda os mesmos passos em cada push e PR e publica o APK de debug por 3 dias. Recuperação administrativa: [docs/recovery.md](docs/recovery.md).

## Privacidade

Handles reais, mensagens, capturas, credenciais e inventários do aparelho nunca entram no Git, em issues, na CI ou em relatórios. Testes usam apenas dados sintéticos. Telemetria inexistente.

## Licença

Código disponível para consulta; **todos os direitos reservados**. Cópia, reprodução, adaptação ou incorporação exigem autorização prévia, expressa e por escrito. Fork apenas vinculado à rede do repositório oficial. Ver [LICENSE](LICENSE) e [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
