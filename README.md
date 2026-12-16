# RelapseGuard

Barreira voluntária e local de prevenção de recaída. Ao detectar contato com um perfil de risco conhecido ou intenção de aquisição no Instagram, ou mediante acionamento voluntário, inicia uma sessão `LOCKED` de duração pré-configurada (padrão 6 h) que bloqueia simultaneamente o Instagram e serviços de relacionamento, nos dispositivos configurados e na rede doméstica protegida. A sessão expira automaticamente. Não há botão cotidiano de desbloqueio. Reduções de proteção ficam sujeitas a uma carência de 48 h.

Não é diagnóstico, vigilância geral ou substituto de tratamento. Não promete bloqueio inquebrável: o proprietário mantém controle administrativo do aparelho e da recuperação.

## Estado

**Sessão B, etapa 0: sem validação física.** Nada neste repositório foi testado no aparelho de referência.

| Componente | Estado |
|---|---|
| `core/`: sessão, política, protocolo v1, catálogo, registro de alterações próprias, cobertura | Implementado, coberto por testes JVM |
| `catalog/services.json` | Semente; **todo identificador é `candidate`** e nunca é aplicado até ser verificado |
| `device/android/`: inventário só de leitura e PoC de suspensão | Escrito e verificado por shellcheck; **não executado em aparelho** |
| App Android (detector Accessibility, enforcer, UI) | Não iniciado; depende do inventário físico |
| Prevenção de download/instalação | Não iniciada; requer PoC no build real |
| Home Assistant, LAN, desktop, IA | Fases C a E |

O checkpoint atual e o próximo bloqueador estão em [docs/checkpoints.md](docs/checkpoints.md).

## Estrutura

```text
core/       Regras determinísticas em Kotlin/JVM, sem I/O (consumidas pelo app Android)
catalog/    ServiceCatalog versionado (categorias instagram e dating)
protocol/   JSON Schema do evento de sessão v1
device/     Scripts para o aparelho: inventário sanitizado e PoC de suspensão
docs/       Arquitetura, decisões e checkpoints
```

## Invariantes implementados em `core/`

- Gatilho local inicia sessão imediatamente, sem IA, rede ou coordenador.
- Gatilho repetido, retry ou duplicata durante `LOCKED` não prolonga nem encurta a sessão.
- Dentro do mesmo boot o tempo restante vem do relógio monotônico. Após reboot é reconciliado pelo relógio de parede, sem nunca crescer: relógio atrasado não cria sessão infinita. Relógio adiantado offline pode encurtar a sessão, e isso é uma limitação declarada.
- Evento remoto expirado não ressuscita. A mesma origem não encadeia sessões. Sessões distintas válidas coexistem e vale a maior, sem encurtar nenhuma.
- O escopo remoto é limitado ao que a política local pré-autoriza.
- O protocolo rejeita campos desconhecidos, de modo que nenhum conteúdo trafega por acréscimo.
- A restauração reverte somente suspensões registradas como próprias.
- Fallback pós-instalação é `DEGRADED`, nunca contado como veto de instalação.
- O catálogo rejeita colisões e domínios/pacotes de infraestrutura compartilhada (WhatsApp, Play Store, Google, Meta genérico, CDNs).

## Desenvolvimento

```sh
./gradlew test detekt
shellcheck -s sh device/android/*.sh
```

Requer JDK 21. A CI roda os mesmos passos em cada push e PR.

## Privacidade

Handles reais, mensagens, capturas, credenciais e inventários do aparelho nunca entram no Git, em issues, na CI ou em relatórios. Testes usam apenas dados sintéticos. Telemetria inexistente.

## Licença

Código disponível para consulta; **todos os direitos reservados**. Cópia, reprodução, adaptação ou incorporação exigem autorização prévia, expressa e por escrito. Fork apenas vinculado à rede do repositório oficial. Ver [LICENSE](LICENSE) e [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
