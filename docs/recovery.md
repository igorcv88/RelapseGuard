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

## Placeholders de instalação (B2)

Durante uma restrição, alvos verificados que não estão instalados recebem um **placeholder**: APK inerte, sem código, com o mesmo package ID, `versionName=relapseguard-placeholder` e assinatura gerada no aparelho. Ele impede a instalação do app real. Aparece em Configurações → Apps como "RelapseGuard · bloqueio". O app o remove ao fim da restrição.

Remoção administrativa, apenas de pacotes com o marcador:

```sh
adb shell su -c 'for p in $(pm list packages | sed s/package://); do dumpsys package $p </dev/null | grep -q "versionName=relapseguard-placeholder" && cmd package uninstall $p; done'
```

Desinstalar um placeholder manualmente durante uma sessão ativa faz o app recolocá-lo na próxima reconciliação.

Um pacote só é tratado como placeholder do RelapseGuard se tiver o marcador **e** o certificado da chave do aparelho (AndroidKeyStore). Um pacote com o marcador e outra assinatura é tratado como app real: pode ser suspenso, mas nunca é removido. Se a chave do aparelho se perder (dados do app apagados), os placeholders antigos passam a ser "de terceiros" e precisam ser removidos pelo comando acima.

## Regras web (B3)

Durante uma restrição, o app mantém a cadeia própria `rg_web` no `OUTPUT` de `iptables` e `ip6tables`. A cadeia não persiste após o reboot; o app a recria na reconciliação. Remoção administrativa:

```sh
adb shell su -c 'for t in iptables ip6tables; do while $t -w -D OUTPUT -j rg_web; do :; done; $t -w -F rg_web; $t -w -X rg_web; done'
```

## Desinstalação

As suspensões são feitas pelo root (o sistema mostra "managed by root"). Por isso **não são desfeitas ao desinstalar o app**. Antes de desinstalar ou trocar uma build de CI assinada com outra chave, faça um destes:

- aguarde a sessão expirar e confirme na tela que nenhum alvo aparece como "suspenso"; ou
- execute o procedimento acima, incluindo a remoção de placeholders e das regras web.
