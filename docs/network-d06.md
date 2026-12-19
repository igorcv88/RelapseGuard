# D06 — Cobertura de LAN (AdGuard Home + gateway)

Especificação técnica sanitizada. Inventário real, fotos do equipamento, endereços, MAC e
seriais ficam fora do repositório.

## Arquitetura escolhida

- **AdGuard Home** como resolvedor da LAN (candidato prioritário; ainda não instalado). Pode rodar
  como add-on no mesmo HAOS/Raspberry Pi 4.
- O coordenador (`coordinator/relapseguard/adguard.py`) mantém **apenas** um bloco gerenciado nas
  regras personalizadas:
  ```
  ! relapseguard:begin
  ! ativo até <UTC>; gerado automaticamente, não editar
  ||instagram.com^$client='<cliente>'|'<cliente>'
  ! relapseguard:end
  ```
  Todas as outras regras são preservadas na ordem original; sem sessão, o bloco é removido.
- Regras **seletivas por cliente** (`$client`: IP, CIDR ou nome de cliente persistente). Sem
  `adguard_clients` configurado, nada é aplicado: bloquear a rede inteira afetaria terceiros.
- Somente domínios do catálogo com evidência `official` (`candidate` fica de fora por padrão).
- Reconciliação a cada 5 min e na partida; remoção/edição manual do bloco durante sessão é
  reaplicada e contada como `tamper` no status (não é impedida: o administrador do AdGuard mantém
  controle; a autoridade de recuperação é a do custodiante, A07).
- Gatilho vindo do Android em rede móvel chega ao coordenador pelo transporte autenticado (D03/D05)
  e a cobertura da LAN é aplicada igual.
- Sem interceptação TLS, sem bloqueio por IP, sem alteração de firmware.

Limite declarado: se o coordenador parar durante uma sessão, o bloco permanece até ele voltar
(falha fechada, restrita ao escopo e aos clientes). A filtragem de DNS na LAN cobre apenas
consultas que passam pelo resolvedor configurado na rede local; tráfego fora dessa camada ou
em redes externas depende dos agentes locais nos dispositivos (Android/Windows).

## Gateway da operadora (MitraStar GPT-2742GX4X5, firmware Vivo)

Pesquisa proporcional (17/12/2026): nenhuma documentação oficial do modelo encontrada. **Nenhuma
capacidade abaixo está confirmada**; nada foi assumido de outros modelos.

| Capacidade | Estado | Como observar localmente (sem registrar identificadores) |
|---|---|---|
| Reserva DHCP (IP fixo do HAOS) | não verificado | Interface do gateway → LAN/DHCP: existe lista de IPs reservados? |
| DNS personalizado entregue por DHCPv4 | não verificado | LAN/DHCP: campo "DNS primário/secundário" editável? |
| IPv6 na LAN (RA/RDNSS, DHCPv6) | parcial (cliente Windows sem IPv6 global/DNS IPv6) | Em um cliente: `ipconfig /all` (Windows) mostra endereço `2xxx:` e DNS IPv6? (Verificado em 17/12 no cliente Windows: sem endereço global `2xxx:`/`3xxx:` nem DNS IPv6 não site-local; confirmar na interface do gateway) |
| DNS IPv6 personalizado | não verificado | Seção IPv6/LAN: campo de DNS editável ou só automático? |
| Desligar DHCP da LAN | não verificado | LAN/DHCP: opção de desativar servidor DHCP? |

Regra geral relevante: um cliente com IPv6 que recebe DNS da operadora por RA/RDNSS ou DHCPv6
pode ignorar o DNS do DHCPv4. A cobertura só é válida se o DNS IPv6 também apontar para o AdGuard
ou o IPv6 da LAN não entregar DNS externo.

## Alternativas, em ordem de preferência

1. Gateway entrega o IP do AdGuard via DHCPv4 **e** (se houver IPv6 na LAN) DNS IPv6 controlável.
2. Desligar o DHCP do gateway e usar o servidor DHCP do próprio AdGuard Home (exige reserva de IP
   estático para o HAOS; reversível religando o DHCP do gateway).
3. DNS configurado por dispositivo apenas nos clientes autorizados (cobertura parcial, declarada).

Nenhuma alternativa bloqueia o desenvolvimento do coordenador: o adaptador é testado contra um
servidor HTTP falso (`coordinator/tests/test_adguard.py`).

## Validação D07 (física, agrupada)

1. Cliente autorizado sem agente na LAN resolve `instagram.com` → bloqueado durante sessão,
   resolvido após expiração; cliente não listado não é afetado.
2. Gatilho Android em dados móveis → regra aplicada na LAN em ≤ 1 reconciliação.
3. WhatsApp, bancos, telefonia e autenticação sem impacto durante a sessão.
4. Bloco removido à mão → reaplicado e `tamper` incrementado.
