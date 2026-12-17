# Roteiro de validação física · Android (Lote 1 + regressão do Lote 2)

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

## Modo `regress` (padrão, harness protocolo 4)

Só o que ficou pendente na rodada de `a0d2241` (16 PASS / 1 FAIL / 1 SKIP). O preflight espera a atualização terminar e confere versão, hash do APK instalado contra `build-info.txt` e protocolo; se não baterem, encerra sem testar (código 3).

| Caso | Critério |
|---|---|
| B07-CTRL-DOWNGRADE | Controle positivo: `-d` permite downgrade da fixture `lab-controlv2` (mesma assinatura) — mostra que a condição privilegiada vale |
| B07-CTRL-CERT | Controle: fixture `lab-highver` (versão acima do placeholder, outra assinatura) é recusada só por certificado |
| B07-LAT-cold / -warm | Latência por fase da reconciliação (evento, debounce/fila, inventário, gerar/assinar ou reutilizar placeholder, instalação, identidade/ledger, publicação), com cache apagado e reaproveitado |
| B07-CONV, B07-DOWNGRADE, B07-CERT, B07-CERT-D | Instalação convencional, com `-d`, e versão superior com/sem `-d` contra o placeholder: todas recusadas, com a causa efetiva (`INSTALL_*`) registrada |
| C03-ENABLE, C02-01, C02-PRIV | Pré-condições do detector |
| C04-SEARCH | Diagnóstico em camadas: precondição (fixture em primeiro plano, campo focado, texto inserido), harness, reconhecimento (`text_events`/`search_signals`) ou enforcement; contadores lidos após status consistente |
| C03-RESTORE | Lista de acessibilidade restaurada |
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

## Limites conhecidos

- **Web (B3):**
  - bloqueio por nome no SNI TLS e no DNS em texto claro, sem decifrar tráfego e sem bloquear IPs compartilhados;
  - QUIC (UDP 443) e ECH escondem o SNI;
  - por isso a cobertura WEB é no máximo `DEGRADED`;
  - DNS cifrado (Private DNS/DoH) não é visto, mas o SNI continua visível.
- **Domínios curtos:** a regra de subdomínio casa a substring `.dominio` no SNI. Um host que contenha essa sequência seguida de outros caracteres também é recusado.
- **Detector:** depende do que a Accessibility expõe na versão instalada do Instagram. Não intercepta antes do envio (C05 pendente). Desativar o serviço de acessibilidade desliga o detector; o estado aparece na UI e no `status.json`.
- **Download:** sessões do PackageInstaller que declaram um pacote bloqueado são abandonadas assim que aparecem. Bytes baixados antes da criação da sessão, e instaladores que não declaram o pacote, não são cobertos. Por isso `DOWNLOAD` fica no máximo `DEGRADED`. O modo `play` mostra se a Play Store declara o pacote.
