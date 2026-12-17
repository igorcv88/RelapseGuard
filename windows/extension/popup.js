async function show() {
  const s = await chrome.storage.local.get(["agent", "locked", "blocked"]);
  document.getElementById("state").textContent = s.agent !== "ok" ? "Agente local indisponível (regras anteriores mantidas)"
    : s.locked ? `Sessão ativa · ${s.blocked} domínios bloqueados` : `Sem sessão · ${s.blocked || 0} domínios bloqueados`;
}
document.getElementById("go").addEventListener("click", () => {
  chrome.runtime.sendMessage({ cmd: "trigger" }, () => show());
});
show();
