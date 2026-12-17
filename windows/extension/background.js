// RelapseGuard — extensão Chrome (E04/E05). Sem coleta: o nome do caminho do Instagram só é
// enviado ao agente local (Native Messaging) para comparação com resumos cadastrados; nada é
// gravado nem enviado à rede.
const HOST = "io.github.igorcv88.relapseguard";
const RESERVED = new Set(["explore", "direct", "accounts", "p", "reel", "reels", "stories", "about", "legal",
  "developer", "web", "challenge", "emails", "privacy", "session"]);
const HANDLE = /^[a-z0-9._]{1,30}$/;
const RULE_BASE = 1000;

function native(msg) {
  return new Promise((resolve) => {
    try {
      chrome.runtime.sendNativeMessage(HOST, msg, (r) => resolve(chrome.runtime.lastError ? null : r));
    } catch (e) {
      resolve(null);
    }
  });
}

// Regras dinâmicas espelham o agente. Sem agente, as últimas regras são mantidas (falha fechada).
async function sync() {
  const r = await native({ cmd: "blocked" });
  if (!r || !r.ok || !Array.isArray(r.domains)) {
    await chrome.storage.local.set({ agent: "unavailable", checked: Date.now() });
    return;
  }
  const domains = r.domains.filter((d) => typeof d === "string" && /^[a-z0-9.-]{1,253}$/.test(d));
  const old = await chrome.declarativeNetRequest.getDynamicRules();
  const add = domains.length === 0 ? [] : [{
    id: RULE_BASE, priority: 1, action: { type: "block" },
    condition: { requestDomains: domains, resourceTypes: ["main_frame", "sub_frame", "xmlhttprequest", "script", "image", "media", "websocket", "other"] },
  }];
  await chrome.declarativeNetRequest.updateDynamicRules({ removeRuleIds: old.map((x) => x.id), addRules: add });
  await chrome.storage.local.set({ agent: "ok", locked: !!r.locked, blocked: domains.length, checked: Date.now() });
}

function candidate(url) {
  let u;
  try { u = new URL(url); } catch (e) { return null; }
  if (!(u.hostname === "instagram.com" || u.hostname.endsWith(".instagram.com"))) return null;
  const seg = u.pathname.split("/").filter(Boolean)[0];
  if (!seg) return null;
  const h = seg.toLowerCase();
  return HANDLE.test(h) && !RESERVED.has(h) ? h : null;
}

async function onNav(details) {
  if (details.frameId !== 0) return;
  const h = candidate(details.url);
  if (!h) return;
  const r = await native({ cmd: "context", handle: h });
  if (r && r.ok && r.trigger) {
    await sync();
    chrome.tabs.update(details.tabId, { url: chrome.runtime.getURL("block.html") });
  }
}

const filter = { url: [{ hostSuffix: "instagram.com" }] };
chrome.webNavigation.onCommitted.addListener(onNav, filter);
chrome.webNavigation.onHistoryStateUpdated.addListener(onNav, filter);   // navegação SPA
chrome.alarms.create("sync", { periodInMinutes: 1 });
chrome.alarms.onAlarm.addListener((a) => { if (a.name === "sync") sync(); });
chrome.runtime.onStartup.addListener(sync);
chrome.runtime.onInstalled.addListener(sync);
chrome.runtime.onMessage.addListener((msg, _sender, reply) => {
  if (msg && msg.cmd === "trigger") native({ cmd: "trigger" }).then(async (r) => { await sync(); reply(r); });
  return true;
});
