# Roteiro de validação física · Lote 1 (B1.2/B2/B3 + detector)

Execução automática, sem ADB e sem reboot, com cerca de 12 min. Não toca apps reais e não usa sessão real. A matriz completa aprovada na rodada anterior não é repetida.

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

Outros modos:

- `run`: matriz completa B1/B2 da rodada anterior.
- `detector`: só a etapa do detector.
- `observe`: detector no Instagram real, com 3 interações (abaixo).
- `cleanup`: remove só as fixtures.
- `play`: investigação de download (abaixo).

## Enviar

Somente `/sdcard/Download/RelapseGuard_Physical_Validation.json`. Ele não contém nomes, contas, mensagens ou logs.

## Modo `regress` (padrão)

Uma etapa de cerca de 6 min, mais o perfil secundário se estiver ativo. Casos aprovados na rodada anterior não são repetidos, exceto os necessários como pré-condição.

| Caso | Critério |
|---|---|
| B1-01, B1-04, B3-01 | Pré-condições e regressão curta (as mesmas da rodada anterior) |
| B2-01 | Após a remoção da fixture, o PM mostra o placeholder. O harness espera um `status.json` **publicado depois da remoção** que o liste como próprio (marcador + certificado). Também confere o ledger no estado persistido. Registra as duas latências e os eventos |
| B2-02s | Sessão `pm install-create --pkg <alvo>`, como faz uma loja ao baixar. O app deve abandoná-la (contador `download.sessions_abandoned`), e uma escrita posterior na sessão deve falhar |
| B2-03 | Instalação multipart recusada no commit |
| B1-02, B3-02 | Expiração: placeholder e regras removidos |
| B1-06 | Só com o perfil secundário em execução; senão `SKIP` |

| C03-ENABLE | Serviço de acessibilidade do RelapseGuard conectado; serviços que você já tinha continuam ativos |
| C02-01, C02-PRIV | Perfil de teste sintético cadastrado; o nome não aparece em claro no estado nem no `status.json` |
| C04-NEG | A fixture social mostra outro usuário: a tela é avaliada (`signals` aumenta) e nada dispara |
| C04-HEADER | A fixture mostra o perfil de teste no cabeçalho: volta à tela inicial e a fixture é suspensa. Registra as latências até a decisão, até a suspensão e até a reconciliação |
| C04-RESTORE | A fixture volta ao normal após o teste de 2 min |
| C04-SEARCH | Digitar o perfil de teste na busca da fixture (`input text`) dispara |
| C03-RESTORE | Lista de acessibilidade igual à original e perfis de teste removidos |

A identidade do placeholder (PH-ID, aprovada) fica no modo `run`.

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

## Limites conhecidos

- **Web (B3):**
  - bloqueio por nome no SNI TLS e no DNS em texto claro, sem decifrar tráfego e sem bloquear IPs compartilhados;
  - QUIC (UDP 443) e ECH escondem o SNI;
  - por isso a cobertura WEB é no máximo `DEGRADED`;
  - DNS cifrado (Private DNS/DoH) não é visto, mas o SNI continua visível.
- **Domínios curtos:** a regra de subdomínio casa a substring `.dominio` no SNI. Um host que contenha essa sequência seguida de outros caracteres também é recusado.
- **Detector:** depende do que a Accessibility expõe na versão instalada do Instagram. Não intercepta antes do envio (C05 pendente). Desativar o serviço de acessibilidade desliga o detector; o estado aparece na UI e no `status.json`.
- **Download:** sessões do PackageInstaller que declaram um pacote bloqueado são abandonadas assim que aparecem. Bytes baixados antes da criação da sessão, e instaladores que não declaram o pacote, não são cobertos. Por isso `DOWNLOAD` fica no máximo `DEGRADED`. O modo `play` mostra se a Play Store declara o pacote.
