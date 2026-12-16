# Recuperação administrativa

Procedimento para falha, emergência ou abandono do projeto. Exige shell root (adb + KernelSU) de propósito: não existe botão de desbloqueio no app. Se houver custódia externa voluntária, a pessoa de confiança guarda o acesso necessário a estes passos.

## Estado e ledger

O estado fica em armazenamento protegido por dispositivo:

```sh
adb shell su -c 'cat /data/user_de/0/io.github.igorcv88.relapseguard/files/relapseguard-state.json'
```

`ledger.owned` lista os pares usuário/pacote que **o RelapseGuard** suspendeu. Suspensões de outras ferramentas não aparecem ali e não devem ser revertidas por este procedimento.

## Encerrar a proteção

```sh
adb shell su -c 'am force-stop io.github.igorcv88.relapseguard'
# Para cada entrada de ledger.owned:
adb shell su -c 'cmd package unsuspend --user <USER> <PACKAGE>'
# Remover o estado encerra sessões, carências e o ledger:
adb shell su -c 'rm /data/user_de/0/io.github.igorcv88.relapseguard/files/relapseguard-state.json'
```

## Desinstalação

As suspensões são feitas pelo root (o sistema mostra "managed by root"). Por isso **não são desfeitas ao desinstalar o app**. Antes de desinstalar ou trocar uma build de CI assinada com outra chave, faça um destes:

- aguarde a sessão expirar e confirme na tela que nenhum alvo aparece como "suspenso"; ou
- execute o procedimento acima.
