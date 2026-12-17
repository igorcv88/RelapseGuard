"use strict";
// Sem dependências; WebAuthn padrão (Safari/iOS 16+ inclusive). Segredos ficam no fragmento (#), nunca vão ao servidor em logs.
const frag = new URLSearchParams(location.hash.slice(1));
const b64u = (buf) => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const unb64u = (s) => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((s.length + 3) % 4)), (c) => c.charCodeAt(0));
const msg = (t, err) => { const m = document.getElementById("msg"); m.textContent = t; m.className = err ? "err" : "muted"; };
const ACTIONS = {
  end_sessions: "Encerrar agora as sessões de bloqueio ativas",
  cancel_permanent: "Cancelar o bloqueio permanente de relacionamento",
  reduce_policy_now: "Aplicar agora uma redução de política (sem a carência de 48 h)",
  disable_detector: "Desativar o detector de perfis",
  uninstall_agent: "Permitir desinstalar o agente do aparelho",
  change_custodian: "Trocar a pessoa de confiança",
};

async function register() {
  const cfg = await (await fetch("/api/config")).json();
  const cred = await navigator.credentials.create({ publicKey: {
    challenge: crypto.getRandomValues(new Uint8Array(32)),
    rp: { id: cfg.rp_id, name: "RelapseGuard custódia" },
    user: { id: crypto.getRandomValues(new Uint8Array(16)), name: "custodia", displayName: "Custódia RelapseGuard" },
    pubKeyCredParams: [{ type: "public-key", alg: -7 }],
    authenticatorSelection: { userVerification: "required", residentKey: "preferred" },
    attestation: "none", timeout: 120000,
  }});
  const spki = cred.response.getPublicKey();
  if (!spki) throw new Error("navegador sem getPublicKey()");
  const r = await fetch("/api/register", { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ token: frag.get("t") || "", credential_id: b64u(cred.rawId), public_key_spki: b64u(spki) }) });
  if (!r.ok) throw new Error("registro recusado (" + r.status + ")");
  msg("Passkey registrada. Guarde o link de pedidos que você receber.");
}

async function load() {
  const key = frag.get("k") || "";
  const r = await fetch("/api/pending", { headers: { "X-Portal-Key": key } });
  if (!r.ok) return msg("Link inválido.", true);
  const d = await r.json();
  const list = document.getElementById("list");
  list.replaceChildren();
  if (!d.requests.length) return msg("Nenhum pedido pendente.");
  for (const q of d.requests) {
    const c = document.createElement("div"); c.className = "card";
    const h = document.createElement("p"); h.textContent = ACTIONS[q.action] || q.action;
    const s = document.createElement("p"); s.className = "muted";
    s.textContent = `Dispositivo ${q.device_id} · pedido em ${q.created_at.replace("T", " ").slice(0, 16)} UTC · expira ${q.expires_at.replace("T", " ").slice(0, 16)} UTC`;
    const b = document.createElement("button"); b.textContent = "Autorizar com minha passkey";
    b.onclick = () => grant(q, d, key).catch((e) => msg(String(e.message || e), true));
    c.append(h, s, b); list.append(c);
  }
}

async function grant(q, d, key) {
  const cfg = await (await fetch("/api/config")).json();
  const a = await navigator.credentials.get({ publicKey: {
    challenge: unb64u(d.challenges[q.request_id]), rpId: cfg.rp_id, userVerification: "required", timeout: 120000,
    allowCredentials: [{ type: "public-key", id: unb64u(d.credential_id) }],
  }});
  const r = await fetch("/api/grant", { method: "POST", headers: { "Content-Type": "application/json", "X-Portal-Key": key },
    body: JSON.stringify({ request_id: q.request_id, credential_id: b64u(a.rawId), authenticator_data: b64u(a.response.authenticatorData),
      client_data_json: b64u(a.response.clientDataJSON), signature: b64u(a.response.signature) }) });
  msg(r.ok ? "Autorização enviada. O aparelho confere a assinatura antes de liberar." : "Falha ao enviar (" + r.status + ").", !r.ok);
  if (r.ok) load();
}

if (document.getElementById("reg")) document.getElementById("reg").onclick = () => register().catch((e) => msg(String(e.message || e), true));
if (document.getElementById("list")) load();
