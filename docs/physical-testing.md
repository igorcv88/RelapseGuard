# Roteiro de validação física · B1.1/B2

Execução única, automática e sem ADB. Duração: cerca de 15 min. Não exige reboot, não toca apps reais e não usa sessão real.

## Antes

1. Instale `RelapseGuard-<sha>.apk` do artefato de CI por cima da versão anterior. Mesma chave, mesmo package ID.
2. Abra o RelapseGuard uma vez e conceda root no KernelSU Manager.
3. **Não** inicie uma sessão real. Se houver uma ativa, o harness só faz a leitura e encerra.
4. Extraia o artefato em `/sdcard/Download/RelapseGuard-lab/`. Precisa conter `rg-harness.sh`, `lab-target.apk`, `lab-control.apk` e `catalog-packages.txt`.

## Executar (Termux)

```sh
su -c "sh /sdcard/Download/RelapseGuard-lab/rg-harness.sh"
```

Mantenha a tela desbloqueada. Ao testar a abertura, o harness tenta abrir a fixture suspensa e depois volta para a tela inicial. Não é preciso tocar em nada.

Para retomar depois de uma interrupção, rode o mesmo comando: as etapas concluídas são puladas e a interrompida é refeita do zero. Para só remover as fixtures: `... rg-harness.sh cleanup`.

## Enviar

Somente `/sdcard/Download/RelapseGuard_Physical_Validation.json`. Ele contém apenas:

- versões e hashes do APK;
- ids numéricos de perfis;
- estado das fixtures `io.github.igorcv88.relapseguard.lab.*`;
- latências;
- para cada package ID do catálogo, o código HTTP da página pública da Play Store e quantos perfis têm o app instalado.

Não contém nomes, contas, mensagens ou logs.

## O que cada etapa mede

| Etapa | Casos | Mecanismo |
|---|---|---|
| 1 · teste de 5 min | B1-01, B1-03, B1-04, B2-05, B2-01, B2-03, B2-04, B1-02 | Suspensão e resposta de abertura; contagem decrescente com o watchdog fora da UI; liberação externa revertida por evento; término forçado do processo do app; desinstalação durante a sessão → placeholder → reinstalação recusada; instalação em sessão multi-part recusada; controle não alvo livre; expiração → placeholder removido e alvo instalável |
| 2 · teste de 2 min | B1-07 | Suspensão prévia de terceiros reconhecida (`SUSPENDED_BY_OTHERS`) e preservada após a expiração |
| 3 · teste de 2 min | B1-06 por perfil | Concede `INTERACT_ACROSS_USERS` ao app (equivale ao botão da tela Sistema). Instala a fixture em todos os perfis em execução. Mede, por perfil, aplicação e reversão por evento, e depois a restauração |
| 4 · teste de 2 min | B2-01 (ausente) | Alvo ausente no início → placeholder → instalação recusada → placeholder removido na expiração |

`SKIP` declarados:

- **B1-05:** exigiria alterar a política real.
- **B1-08:** sem reboot automático.
- **B2-02:** sem IDs verificados; o download na loja não é observável.

Ajustes que o harness aplica ao próprio app, iguais aos botões da tela Sistema:

- isenção de otimização de bateria;
- alarme exato;
- permissão de eventos entre perfis.

## Limites conhecidos

- O placeholder recusa a instalação no **commit**. A loja ainda pode baixar o pacote antes de falhar. Download = `NOT_SUPPORTED`.
- Se o app real já estiver instalado em algum perfil, não há placeholder. Instalação em outro perfil é coberta por suspensão pós-instalação via evento ou alarme.
- `am force-stop` do RelapseGuard por root cancela alarmes e o watchdog até o próximo boot ou abertura. Isso é uma limitação de root, não algo que o app possa impedir.
