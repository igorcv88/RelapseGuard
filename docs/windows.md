# Agente Windows (E02–E07)

Windows 11 Home, Google Chrome, sem recursos Pro/Enterprise, sem driver. Componentes:

| Componente | Função |
|---|---|
| `rg-agent.exe service` | Serviço do Windows (LocalSystem): estado local, prazos, política, perfis (resumos HMAC com chave DPAPI), enforcement e sincronização MQTT com o coordenador |
| Bloco no `hosts` | `0.0.0.0 dominio` e `www.dominio` entre `# relapseguard:begin/end`; demais linhas preservadas |
| Política `URLBlocklist` do Chrome | Valores próprios na faixa `7701–7899` de `HKLM\SOFTWARE\Policies\Google\Chrome\URLBlocklist`; valores de terceiros nunca são alterados; cobre subdomínios |
| Extensão Chrome (MV3) | Regras dinâmicas de bloqueio (segunda camada) e gatilho por perfil cadastrado no Instagram web; ID fixo `ckpgmbhpahagleknalflpgjoongcbkel` |
| Native Messaging | `rg-agent.exe` iniciado pelo Chrome; repassa só `blocked`, `context` e `trigger` ao serviço por pipe nomeado com ACL |

Só domínios com evidência `official` no catálogo. Sem interceptação TLS, sem bloqueio por IP.

## Instalação (administrador)

1. Baixe o artefato `RelapseGuard-windows-<commit>` do CI; confira `build-info.txt`.
2. Copie `rg-agent.exe`, `extension\`, `rg-harness.ps1` e `build-info.txt` para `C:\Program Files\RelapseGuard\`.
3. PowerShell como administrador: `& 'C:\Program Files\RelapseGuard\rg-agent.exe' install ckpgmbhpahagleknalflpgjoongcbkel`.
4. Chrome → `chrome://extensions` → modo do desenvolvedor → *Carregar sem compactação* → selecione `C:\Program Files\RelapseGuard\extension` e clique em **Selecionar pasta** (no Windows, o seletor de pastas oculta arquivos internos e a pasta parece vazia ao entrar nela; os arquivos `manifest.json`, `background.js` e popup estão lá). Em atualizações futuras do agente, não apague `extension\` antes de validar que o novo artefato contém `manifest.json`, `background.js` e `popup.html`.
5. Opcional, coordenador: no add-on, acrescente o `device_id` mostrado por `rg-agent status`; depois
   `rg-agent sync-config <host> <porta> true <usuário>` e informe senha do broker e chave (duas linhas na entrada padrão).
6. Perfis: `rg-agent profile-add <nome>` (o nome vira resumo; a lista mostra só inicial e tamanho).

O executável não tem assinatura de código: o SmartScreen pode alertar.

## Garantias e limites (modelo de ameaça)

- Senha de administrador numa interface convencional não libera: parar, reconfigurar ou excluir o
  serviço é negado a Administradores (SDDL); `rg-agent uninstall` só limpa e remove sem restrição
  ativa ou agendada, ou com concessão `uninstall_agent` da pessoa de confiança.
- Processo encerrado à força é reiniciado pelas ações de falha do serviço.
- Edição manual do `hosts` ou da política durante restrição é revertida em até ~30 s e contada
  (`tamper_hosts`, `tamper_chrome_policy`), reportada no status/ack.
- Mudanças que ampliam proteção são imediatas; reduções de política aguardam 48 h.
- Com bloqueio permanente, só a primeira configuração de sincronização é aceita; durante sessão, nenhuma.
- Estado apagado é recomposto a partir do estado retido no coordenador (sessões ativas).
- **Residual declarado:** o agente opera em modo usuário sem driver de kernel, de modo que intervenções administrativas privilegiadas fora do fluxo convencional ou ambientes de recuperação do sistema permanecem fora do escopo garantido. A extensão de navegador é complementar em Chrome não gerenciado; a política do Chrome e as regras locais continuam independentes dela. Navegadores fora da cobertura de política gerenciada possuem cobertura parcial.

## Validação física (E07)

`powershell -ExecutionPolicy Bypass -File 'C:\Program Files\RelapseGuard\rg-harness.ps1'` como
administrador, fora de sessão real. Testes: W-SVC-STOP, W-SVC-CONFIG, W-KILL, W-APPLY,
W-HOSTS-RESOLVE, W-CHROME-POLICY, W-UNINSTALL-GATE, W-TAMPER-HOSTS, W-TAMPER-POLICY, W-RESTORE,
W-EXTENSION. Duração ~4 min. Relatório em `Downloads\RelapseGuard_Windows_Validation.json`.
