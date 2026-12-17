# Modelo de ameaça

Especificação técnica sanitizada. Define o que o RelapseGuard tenta resistir e o que declara como
limite. Garantias proporcionais; não há promessa de inviolabilidade.

## Adversário de referência

O próprio usuário durante um episódio de impulso: acesso físico aos dispositivos, conhecimento
básico a intermediário de informática, ferramentas administrativas convencionais e possibilidade
de pedir instruções a assistentes de IA.

Fora do escopo: exploração de vulnerabilidades, engenharia reversa, kernel, cadeia de boot,
reinstalação do sistema e adulteração offline de disco.

## O que o enforcement deve resistir

| Ação comum | Android (root/KernelSU) | Windows 11 Home |
|---|---|---|
| Desinstalar pela interface normal | Suspensões e placeholders persistem (pertencem ao root); app ausente = sem liberação | Desinstalação exige concessão do custodiante; senha de administrador sozinha não basta |
| Mudar configurações | Reconciliação por eventos reaplica | Serviço reaplica hosts/políticas; alteração é contada como `tamper` |
| Matar processo/serviço | Watchdog + alarme exato; estado em armazenamento por dispositivo | Ações de recuperação do serviço; ACL do serviço nega parada a administradores |
| Reiniciar | Estado e regras reaplicados no boot | Serviço automático; estado persistente |
| Apagar o estado local | Coordenador mantém cópia (estado retido); restaurado ao reconectar | Idem |
| Ferramentas privilegiadas comuns | Ver limite de root abaixo | Ver limite de administrador abaixo |

Toda ação acima que não puder ser impedida deve ser **detectada e reportada** (status por
dispositivo, D08), nunca silenciosamente aceita.

## Limites declarados (residuais)

- **Android:** o usuário detém root. Um shell `su` pode desfazer suspensões e regras; o desenho
  torna o contorno trabalhoso, reverte automaticamente onde possível (reconciliação, estado no
  coordenador) e o torna visível. Não há defesa contra root interativo determinado.
- **Windows:** um administrador que assuma a posse de objetos do sistema (ACL do serviço, arquivo
  hosts, registro) ou use modo de segurança consegue desativar um agente em modo usuário. Sem
  driver de kernel, isso é residual; mitigação = detecção por ausência de heartbeat e relato.
- **Rede:** DNS não é bloqueio universal (DoH/DoT, VPN, dados móveis).
- **Coordenador:** está sob controle do usuário; por isso nunca é autoridade de liberação (abaixo).

## Autoridade de recuperação independente (A07)

- Uma pessoa de confiança, sob custódia **voluntária**, registra uma passkey (WebAuthn, ES256) no
  portal; compatível com Safari no iPhone.
- Cada dispositivo fixa a chave pública do custodiante, o `rp_id` e a origem. Liberações
  (`end_sessions`, `cancel_permanent`, `reduce_policy_now`, `disable_detector`, `uninstall_agent`,
  `change_custodian`) exigem uma asserção do custodiante sobre um pedido canônico, verificada **no
  dispositivo** (desafio, origem, `rpIdHash`, presença e verificação do usuário, contador,
  assinatura, uso único, validade ≤ 24 h).
- Coordenador e portal apenas retransmitem: quem controla o coordenador não forja liberação.
- O custodiante não tem acesso administrativo geral nem a dados pessoais: vê apenas pedido,
  dispositivo, ação e prazos.
- Sem custodiante, ou se o custodiante ficar indisponível, vale o caminho com carência de 48 h
  (inclusive para trocar de custodiante). Manutenção legítima do sistema e recuperação de
  emergência continuam possíveis (procedimento local do proprietário, fora do repositório público).

## Não objetivos

Inviolabilidade absoluta, drivers de kernel, alteração de boot/SELinux/recovery/firmware,
mecanismos furtivos ou irreversíveis, monitoramento de terceiros, interceptação TLS.
