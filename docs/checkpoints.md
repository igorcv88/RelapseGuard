# Checkpoints

## B0 — 16/12/2026 · fundação determinística, sem aparelho

**Feito.** Licença, `core/` (sessão, política com carência, protocolo v1, catálogo e validador, ledger de alterações próprias, relatório de cobertura por capacidade), catálogo semente, JSON Schema, scripts de inventário e de PoC de suspensão, CI.

**Decisões.**
- Regras de sessão e política ficam em módulo JVM puro, sem I/O, para serem testáveis fora do aparelho e reutilizadas pelo app Android. O estado é imutável e persistível. O app futuro fornece `Now(wall, elapsedRealtime, boot_id)` e persiste `EngineState`.
- MVP: qualquer gatilho durante `LOCKED` é ignorado (`AlreadyLocked`), inclusive quando o bloqueio veio de outro nó. Isso evita extensão em cascata. Sessões vindas de nós desconectados são aceitas e coexistem.
- Reboot: `restante = âncora − (parede_agora − parede_âncora)`, limitado à âncora; com relógio para trás, conta zero de tempo desligado. Exige `tick()` no boot e periodicamente (sugestão: 1 min com sessão ativa).
- Catálogo: três níveis de evidência. `candidate` nunca é aplicado; `official` e `observed_local` exigem `sources` e `verified_on`. Os package IDs da semente vêm do handoff e de conhecimento prévio, não de verificação. Taimi está sem pacote.
- A carência de 48 h usa relógio de parede. Adiantar o relógio pode antecipar a redução. Mitigação futura: hora confiável via HA/NTP.

**Testes.** `./gradlew test detekt`: 30 testes JVM passando. `shellcheck -s sh device/android/*.sh`: limpo.

**Não validado.** Todo comportamento no aparelho: `pm suspend` sob KernelSU no One UI 9, persistência após reboot, cobertura de perfis 95/150/privado, formato do `dumpsys package` neste build, AICore.

**Próximo bloqueador: inventário físico (ação do usuário).**

```sh
python3 -I device/android/catalog-packages.py catalog/services.json > /tmp/packages.txt
adb push device/android/rg-inventory.sh /tmp/packages.txt /data/local/tmp/
adb shell su -c 'sh /data/local/tmp/rg-inventory.sh /data/local/tmp/packages.txt' > device.inventory.txt
```

Revisar o arquivo antes de compartilhar. Ele não contém serial, contas ou nomes de usuário, mas contém fingerprint do build e versões de apps. Não versionar (`*.inventory.txt` está no `.gitignore`).

Em seguida, PoC de suspensão com um **app sintético** (allowlist contendo só ele), na ordem `apply` → abrir o app → `reboot` → `status` → `restore`. Só depois repetir com o Instagram.

**Ordem após o inventário.**
1. App Android mínimo com enforcer, sendo o helper KernelSU uma operação tipada `suspend/unsuspend(user, pkg)`, sem shell genérico. Inclui gatilho manual e expiração/reboot usando `core`.
2. Detector Accessibility com perfil sintético. Depende do `versionCode` do Instagram e dos IDs de view observados.
3. PoC de instalação: app sintético A como "alvo", instalado via `pm install`, sessão `install-create` e instalador do sistema. Medir separadamente download, commit e primeira execução. Fallback pós-instalação = `DEGRADED`.
4. AICore: teste curto opcional, que não bloqueia.
