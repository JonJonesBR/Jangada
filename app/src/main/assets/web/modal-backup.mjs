// Modais/seções de backup, Linux e chaves de API da Web UI.

import { isPrivatePage } from "./api.mjs";
import { escapeHtml } from "./markdown.mjs";
import { httpsNeeded } from "./modal-shell.mjs";

// Download por formulário GET num iframe oculto: se o servidor recusar (409 JSON), a página
// não é substituída e o arquivo nunca é carregado na memória. O cookie da sessão vai junto.
export function downloadBackup(ctx, scope, msgEl, ticket = "") {
  const { state, i18n } = ctx;
  const { tr } = i18n;
  if (!state.backupFrame) {
    state.backupFrame = document.createElement("iframe");
    state.backupFrame.name = "jangada-backup-download";
    state.backupFrame.style.display = "none";
    document.body.appendChild(state.backupFrame);
  }
  // Se o servidor recusar (409/500), o JSON aparece dentro do iframe: mostra o motivo no grupo.
  state.backupFrame.onload = () => {
    let text = "";
    try {
      const doc = state.backupFrame.contentDocument;
      if (!doc || !doc.body) return;
      text = (doc.body.textContent || "").trim();
    } catch {
      return;
    }
    if (!text) return;
    let msg = text;
    try { msg = JSON.parse(text).error || text; } catch { /* texto puro */ }
    if (msgEl) msgEl.textContent = `${tr("Não foi possível exportar", "Could not export")}: ${msg}`;
  };
  if (msgEl) msgEl.textContent = "";
  // Limpa um JSON de erro anterior para não reaparecer num download que deu certo.
  try {
    const doc = state.backupFrame.contentDocument;
    if (doc && doc.body) doc.body.textContent = "";
  } catch { /* outra origem */ }
  const form = document.createElement("form");
  form.method = "GET";
  form.action = "/api/backup/export";
  form.target = state.backupFrame.name;
  form.style.display = "none";
  const input = document.createElement("input");
  input.type = "hidden";
  input.name = "scope";
  input.value = scope;
  form.appendChild(input);
  if (ticket) {
    const proof = document.createElement("input");
    proof.type = "hidden";
    proof.name = "ticket";
    proof.value = ticket;
    form.appendChild(proof);
  }
  document.body.appendChild(form);
  form.submit();
  form.remove();
}

export const BACKUP_PASSWORD_MIN = 10;

// "Tudo" leva os logins dos agentes, então sai cifrado. A senha vai por POST e o endereço do download leva
// só o bilhete que volta, para ela não ficar no histórico do navegador. Devolve true se o download começou.
export async function downloadSealedBackup(ctx, password, repeat, msgEl) {
  const { i18n, client } = ctx;
  const { tr } = i18n;
  if (password.length < BACKUP_PASSWORD_MIN) {
    msgEl.textContent = tr("A senha precisa ter pelo menos 10 caracteres.", "Password must have at least 10 characters.");
    return false;
  }
  if (password !== repeat) {
    msgEl.textContent = tr("As senhas não são iguais.", "The passwords don’t match.");
    return false;
  }
  try {
    const r = await client.api("/api/backup/password", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ password }),
    });
    const data = await r.json().catch(() => ({}));
    if (!r.ok || !data.ticket) throw new Error(data.error || "password");
    downloadBackup(ctx, "everything", msgEl, data.ticket);
    return true;
  } catch {
    msgEl.textContent = tr("Não foi possível exportar. Tente de novo.", "Could not export. Try again.");
    return false;
  }
}

export function appendBackupAndSecretsGroups(ctx, cfg, { addGroup, statusLine, reloadSettings }) {
  const { i18n, client } = ctx;
  const { tr } = i18n;

  const gBackup = addGroup(tr("Backup e Linux", "Backup & Linux"));
  gBackup.insertAdjacentHTML(
    "beforeend",
    `<div class="muted small-text">${tr("Salve os projetos (e, se quiser, as configurações e logins dos agentes) num arquivo para restaurar depois de reinstalar o Linux ou trocar de celular. As pastas node_modules e .venv ficam de fora: cada projeto pode instalar as dele de novo.", "Save your projects (and optionally agent settings and logins) in a file to restore after reinstalling Linux or switching phones. The node_modules and .venv folders stay out: each project can install them again.")}</div>`,
  );
  const backupActions = document.createElement("div");
  backupActions.className = "catalog-actions";
  backupActions.innerHTML = `
    <button id="web-backup-projects" type="button" class="btn small">${tr("Só projetos", "Projects only")}</button>
    <button id="web-backup-everything" type="button" class="btn primary small">${tr("Tudo, com senha", "Everything, with password")}</button>
  `;
  gBackup.appendChild(backupActions);
  const sealRow = document.createElement("form");
  sealRow.className = "inline-form hidden";
  sealRow.innerHTML = `
    <input id="web-backup-password" class="compact-input" type="password" autocomplete="new-password" placeholder="${tr("Senha (mín. 10 caracteres)", "Password (min. 10 characters)")}" />
    <input id="web-backup-repeat" class="compact-input" type="password" autocomplete="new-password" placeholder="${tr("Repita a senha", "Repeat the password")}" />
    <button type="submit" class="btn primary small">${tr("Baixar", "Download")}</button>
  `;
  gBackup.appendChild(sealRow);
  const backupMsg = document.createElement("div");
  backupMsg.className = "muted small-text";
  gBackup.appendChild(backupMsg);
  backupActions.querySelector("#web-backup-projects").onclick = () => {
    downloadBackup(ctx, "projects", backupMsg);
  };
  backupActions.querySelector("#web-backup-everything").onclick = () => {
    if (!isPrivatePage()) {
      backupMsg.textContent = httpsNeeded(tr);
      return;
    }
    sealRow.classList.toggle("hidden");
    if (!sealRow.classList.contains("hidden")) sealRow.querySelector("#web-backup-password").focus();
  };
  sealRow.onsubmit = async (event) => {
    event.preventDefault();
    const password = sealRow.querySelector("#web-backup-password");
    const repeat = sealRow.querySelector("#web-backup-repeat");
    if (await downloadSealedBackup(ctx, password.value, repeat.value, backupMsg)) {
      password.value = "";
      repeat.value = "";
      sealRow.classList.add("hidden");
      backupMsg.textContent = tr("Guarde bem a senha: sem ela, não há como abrir este arquivo.", "Keep the password safe: without it, this file can’t be opened.");
    }
  };
  gBackup.insertAdjacentHTML(
    "beforeend",
    `<div class="muted small-text">${tr('"Tudo" inclui configurações e logins dos agentes num arquivo cifrado, que se restaura no celular, em Ajustes. Os ajustes e as chaves de API do app só entram no backup completo feito no celular.', '"Everything" includes agent settings and logins in an encrypted file, restored on the phone, in Settings. App settings and API keys are only in the complete backup made on the phone.')}</div>`,
  );

  const restoreRow = document.createElement("div");
  restoreRow.className = "inline-form";
  restoreRow.innerHTML = `
    <input id="web-backup-file" class="compact-input" type="file" accept=".gz,.tgz,.tar.gz,application/gzip" />
    <button id="web-backup-restore" type="button" class="btn small">${tr("Restaurar", "Restore")}</button>
  `;
  gBackup.appendChild(restoreRow);
  const restoreMsg = document.createElement("div");
  restoreMsg.className = "muted small-text";
  gBackup.appendChild(restoreMsg);

  restoreRow.querySelector("#web-backup-restore").onclick = async () => {
    const fileInp = restoreRow.querySelector("#web-backup-file");
    const file = fileInp.files && fileInp.files[0];
    if (!file) {
      restoreMsg.textContent = tr("Escolha o arquivo .tar.gz do backup. O backup com senha (.jgbk) é restaurado no celular.", "Choose the backup .tar.gz file. A password-protected backup (.jgbk) is restored on the phone.");
      return;
    }
    if (!confirm(tr("Restaurar este backup? Arquivos do backup substituem os arquivos de mesmo nome dentro do Linux. As sessões abertas serão fechadas primeiro.", "Restore this backup? Files in the backup replace files with the same name inside Linux. Open sessions will be closed first."))) {
      return;
    }
    const btn = restoreRow.querySelector("#web-backup-restore");
    btn.disabled = true;
    restoreMsg.textContent = tr("Restaurando… não feche esta aba.", "Restoring… do not close this tab.");
    try {
      // O corpo é o próprio arquivo (sem multipart): o servidor lê em pedaços, sem carregar tudo na memória.
      const r = await client.api("/api/backup/restore", {
        method: "POST",
        headers: { "Content-Type": "application/gzip" },
        body: file,
      });
      const data = await r.json().catch(() => ({}));
      if (r.ok && data.ok !== false) {
        restoreMsg.textContent = tr("Backup restaurado. Se algum agente aparecer como não instalado, instale de novo pelo catálogo: as configurações e o login voltam.", "Backup restored. If an agent appears as not installed, install it again from the catalog: its settings and login are back.");
      } else {
        restoreMsg.textContent = `${tr("Não foi possível restaurar", "Could not restore")}: ${data.error || tr("arquivo inválido", "invalid file")}`;
      }
    } catch (e) {
      restoreMsg.textContent = e && e.message === "unauthorized"
        ? tr("Sessão expirada. Entre de novo pelo PIN e repita a restauração.", "Session expired. Sign in again with the PIN and repeat the restore.")
        : tr("A conexão caiu durante a restauração. Confira no celular se o Linux voltou e, se preciso, reabra o acesso pelo PC.", "Connection dropped during restore. Check on your phone if Linux is back and reopen computer access if needed.");
    } finally {
      btn.disabled = false;
    }
  };

  const linuxActions = document.createElement("div");
  linuxActions.className = "catalog-actions";
  linuxActions.innerHTML = `
    <button id="web-linux-repair" type="button" class="btn small">${tr("Reparar ferramentas básicas", "Repair basic tools")}</button>
    <button id="web-linux-reinstall" type="button" class="btn danger small">${tr("Reinstalar Linux", "Reinstall Linux")}</button>
  `;
  gBackup.appendChild(linuxActions);
  const linuxMsg = document.createElement("div");
  linuxMsg.className = "muted small-text";
  gBackup.appendChild(linuxMsg);

  linuxActions.querySelector("#web-linux-repair").onclick = async () => {
    if (!confirm(tr("Reparar as ferramentas básicas do Linux? Os agentes instalados e os projetos não são apagados.", "Repair Linux basic tools? Installed agents and projects are not erased."))) return;
    linuxMsg.textContent = tr("Abrindo a preparação no celular…", "Opening setup on phone…");
    try {
      const r = await client.api("/api/linux/repair", { method: "POST", body: "{}" });
      const data = await r.json().catch(() => ({}));
      if (data.ok === false) {
        linuxMsg.textContent = `${tr("Não foi possível iniciar o reparo", "Could not start repair")}: ${data.error || tr("erro desconhecido", "unknown error")}.`;
      } else {
        linuxMsg.textContent = tr("A tela de preparação abriu no celular. Acompanhe por lá; a conexão com o PC continua.", "Setup screen opened on your phone. Follow it there; the PC connection stays active.");
      }
    } catch {
      linuxMsg.textContent = tr("Não foi possível iniciar o reparo. Tente de novo pelo celular.", "Could not start repair. Try again on your phone.");
    }
  };

  linuxActions.querySelector("#web-linux-reinstall").onclick = async () => {
    const aviso = tr(
      "Reinstalar o Linux do zero?\n\nIsso apaga os agentes instalados, os logins e as conversas. Os projetos (~/projetos) são guardados e voltam na preparação. A conexão com o PC vai cair.\n\nDepois, toque na preparação no celular e reabra o acesso pelo PC. Os arquivos do celular (~/celular) não são tocados.",
      "Reinstall Linux from scratch?\n\nThis erases installed agents, logins and conversations. Your projects (~/projetos) are kept and come back during setup. The PC connection will drop.\n\nAfterwards, tap setup on your phone and reopen computer access. Files on your phone (~/celular) are not touched.",
    );
    if (!confirm(aviso)) return;
    linuxMsg.textContent = tr("Apagando o Linux…", "Erasing Linux…");
    try {
      const r = await client.api("/api/linux/reinstall", { method: "POST", body: "{}" });
      const data = await r.json().catch(() => ({}));
      if (data.ok === false) {
        linuxMsg.textContent = `${tr("Não foi possível reinstalar", "Could not reinstall")}: ${data.error || tr("erro desconhecido", "unknown error")}.`;
      } else {
        linuxMsg.textContent = tr("Reinstalação iniciada. O Linux será apagado e a conexão com o PC vai cair; depois toque na preparação no celular e reabra o acesso pelo PC.", "Reinstall started. Linux will be erased and the PC connection will drop; afterwards tap setup on your phone and reopen computer access.");
      }
    } catch {
      // O servidor cai junto com o Linux: a queda de conexão é esperada.
      linuxMsg.textContent = tr("A conexão com o celular caiu para apagar o Linux. Toque na preparação no celular para reinstalar; depois reabra o acesso pelo PC.", "Connection to phone dropped to erase Linux. Tap setup on your phone to reinstall; then reopen computer access.");
    }
  };

  const gSecrets = addGroup(tr("Chaves de API (criptografadas no celular)", "API Keys (encrypted on phone)"));
  const names = cfg.secretNames || [];
  if (names.length === 0) {
    gSecrets.insertAdjacentHTML("beforeend", `<div class="muted small-text">${tr("Nenhuma chave salva.", "No saved keys.")}</div>`);
  } else {
    for (const sName of names) {
      const row = document.createElement("div");
      row.className = "setting-row";
      row.innerHTML = `<code>${escapeHtml(sName)}</code>`;
      const del = document.createElement("button");
      del.type = "button";
      del.className = "btn danger small";
      del.textContent = tr("Remover", "Remove");
      del.onclick = async () => {
        if (!confirm(tr(`Remover a chave "${sName}"?`, `Remove key "${sName}"?`))) return;
        await client.api("/api/secrets/delete", { method: "POST", body: JSON.stringify({ name: sName }) });
        reloadSettings();
      };
      row.appendChild(del);
      gSecrets.appendChild(row);
    }
  }
  if (!isPrivatePage()) {
    const why = document.createElement("div");
    why.className = "muted small-text";
    why.textContent = httpsNeeded(tr);
    gSecrets.appendChild(why);
    return;
  }
  const secForm = document.createElement("form");
  secForm.className = "inline-form";
  secForm.innerHTML = `
    <input class="compact-input" type="text" placeholder="${tr("NOME_DA_CHAVE (ex: OPENAI_API_KEY)", "KEY_NAME (e.g. OPENAI_API_KEY)")}" required />
    <input class="compact-input" type="password" placeholder="${tr("Valor da chave", "Key value")}" required />
    <button type="submit" class="btn primary small">${tr("Salvar", "Save")}</button>
  `;
  secForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const [nameInp, valInp] = secForm.querySelectorAll("input");
    try {
      const r = await client.api("/api/secrets", {
        method: "POST",
        body: JSON.stringify({ name: nameInp.value.trim(), value: valInp.value }),
      });
      if (r.ok) {
        reloadSettings();
      } else {
        const err = await r.json().catch(() => ({}));
        statusLine.textContent = err.error === "keystore_error"
          ? tr("Não foi possível salvar no cofre do aparelho.", "Could not save to device keystore.")
          : tr("Nome de chave inválido (use MAIÚSCULAS e _).", "Invalid key name (use UPPERCASE and _).");
      }
    } catch {
      statusLine.textContent = tr("Erro ao salvar chave.", "Error saving key.");
    }
  });
  gSecrets.appendChild(secForm);
}
