# Roteiro de validação física · regressão B1.2/B2/B3

Execução automática, sem ADB e sem reboot, com cerca de 8 min. Não toca apps reais e não usa sessão real. A matriz completa aprovada na rodada anterior não é repetida.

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
- `cleanup`: remove só as fixtures.
- `play`: investigação de download (abaixo).

## Enviar

Somente `/sdcard/Download/RelapseGuard_Physical_Validation.json`. Ele não contém nomes, contas, mensagens ou logs. Para cada ID do catálogo, traz:

- o código HTTP da ficha pública da Play;
- o título;
- o id do desenvolvedor;
- os hosts externos da ficha, como site e política de privacidade.

Isso serve como evidência de identidade para promover IDs e domínios.

## Modo `regress` (padrão)

| Etapa | Casos | Critério |
|---|---|---|
| R1 · teste de 5 min com `example.org` | B1-01, B1-04, B3-01, B2-01, B2-01-reinstall, B2-03, B1-02, B3-02 | Veja abaixo |
| R2 · teste de 2 min | PH-ID | A fixture **impostora** tem o mesmo package ID e o marcador `relapseguard-placeholder`, mas outra assinatura. Deve ser suspensa como app real, não constar como placeholder próprio, continuar instalada após a expiração e ficar livre |
| R3 · teste de 2 min | B1-06 por perfil | Só se o perfil estiver em execução |

Critérios de R1:

- **B1-01:** exige que a fixture não tenha processo após a tentativa de abertura.
- **B1-04:** mede a latência de evento a reconciliação e registra o modo de registro do receptor e as contagens de ações recebidas (`events`).
- **B3-01:**
  - TLS para `example.org` (com IP fixado, para isolar o SNI) é recusado, e `example.com`, no mesmo provedor, continua livre;
  - registra também o resultado com DNS em texto claro e os contadores das regras.
- **B2-01:** a remoção da fixture vira um placeholder com marcador e certificado próprios, e a reinstalação é recusada.
- **B2-03:** a instalação por sessão multipart é recusada.
- **B1-02 e B3-02:** na expiração, o placeholder e as regras são removidos, e o alvo e o domínio voltam a funcionar.

Casos não alcançados aparecem como `SKIP`, com o motivo "não alcançado".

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
- **Download (B2-02):** ainda `NOT_SUPPORTED` até a investigação do modo `play`.
