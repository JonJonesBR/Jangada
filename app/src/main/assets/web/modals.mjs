// Modais da Web UI: modelo/esforço, limites, contexto, catálogo, configurações e sistema.

import {
  formatBytes,
  formatReset,
  isContextWarning,
  limitKindLabel,
  scalesMatch,
  sleepLabel,
} from "./logic.mjs";
import { isPrivatePage } from "./api.mjs";
import { escapeHtml } from "./markdown.mjs";
import { renderProjectFiles } from "./project-files.mjs";
import { renderStoredAttachments } from "./stored-attachments.mjs";

export function openModal(ctx, title, renderFn) {
  const { modalTitle, modalBody, modalBackdrop } = ctx.dom;
  if (ctx.state) ctx.state.modalSeq = (ctx.state.modalSeq || 0) + 1;
  modalTitle.textContent = title;
  modalBody.innerHTML = "";
  renderFn(modalBody);
  modalBackdrop.classList.remove("hidden");
}

export function closeModal(ctx) {
  const { state, dom } = ctx;
  if (state) state.modalSeq = (state.modalSeq || 0) + 1;
  if (state.catalogTimer) {
    clearTimeout(state.catalogTimer);
    state.catalogTimer = null;
  }
  state.catalogHadRunning = false;
  dom.modalBackdrop.classList.add("hidden");
  dom.modalBody.replaceChildren();
}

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

export const httpsNeeded = (tr) => tr(
  "Para enviar senhas e chaves daqui, ative o HTTPS no celular: no Jangada, em Acesso pelo computador, toque em Ativar HTTPS (TLS). Sem ele, outra pessoa na mesma rede poderia ler.",
  "To send passwords and keys from here, turn on HTTPS on the phone: in Jangada, under Computer access, tap Enable HTTPS (TLS). Without it, someone else on the same network could read them.",
);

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

export function showModelModal(ctx, chat) {
  const { i18n, client } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Modelo e Raciocínio", "Model and Reasoning"), (body) => {
    const opts = chat.configOptions || [];
    if (opts.length === 0) {
      body.innerHTML = `<div class="muted">${tr("Este agente não expõe opções de modelo/esforço nesta sessão.", "This agent does not expose model/effort options in this session.")}</div>`;
      return;
    }
    for (const opt of opts) {
      const field = document.createElement("div");
      field.className = "modal-field";
      const lbl = document.createElement("label");
      lbl.className = "field-label";
      lbl.textContent = opt.name;
      const sel = document.createElement("select");
      for (const ch of opt.choices || []) {
        const o = document.createElement("option");
        o.value = ch.id;
        o.textContent = ch.label;
        if (ch.id === opt.current) o.selected = true;
        sel.appendChild(o);
      }
      sel.addEventListener("change", async () => {
        await client.api("/api/chats/option", {
          method: "POST",
          body: JSON.stringify({ key: chat.key, optionId: opt.id, value: sel.value }),
        });
      });
      field.appendChild(lbl);
      field.appendChild(sel);
      body.appendChild(field);
    }
  });
}

export function renderLimitsInto(ctx, container, limits, titleText) {
  const { tr, locale } = ctx.i18n;
  if (titleText) {
    const h = document.createElement("div");
    h.innerHTML = `<strong>${escapeHtml(titleText)}</strong>`;
    container.appendChild(h);
  }
  if (!limits || ((!limits.windows || limits.windows.length === 0) && !limits.usage)) {
    const empty = document.createElement("div");
    empty.className = "muted";
    empty.textContent = tr("Sem leitura de quota registrada ainda.", "No quota reading recorded yet.");
    container.appendChild(empty);
    return;
  }
  for (const w of limits.windows || []) {
    const block = document.createElement("div");
    block.className = "modal-field";
    const warn = w.usedPercent >= 80 ? "warn" : "";
    block.innerHTML = `
      <div class="section-title-row">
        <span>${escapeHtml(limitKindLabel(w, tr))}</span>
        <strong>${w.usedPercent}%</strong>
      </div>
      <div class="progress-track"><div class="progress-fill ${warn}" style="width:${w.usedPercent}%"></div></div>
      ${w.resetsAtMs ? `<div class="muted small-text">${escapeHtml(formatReset(w.resetsAtMs, locale, tr))}</div>` : ""}
    `;
    container.appendChild(block);
  }
  if (limits.usage) {
    const u = limits.usage;
    const uDiv = document.createElement("div");
    uDiv.className = "muted small-text";
    uDiv.textContent = tr(
      `Uso (${u.days} dias): Zen US$ ${Number(u.zenCost || 0).toFixed(2)} · Tokens grátis: ${u.freeTokens || 0}`,
      `Usage (${u.days} days): Zen US$ ${Number(u.zenCost || 0).toFixed(2)} · Free tokens: ${u.freeTokens || 0}`,
    );
    container.appendChild(uDiv);
  }
}

export function showLimitsModal(ctx, chat) {
  const { tr } = ctx.i18n;
  openModal(ctx, `${tr("Limites do plano", "Plan limits")} · ${chat.agentName}`, (body) => {
    renderLimitsInto(ctx, body, chat.limits, null);
  });
}

export function showContextModal(ctx, chat) {
  const { i18n, client } = ctx;
  const { tr, locale } = i18n;
  openModal(ctx, tr("Uso da janela de contexto", "Context window usage"), (body) => {
    const cu = chat.contextUsage;
    if (!cu) {
      body.innerHTML = `<div class="muted">${tr("Uso de contexto ainda não informado pelo agente.", "Context usage not reported by the agent yet.")}</div>`;
      return;
    }
    const warn = isContextWarning(cu) ? "warn" : "";
    const cacheNote = typeof cu.cacheHitPercent === "number"
      ? `<div class="muted">${tr("Cache do prompt", "Prompt cache")}: ${cu.cacheHitPercent}% (${cu.cacheWarm ? tr("quente", "warm") : tr("frio", "cold")})</div>`
      : "";
    const info = document.createElement("div");
    info.className = "modal-field";
    info.innerHTML = `
      <div class="section-title-row">
        <span>${cu.used.toLocaleString(locale)} / ${cu.size.toLocaleString(locale)} tokens</span>
        <strong>${cu.percent}%</strong>
      </div>
      <div class="progress-track"><div class="progress-fill ${warn}" style="width:${cu.percent}%"></div></div>
      ${cacheNote}
    `;
    body.appendChild(info);

    const compactBtn = document.createElement("button");
    compactBtn.type = "button";
    compactBtn.className = "btn primary";
    compactBtn.textContent = tr("Compactar contexto (/compact)", "Compact context (/compact)");
    compactBtn.onclick = async () => {
      closeModal(ctx);
      await client.api("/api/chats/send", {
        method: "POST",
        body: JSON.stringify({ key: chat.key, text: "/compact", attachments: [] }),
      });
    };
    body.appendChild(compactBtn);
  });
}

export function renderCatalogInto(ctx, body, data) {
  const { state, i18n, client } = ctx;
  const { tr } = i18n;
  body.innerHTML = "";
  const agents = data.agents || [];
  const anyRunning = agents.some((a) => a.taskState === "RUNNING" || a.queued);
  if (state.catalogHadRunning && !anyRunning) {
    ctx.loadMetadata();
  }
  state.catalogHadRunning = anyRunning;

  for (const a of agents) {
    const card = document.createElement("div");
    card.className = "catalog-card";
    const statusLabel = a.queued
      ? tr("Na fila", "Queued")
      : a.taskState === "RUNNING"
        ? tr("Em andamento", "Running")
        : a.installed ? tr("Instalado", "Installed") : tr("Disponível", "Available");
    const pillCls = (a.queued || a.taskState === "RUNNING")
      ? "state-WORKING"
      : a.installed ? "state-READY" : "state-STOPPED";

    let noteHtml = "";
    if (a.taskState === "RUNNING" && a.taskLine) {
      noteHtml = `<div class="muted small-text">${escapeHtml(a.taskLine)}</div>`;
    } else if (a.taskState === "FAILED") {
      noteHtml = `<div class="small-text" style="color:var(--coral)">${tr("Falhou", "Failed")}${a.taskLine ? `: ${escapeHtml(a.taskLine)}` : ""}</div>`;
    } else if (a.taskState === "OK" && a.taskAction === "install") {
      noteHtml = `<div class="small-text" style="color:var(--teal)">${tr("Instalado nesta sessão.", "Installed in this session.")}</div>`;
    }

    card.innerHTML = `
      <div class="catalog-top">
        <strong>${escapeHtml(a.name)}</strong>
        <span class="state-pill ${pillCls}">${statusLabel}</span>
      </div>
      <div class="muted small-text">${escapeHtml(a.description || "")}</div>
      ${a.installed && a.installedVersion ? `<div class="muted small-text">${tr("Versão instalada", "Installed version")} ${escapeHtml(a.installedVersion)}</div>` : ""}
      ${noteHtml}
    `;
    if (a.limits && a.limits.windows && a.limits.windows.length > 0) {
      const qWrap = document.createElement("div");
      qWrap.style.marginTop = "4px";
      renderLimitsInto(ctx, qWrap, a.limits, null);
      card.appendChild(qWrap);
    }
    const actions = document.createElement("div");
    actions.className = "catalog-actions";
    const addBtn = (label, action, cls = "btn small") => {
      const b = document.createElement("button");
      b.type = "button";
      b.className = cls;
      b.textContent = label;
      b.onclick = async () => {
        if (action === "uninstall" && !confirm(tr(`Desinstalar ${a.name}? Os chats abertos dele serão fechados; suas pastas e conversas continuam salvas.`, `Uninstall ${a.name}? Its open chats will be closed; your folders and conversations remain saved.`))) {
          return;
        }
        b.disabled = true;
        try {
          const result = await client.apiJson("/api/agents/task", {
            method: "POST",
            body: JSON.stringify({ agentId: a.id, action }),
          });
          if (!result.ok) throw new Error(result.error);
          await refreshCatalogModal(ctx, body);
        } catch (err) {
          if (err.message !== "unauthorized") alert(tr("Não foi possível executar a ação.", "Could not run the action."));
        } finally {
          b.disabled = false;
        }
      };
      actions.appendChild(b);
    };
    if (a.taskState === "RUNNING" || a.queued) {
      addBtn(tr("Cancelar", "Cancel"), "cancel", "btn danger small");
    } else if (a.installed) {
      if (a.updateVersion) {
        addBtn(tr(`Atualizar para ${a.updateVersion}`, `Update to ${a.updateVersion}`), "update");
      } else {
        addBtn(tr("Reinstalar", "Reinstall"), "install", "btn ghost small");
      }
      addBtn(tr("Desinstalar", "Uninstall"), "uninstall", "btn danger small");
    } else {
      addBtn(tr("Instalar", "Install"), "install", "btn primary small");
    }
    card.appendChild(actions);
    body.appendChild(card);
  }

  if (state.catalogTimer) {
    clearTimeout(state.catalogTimer);
    state.catalogTimer = null;
  }
  if ((anyRunning || data.checkingVersions) && body.isConnected) {
    state.catalogTimer = setTimeout(() => refreshCatalogModal(ctx, body), 2000);
  }
}

async function refreshCatalogModal(ctx, view) {
  const { i18n: { tr }, client } = ctx;
  if (!view.isConnected) return;
  try {
    const data = await client.apiJson("/api/agents/catalog");
    if (view.isConnected) renderCatalogInto(ctx, view, data);
  } catch {
    if (view.isConnected) view.textContent = tr("Erro ao carregar catálogo.", "Error loading catalog.");
  }
}

export async function showCatalogModal(ctx) {
  const { state, i18n: { tr } } = ctx;
  state.catalogHadRunning = false;
  const view = document.createElement("div");
  view.className = "list-stack";
  view.textContent = tr("Carregando catálogo…", "Loading catalog…");
  openModal(ctx, tr("Agentes & Quotas", "Agents & Quotas"), (body) => body.appendChild(view));
  await refreshCatalogModal(ctx, view);
}

export function renderSettingsBody(ctx, cfg) {
  const { dom, i18n, client } = ctx;
  const { tr } = i18n;
  const body = dom.modalBody;
  body.innerHTML = "";
  const statusLine = document.createElement("div");
  statusLine.className = "small-text";
  statusLine.style.color = "var(--teal)";
  statusLine.textContent = tr("Alterações sincronizadas diretamente com o celular.", "Changes synced directly with your phone.");
  body.appendChild(statusLine);

  const savePatch = async (patch) => {
    statusLine.textContent = tr("Salvando…", "Saving…");
    try {
      const updated = await client.apiJson("/api/settings", { method: "POST", body: JSON.stringify(patch) });
      statusLine.textContent = tr("Salvo!", "Saved!");
      return updated;
    } catch {
      statusLine.textContent = tr("Não foi possível salvar.", "Could not save.");
      return null;
    }
  };

  const addGroup = (title) => {
    const g = document.createElement("div");
    g.className = "settings-group";
    g.innerHTML = `<div class="section-title">${escapeHtml(title)}</div>`;
    body.appendChild(g);
    return g;
  };

  const addToggle = (group, label, key, value) => {
    const row = document.createElement("label");
    row.className = "setting-row";
    row.innerHTML = `<span>${escapeHtml(label)}</span><input type="checkbox" ${value ? "checked" : ""} />`;
    const input = row.querySelector("input");
    let saved = !!value;
    input.addEventListener("change", async (e) => {
      const next = e.target.checked;
      input.disabled = true;
      const updated = await savePatch({ [key]: next });
      if (updated) saved = next;
      else e.target.checked = saved;
      input.disabled = false;
    });
    group.appendChild(row);
  };

  const addSelect = (group, label, key, value, options) => {
    const row = document.createElement("div");
    row.className = "setting-row";
    const sel = document.createElement("select");
    for (const [val, text] of options) {
      const o = document.createElement("option");
      o.value = String(val);
      o.textContent = text;
      const selected = key === "chatTextScale"
        ? scalesMatch(val, value)
        : String(val) === String(value);
      if (selected) o.selected = true;
      sel.appendChild(o);
    }
    let savedValue = sel.value;
    sel.addEventListener("change", async () => {
      const selected = options.find(([value]) => String(value) === sel.value);
      if (!selected) return;
      sel.disabled = true;
      const updated = await savePatch({ [key]: selected[0] });
      if (updated) savedValue = sel.value;
      else sel.value = savedValue;
      sel.disabled = false;
    });
    sel.setAttribute("aria-label", label);
    row.innerHTML = `<span>${escapeHtml(label)}</span>`;
    row.appendChild(sel);
    group.appendChild(row);
  };

  // Linha com select que salva num mapa (usada nos papéis dos agentes chamados).
  const addRoleSelect = (group, label, agentId, value, options) => {
    const row = document.createElement("div");
    row.className = "setting-row";
    const sel = document.createElement("select");
    for (const [val, text] of options) {
      const o = document.createElement("option");
      o.value = val;
      o.textContent = text;
      if (val === value) o.selected = true;
      sel.appendChild(o);
    }
    sel.addEventListener("change", () => savePatch({ callRoles: { [agentId]: sel.value } }));
    row.innerHTML = `<span>${escapeHtml(label)}</span>`;
    row.appendChild(sel);
    group.appendChild(row);
  };

  const gChat = addGroup(tr("Chat & Agentes", "Chat & Agents"));
  addToggle(gChat, tr("Modo Simples (chat primeiro)", "Simple Mode (chat first)"), "simpleMode", cfg.simpleMode);
  addToggle(gChat, tr("Enter envia no celular", "Enter sends on phone"), "enterSends", cfg.enterSends);
  addToggle(gChat, tr("Perguntar antes de agir (permissões)", "Ask before acting (permissions)"), "askPermissions", cfg.askPermissions);
  addToggle(gChat, tr("Lembrar 'Aprovar tudo' entre chats", "Remember 'Approve all' across chats"), "rememberApproveAll", cfg.rememberApproveAll);
  const modelNames = {
    "": tr("Padrão da conta", "Account default"), fable: "Fable", opus: "Opus",
    opusplan: tr("Opus para planejar, Sonnet para fazer", "Opus to plan, Sonnet to do the work"), sonnet: "Sonnet", haiku: "Haiku",
    "claude-opus-5-6": "Opus 5.6", "claude-opus-5-5": "Opus 5.5",
    "claude-sonnet-5-6": "Sonnet 5.6", "claude-sonnet-5-5": "Sonnet 5.5",
    "claude-haiku-5-5": "Haiku 5.5", "claude-fable-5-2": "Fable 5.2",
  };
  addSelect(gChat, tr("Modelo padrão (Claude)", "Default model (Claude)"), "chatModel", cfg.chatModel,
    (cfg.chatModelOptions || [""]).map((m) => [m, modelNames[m] || m]));
  // Os modelos e os níveis vêm do app: um que ele não aceita não pode aparecer aqui.
  const effortLabels = {
    "": tr("Padrão", "Default"), low: tr("Baixo", "Low"), medium: tr("Médio", "Medium"), high: tr("Alto", "High"), xhigh: tr("Muito alto", "Extra high"), max: tr("Máximo", "Maximum"),
  };
  addSelect(gChat, tr("Esforço padrão (Claude)", "Default effort (Claude)"), "chatEffort", cfg.chatEffort,
    (cfg.chatEffortOptions || Object.keys(effortLabels)).map((level) => [level, effortLabels[level] ?? level]));
  const compactLabel = (value) => {
    if (value === "default") return tr("Padrão do agente", "Agent default");
    if (value === "off") return tr("Desligada", "Off");
    if (value === "auto") return tr("Automática", "Automatic");
    const size = /^(\d+)k$/.exec(value);
    return size ? tr(`${size[1]} mil tokens`, `${size[1]}K tokens`) : `${value}%`;
  };
  addSelect(gChat, tr("Compactação automática", "Auto-compaction"), "autoCompact", cfg.autoCompact,
    (cfg.autoCompactOptions || ["default", "off"]).map((value) => [value, compactLabel(value)]));
  addSelect(gChat, "Code Mode (Claude, experimental)", "codeMode", cfg.codeMode, [
    ["off", tr("Desligado", "Off")], ["on", tr("Ligado", "On")],
  ]);
  addSelect(gChat, tr("Concisão das respostas", "Response conciseness"), "conciseness", cfg.conciseness, [
    ["normal", "Normal"], ["short", tr("Conciso", "Concise")], ["tiny", tr("Muito conciso", "Very concise")],
  ]);
  const maxOpts = [[0, `${tr("Automático", "Automatic")} (${cfg.autoAgents || 2})`]];
  for (let i = 1; i <= (cfg.maxAgentsLimit || 4); i++) maxOpts.push([i, String(i)]);
  addSelect(gChat, tr("Agentes simultâneos", "Simultaneous agents"), "maxAgents", cfg.maxAgents, maxOpts);
  const sleepOptions = (cfg.sleepAfterOptions && cfg.sleepAfterOptions.length
    ? cfg.sleepAfterOptions
    : [0, 15, 30, 60, 120]
  ).map((minutes) => [minutes, sleepLabel(minutes, tr)]);
  addSelect(gChat, tr("Dormir após inatividade", "Sleep after inactivity"), "sleepAfterMinutes", cfg.sleepAfterMinutes, sleepOptions);
  addSelect(gChat, tr("Aviso de agente sem sinal", "Stalled agent warning"), "chatStallSeconds", cfg.chatStallSeconds, [
    [60, "1 min"], [120, "2 min"], [300, "5 min"], [600, "10 min"],
  ]);
  addToggle(gChat, tr("Dicas de memória para agentes", "Memory tips for agents"), "agentMemoryTips", cfg.agentMemoryTips);
  addToggle(gChat, tr("Limpeza automática de caches", "Automatic cache cleanup"), "autoClean", cfg.autoClean);

  if (cfg.retentionDaysOptions?.length) {
    const retention = addGroup(tr("Retenção de dados", "Data retention"));
    const periods = cfg.retentionDaysOptions.map((days) => [
      days,
      days === 0 ? tr("Desligada", "Off") : tr(`${days} dias`, `${days} days`),
    ]);
    addSelect(retention, tr("Anexos", "Attachments"), "attachmentRetentionDays", cfg.attachmentRetentionDays, periods);
    addSelect(retention, tr("Conversas do Claude Code", "Claude Code conversations"), "claudeRetentionDays", cfg.claudeRetentionDays, periods);
    const hint = document.createElement("div");
    hint.className = "muted small-text";
    hint.textContent = tr(
      "O celular exclui permanentemente os itens que ultrapassam o prazo quando estiver ocioso e preserva os anexos de rascunhos.",
      "The phone permanently deletes items older than the selected period when idle and keeps attachments saved in drafts.",
    );
    retention.appendChild(hint);
  }

  const gEconomy = addGroup(tr("Economia & Agentes", "Economy & Agents"));
  addSelect(gEconomy, tr("Economia do Claude Code", "Claude Code Economy"), "claudeEconomy", cfg.claudeEconomy, [
    ["off", tr("Desligada", "Off")], ["on", tr("Ligada", "On")],
  ]);
  addSelect(gEconomy, tr("Economia do OpenCode", "OpenCode Economy"), "openCodeEconomy", cfg.openCodeEconomy, [
    ["off", tr("Desligada", "Off")],
    ["on", tr("Ligada", "On")],
    ["free", tr("Ligada (catálogo grátis completo)", "On (full free catalog)")],
  ]);
  addSelect(gEconomy, tr("Economia do agy", "agy Economy"), "agyEconomy", cfg.agyEconomy, [
    ["off", tr("Desligada", "Off")], ["on", tr("Ligada", "On")], ["light", tr("Ligada, com modelo leve", "On, with a light model")],
  ]);
  addSelect(gEconomy, tr("Economia do Codex", "Codex Economy"), "codexEconomy", cfg.codexEconomy, [
    ["off", tr("Desligada", "Off")], ["on", tr("Ligada", "On")], ["light", tr("Ligada, com modelo leve", "On, with a light model")],
  ]);
  addSelect(gEconomy, tr("Economia do Command Code", "Command Code Economy"), "commandCodeEconomy", cfg.commandCodeEconomy, [
    ["off", tr("Desligada", "Off")],
    ["on", tr("Ligada", "On")],
    ["light", tr("Ligada, com modelo leve", "On, with a light model")],
    ["free", tr("Ligada (modelos :free)", "On (:free models)")],
  ]);
  addToggle(gEconomy, tr("Agentes podem chamar outros agentes", "Agents can call other agents"), "agentCalls", cfg.agentCalls);
  if (cfg.callStatsToday) {
    const stats = document.createElement("div");
    stats.className = "muted small-text";
    stats.textContent = tr(`Chamadas hoje: ${cfg.callStatsToday}`, `Delegated today: ${cfg.callStatsToday}`);
    gEconomy.appendChild(stats);
  }
  if (cfg.callProfile !== undefined) {
    addSelect(gEconomy, tr("Perfil de equilíbrio", "Balance profile"), "callProfile", cfg.callProfile || "balanced", [
      ["balanced", tr("Equilibrado", "Balanced")],
      ["economy", tr("Máxima economia", "Maximum economy")],
      ["quality", tr("Qualidade máxima", "Maximum quality")],
    ]);
  }
  const roleOptions = [
    ["", tr("O chamador decide", "Caller decides")],
    ["auxiliar", tr("Auxiliar (só leitura, rápido)", "Helper (read-only, fast)")],
    ["revisor", tr("Revisor (só leitura)", "Reviewer (read-only)")],
    ["planejador", tr("Planejador (só leitura)", "Planner (read-only)")],
    ["implementador", tr("Implementador (escreve)", "Implementer (writes)")],
    ["orquestrador", tr("Orquestrador (escreve)", "Orchestrator (writes)")],
  ];
  const agentList = cfg.callAgents || cfg.callRoles || [];
  if (cfg.callRoleAgents && agentList.length > 0) {
    const roleAgentOptions = [
      ["", tr("Automático (por cota)", "Auto (by quota)")],
      ...agentList.map((a) => [a.agentId, a.agentName]),
    ];
    const roleLabels = [
      ["auxiliar", tr("Agente para Auxiliar", "Agent for Helper")],
      ["planejador", tr("Agente para Planejador", "Agent for Planner")],
      ["revisor", tr("Agente para Revisor", "Agent for Reviewer")],
      ["implementador", tr("Agente para Implementador", "Agent for Implementer")],
      ["orquestrador", tr("Agente para Orquestrador", "Agent for Orchestrator")],
    ];
    for (const [roleId, label] of roleLabels) {
      const row = document.createElement("div");
      row.className = "setting-row";
      const sel = document.createElement("select");
      const current = cfg.callRoleAgents[roleId] || "";
      for (const [val, text] of roleAgentOptions) {
        const o = document.createElement("option");
        o.value = val;
        o.textContent = text;
        if (val === current) o.selected = true;
        sel.appendChild(o);
      }
      sel.addEventListener("change", () => savePatch({ callRoleAgents: { [roleId]: sel.value } }));
      row.innerHTML = `<span>${escapeHtml(label)}</span>`;
      row.appendChild(sel);
      gEconomy.appendChild(row);
    }
  }
  for (const ag of (cfg.callAgents || [])) {
    const capOpts = [
      [70, tr("Até 70%", "Up to 70%")],
      [80, tr("Até 80%", "Up to 80%")],
      [90, tr("Até 90%", "Up to 90%")],
      [100, tr("Sem reserva", "No reserve")],
    ];
    const rowEnabled = document.createElement("label");
    rowEnabled.className = "setting-row";
    const cb = document.createElement("input");
    cb.type = "checkbox";
    cb.checked = ag.enabled !== false;
    cb.addEventListener("change", () => savePatch({ callAgents: { [ag.agentId]: { enabled: cb.checked } } }));
    rowEnabled.innerHTML = `<span>${escapeHtml(tr(`${ag.agentName}: pode ser chamado`, `${ag.agentName}: can be called`))}</span>`;
    rowEnabled.appendChild(cb);
    gEconomy.appendChild(rowEnabled);

    const rowCap = document.createElement("div");
    rowCap.className = "setting-row";
    const selCap = document.createElement("select");
    const curCap = Number(ag.quotaCap ?? 90);
    for (const [val, text] of capOpts) {
      const o = document.createElement("option");
      o.value = String(val);
      o.textContent = text;
      if (val === curCap) o.selected = true;
      selCap.appendChild(o);
    }
    selCap.addEventListener("change", () => savePatch({ callAgents: { [ag.agentId]: { quotaCap: Number(selCap.value) } } }));
    rowCap.innerHTML = `<span>${escapeHtml(tr(`${ag.agentName}: teto de cota`, `${ag.agentName}: quota cap`))}</span>`;
    rowCap.appendChild(selCap);
    gEconomy.appendChild(rowCap);

    const listId = `call-models-${ag.agentId}`;
    const datalist = document.createElement("datalist");
    datalist.id = listId;
    for (const m of (ag.suggestedModels || [])) {
      const o = document.createElement("option");
      o.value = m;
      datalist.appendChild(o);
    }
    gEconomy.appendChild(datalist);

    const addModelInput = (field, label, val) => {
      const r = document.createElement("div");
      r.className = "setting-row";
      const inp = document.createElement("input");
      inp.type = "text";
      inp.className = "compact-input";
      inp.setAttribute("list", listId);
      inp.placeholder = tr("Padrão do Jangada", "Jangada default");
      inp.value = val || "";
      inp.addEventListener("change", () => savePatch({ callAgents: { [ag.agentId]: { [field]: inp.value.trim() } } }));
      r.innerHTML = `<span>${escapeHtml(label)}</span>`;
      r.appendChild(inp);
      gEconomy.appendChild(r);
    };
    addModelInput("lightModel", tr(`${ag.agentName}: modelo leve`, `${ag.agentName}: light model`), ag.lightModel);
    addModelInput("criticalModel", tr(`${ag.agentName}: modelo crítico`, `${ag.agentName}: critical model`), ag.criticalModel);
  }
  for (const cr of (cfg.callRoles || [])) {
    addRoleSelect(gEconomy, tr(`Papel de ${cr.agentName} (quando chamado)`, `Role of ${cr.agentName} (when called)`), cr.agentId, cr.role || "", roleOptions);
  }

  if (cfg.acpDefaults && cfg.acpDefaults.length > 0) {
    const gAcp = addGroup(tr("Padrões lembrados (ACP)", "Remembered defaults (ACP)"));
    for (const d of cfg.acpDefaults) {
      const row = document.createElement("div");
      row.className = "setting-row";
      row.innerHTML = `<div><strong>${escapeHtml(d.agentName)}</strong><div class="muted small-text">${escapeHtml(d.summary)}</div></div>`;
      const clr = document.createElement("button");
      clr.type = "button";
      clr.className = "btn small";
      clr.textContent = tr("Limpar", "Clear");
      clr.onclick = async () => {
        await client.api("/api/settings/clear-acp-defaults", { method: "POST", body: JSON.stringify({ agentId: d.agentId }) });
        showSettingsModal(ctx);
      };
      row.appendChild(clr);
      gAcp.appendChild(row);
    }
  }

  const gDevice = addGroup(tr("Celular & Aparência", "Phone & Appearance"));
  addToggle(gDevice, tr("Manter CPU acordada em sessões", "Keep CPU awake during sessions"), "keepCpuAwake", cfg.keepCpuAwake);
  addToggle(gDevice, tr("Manter tela do terminal acesa", "Keep terminal screen on"), "keepScreenOn", cfg.keepScreenOn);
  addToggle(gDevice, tr("Barra de teclas extras no terminal", "Extra keys bar in terminal"), "showExtraKeys", cfg.showExtraKeys);
  addToggle(gDevice, tr("Vibrar ao concluir resposta", "Vibrate when reply finishes"), "hapticOnFinish", cfg.hapticOnFinish);
  addSelect(gDevice, tr("Tema do app Android", "Android app theme"), "appTheme", cfg.appTheme, [
    ["system", tr("Sistema", "System")], ["light", tr("Claro", "Light")], ["dark", tr("Escuro", "Dark")],
  ]);
  addSelect(gDevice, tr("Tema do terminal", "Terminal theme"), "terminalTheme", cfg.terminalTheme, [
    ["default", tr("Padrão", "Default")], ["sea", tr("Mar à noite", "Night sea")], ["dracula", "Dracula"], ["solarized_dark", "Solarized Dark"], ["solarized_light", "Solarized Light"],
  ]);
  addSelect(gDevice, tr("Tamanho do texto do chat", "Chat text size"), "chatTextScale", cfg.chatTextScale, [
    [0.85, tr("Pequeno", "Small")], [1, "Normal"], [1.15, tr("Grande", "Large")], [1.3, tr("Maior", "Larger")], [1.5, tr("Enorme", "Huge")],
  ]);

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
        showSettingsModal(ctx);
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
        showSettingsModal(ctx);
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

export async function showSettingsModal(ctx) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Configurações do App", "App Settings"), (body) => {
    body.innerHTML = `<div class="muted">${tr("Carregando configurações…", "Loading settings…")}</div>`;
  });
  const seq = state?.modalSeq;
  try {
    const res = await client.api("/api/settings");
    const cfg = await res.json();
    if (state && state.modalSeq !== seq) return;
    renderSettingsBody(ctx, cfg);
  } catch {
    if (state && state.modalSeq !== seq) return;
    dom.modalBody.innerHTML = `<div class="muted">${tr("Erro ao carregar configurações.", "Error loading settings.")}</div>`;
  }
}

export function renderSystemBody(ctx, info) {
  const { dom, i18n, client } = ctx;
  const { tr } = i18n;
  const body = dom.modalBody;
  body.innerHTML = "";

  const gEnv = document.createElement("div");
  gEnv.className = "settings-group";
  gEnv.innerHTML = `
    <div class="section-title">${tr("Ambiente", "Environment")}</div>
    <div class="setting-row"><span>Linux Debian</span><strong>${info.linuxReady ? tr("Pronto", "Ready") : tr("Não instalado", "Not installed")}</strong></div>
    <div class="setting-row"><span>${tr("Acesso a arquivos do celular", "Phone file access")}</span><strong>${info.hasStorageAccess ? tr("Liberado", "Granted") : tr("Sem permissão", "Not granted")}</strong></div>
    <div class="setting-row"><span>${tr("Versão do app", "App version")}</span><strong>${escapeHtml(info.appVersion || "?")}</strong></div>
  `;
  body.appendChild(gEnv);

  const mem = info.memory || {};
  if (mem.totalBytes > 0) {
    const total = mem.totalBytes;
    const pAgents = Math.round((mem.agentsBytes || 0) * 100 / total);
    const pOther = Math.round((mem.otherBytes || 0) * 100 / total);
    const pFree = Math.max(0, 100 - pAgents - pOther);
    const gMem = document.createElement("div");
    gMem.className = "settings-group";
    gMem.innerHTML = `
      <div class="section-title">${tr("Memória RAM", "RAM Memory")}</div>
      <div class="mem-bar">
        <div class="mem-seg-agents" style="width:${pAgents}%"></div>
        <div class="mem-seg-other" style="width:${pOther}%"></div>
        <div class="mem-seg-free" style="width:${pFree}%"></div>
      </div>
      <div class="muted small-text">
        Total: ${formatBytes(total)} · ${tr("Utilizável", "Usable")}: ${formatBytes(mem.usableBytes)} · ${tr("Outros", "Other")}: ${formatBytes(mem.otherBytes)}
      </div>
    `;
    body.appendChild(gMem);
  }

  const gDisk = document.createElement("div");
  gDisk.className = "settings-group";
  const diskText = info.disk ? tr(`${formatBytes(info.disk.freeBytes)} livres de ${formatBytes(info.disk.totalBytes)}`, `${formatBytes(info.disk.freeBytes)} free of ${formatBytes(info.disk.totalBytes)}`) : tr("Indisponível", "Unavailable");
  gDisk.innerHTML = `
    <div class="section-title">${tr("Armazenamento & Caches", "Storage & Caches")}</div>
    <div class="setting-row"><span>${tr("Espaço no celular", "Phone storage")}</span><strong>${diskText}</strong></div>
    <div class="catalog-actions">
      <button id="sys-measure-btn" type="button" class="btn small">${tr("Analisar espaço do Linux", "Analyze Linux space")}</button>
      <button id="sys-attachments-btn" type="button" class="btn small">${tr("Gerenciar anexos", "Manage attachments")}</button>
      <button id="sys-clean-btn" type="button" class="btn primary small">${tr("Limpar caches", "Clear caches")}</button>
    </div>
    <div id="sys-storage-out" class="muted small-text"></div>
  `;
  body.appendChild(gDisk);

  gDisk.querySelector("#sys-attachments-btn").onclick = () => showAttachmentsModal(ctx);
  const storageOut = gDisk.querySelector("#sys-storage-out");
  gDisk.querySelector("#sys-measure-btn").onclick = async () => {
    storageOut.textContent = tr("Calculando espaço do Linux…", "Measuring Linux space…");
    const r = await client.api("/api/system/storage");
    const d = await r.json();
    if (!d.ok) {
      storageOut.textContent = tr("Não foi possível medir.", "Could not measure space.");
      return;
    }
    storageOut.innerHTML = `
      Total Linux: <strong>${formatBytes(d.linuxBytes)}</strong><br>
      ${tr("Projetos", "Projects")}: ${formatBytes(d.projectsBytes)} · ${tr("Conversas", "Conversations")}: ${formatBytes(d.conversationsBytes)} · Caches: ${formatBytes(d.cachesBytes)} · ${tr("Sistema", "System")}: ${formatBytes(d.systemBytes)}
    `;
  };
  gDisk.querySelector("#sys-clean-btn").onclick = async () => {
    storageOut.textContent = tr("Limpando caches no celular…", "Clearing caches on phone…");
    const r = await client.api("/api/system/clean-caches", { method: "POST", body: "{}" });
    const d = await r.json();
    storageOut.textContent = d.ok
      ? tr(`Limpeza concluída: ${formatBytes((d.freedKb || 0) * 1024)} liberados.`, `Cleanup finished: ${formatBytes((d.freedKb || 0) * 1024)} freed.`)
      : tr(`Não foi possível limpar agora (${d.error || "ocupado"}).`, `Could not clean right now (${d.error || "busy"}).`);
  };

  const projects = document.createElement("button");
  projects.type = "button";
  projects.className = "btn small";
  projects.textContent = tr("Projetos", "Projects");
  projects.onclick = () => showProjectsModal(ctx);
  body.appendChild(projects);
}

export function showProjectsModal(ctx) {
  const { client, dom, i18n } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Projetos", "Projects"), (body) => {
    const view = document.createElement("div");
    body.appendChild(view);
    const isOpen = () => body.contains(view) && !dom.modalBackdrop.classList.contains("hidden");
    async function load() {
      if (!isOpen()) return;
      view.textContent = tr("Carregando projetos…", "Loading projects…");
      try {
        const { projects } = await client.apiJson("/api/projects");
        if (isOpen()) renderProjects(ctx, projects, view, load);
      } catch {
        view.textContent = tr("Não foi possível carregar os projetos.", "Could not load projects.");
      }
    }
    // openModal torna o modal visível depois de montar seu conteúdo.
    queueMicrotask(load);
  });
}

function renderProjects(ctx, projects, view, refresh) {
  const { i18n, client } = ctx;
  const { tr } = i18n;
  view.replaceChildren();
  const gProj = document.createElement("div");
  gProj.className = "settings-group";
  const refreshList = () => {
    if (view.contains(gProj)) refresh();
  };
  gProj.innerHTML = `<div class="section-title">${tr("Projetos (~/projetos)", "Projects (~/projetos)")}</div>`;
  if (projects.length === 0) {
    gProj.insertAdjacentHTML("beforeend", `<div class="muted small-text">${tr("Nenhum projeto criado.", "No projects created.")}</div>`);
  } else {
    for (const p of projects) {
      const row = document.createElement("div");
      row.className = "catalog-card project-entry";
      row.innerHTML = `<div><strong>${escapeHtml(p.name)}</strong>${p.branch ? ` <span class="muted small-text">(${escapeHtml(p.branch)})</span>` : ""}</div>`;
      const btns = document.createElement("div");
      btns.className = "catalog-actions";
      const filesBtn = document.createElement("button");
      filesBtn.type = "button";
      filesBtn.className = "btn primary small";
      filesBtn.textContent = tr("Arquivos", "Files");
      filesBtn.onclick = () => renderProjectFiles(ctx, view, p.name, refresh);
      btns.appendChild(filesBtn);
      if (p.branch && !p.worktreeOf) {
        const wtBtn = document.createElement("button");
        wtBtn.type = "button";
        wtBtn.className = "btn small";
        wtBtn.textContent = "Worktree";
        wtBtn.onclick = async () => {
          const wtName = prompt(tr(`Nome do trabalho isolado para ${p.name}:`, `Isolated copy name for ${p.name}:`));
          if (!wtName || !wtName.trim()) return;
          const r = await client.api("/api/projects/worktree", {
            method: "POST",
            body: JSON.stringify({ repo: p.name, name: wtName.trim() }),
          });
          const d = await r.json();
          if (d.ok) {
            await ctx.loadMetadata();
            refreshList();
          } else {
            alert(`${tr("Não foi possível criar worktree", "Could not create worktree")}: ${d.output || d.error || tr("erro", "error")}`);
          }
        };
        btns.appendChild(wtBtn);
      }
      const copyBtn = document.createElement("button");
      copyBtn.type = "button";
      copyBtn.className = "btn small";
      copyBtn.textContent = tr("Duplicar", "Duplicate");
      copyBtn.onclick = async () => {
        const dst = prompt(tr(`Nome da cópia de ${p.name}:`, `Copy name for ${p.name}:`), `${p.name}-${tr("copia", "copy")}`);
        if (!dst || !dst.trim()) return;
        const r = await client.api("/api/projects/copy", {
          method: "POST",
          body: JSON.stringify({ source: p.name, target: dst.trim() }),
        });
        const d = await r.json();
        if (d.ok) {
          setTimeout(() => { ctx.loadMetadata(); refreshList(); }, 2500);
        } else {
          alert(tr("Não foi possível duplicar agora.", "Could not duplicate right now."));
        }
      };
      btns.appendChild(copyBtn);
      const renBtn = document.createElement("button");
      renBtn.type = "button";
      renBtn.className = "btn small";
      renBtn.textContent = tr("Renomear", "Rename");
      renBtn.onclick = async () => {
        const next = prompt(tr(`Novo nome para ${p.name}:`, `New name for ${p.name}:`), p.name);
        if (!next || next.trim() === p.name) return;
        const r = await client.api("/api/projects/rename", {
          method: "POST",
          body: JSON.stringify({ oldName: p.name, newName: next.trim() }),
        });
        const d = await r.json();
        if (d.ok) {
          await ctx.loadMetadata();
          refreshList();
        } else {
          alert(tr(`Não foi possível renomear (${d.status || d.error || "erro"}).`, `Could not rename (${d.status || d.error || "error"}).`));
        }
      };
      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "btn danger small";
      delBtn.textContent = tr("Excluir", "Delete");
      delBtn.onclick = async () => {
        if (!confirm(tr(`Excluir o projeto "${p.name}" e todos os arquivos dele?`, `Delete project "${p.name}" and all its files?`))) return;
        const r = await client.api("/api/projects/delete", {
          method: "POST",
          body: JSON.stringify({ name: p.name }),
        });
        const d = await r.json();
        if (d.ok) {
          await ctx.loadMetadata();
          refreshList();
        } else {
          alert(`${tr("Erro ao excluir", "Error deleting")}: ${d.output || d.error || tr("falha", "failed")}`);
        }
      };
      btns.appendChild(renBtn);
      btns.appendChild(delBtn);
      row.appendChild(btns);
      gProj.appendChild(row);
    }
  }
  view.appendChild(gProj);
}

export function showAttachmentsModal(ctx) {
  const { tr } = ctx.i18n;
  openModal(ctx, tr("Anexos armazenados", "Stored attachments"), (body) => renderStoredAttachments(ctx, body));
}

export async function showSystemModal(ctx) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Sistema & Armazenamento", "System & Storage"), (body) => {
    body.innerHTML = `<div class="muted">${tr("Carregando informações do sistema…", "Loading system information…")}</div>`;
  });
  const seq = state?.modalSeq;
  try {
    const res = await client.api("/api/system/info");
    const info = await res.json();
    if (state && state.modalSeq !== seq) return;
    renderSystemBody(ctx, info);
  } catch {
    if (state && state.modalSeq !== seq) return;
    dom.modalBody.innerHTML = `<div class="muted">${tr("Erro ao carregar informações do sistema.", "Error loading system information.")}</div>`;
  }
}

export async function showHandoffModal(ctx, chat) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  const [sumRes, agRes] = await Promise.all([
    client.api(`/api/chats/handoff?key=${encodeURIComponent(chat.key)}`),
    client.api("/api/agents"),
  ]);
  const sumData = await sumRes.json();
  const agData = await agRes.json();
  const others = (agData.agents || []).filter((a) => a.id !== chat.agentId);
  openModal(ctx, tr("Continuar com outro agente", "Continue with another agent"), (body) => {
    if (!sumData.ok) {
      body.innerHTML = `<div class="muted">${tr("Não foi possível resumir a conversa.", "Could not summarize the conversation.")}</div>`;
      return;
    }
    if (others.length === 0) {
      body.innerHTML = `<div class="muted">${tr("Instale outro agente para passar a conversa.", "Install another agent to hand off the conversation.")}</div>`;
      return;
    }
    const note = document.createElement("div");
    note.className = "muted small-text";
    note.textContent = tr(
      "Escolha o agente de destino. O resumo será colocado na caixa de mensagem para você revisar antes de enviar:",
      "Choose the target agent. The summary will be placed in the message box for you to review before sending:",
    );
    body.appendChild(note);
    if (sumData.secretWarning) {
      const warn = document.createElement("div");
      warn.className = "auth-error";
      warn.style.marginTop = "8px";
      warn.textContent = sumData.secretWarning;
      body.appendChild(warn);
    }
    for (const a of others) {
      const b = document.createElement("button");
      b.type = "button";
      b.className = "btn primary";
      b.textContent = a.name;
      b.onclick = async () => {
        b.disabled = true;
        try {
          const openRes = await client.api("/api/chats/open", {
            method: "POST",
            body: JSON.stringify({ agentId: a.id, folder: chat.folder }),
          });
          const opened = await openRes.json().catch(() => ({}));
          if (!openRes.ok || !opened.key) {
            b.disabled = false;
            return;
          }
          closeModal(ctx);
          state.selectedKey = opened.key;
          localStorage.setItem("jangada_selected_key", state.selectedKey);
          localStorage.setItem(`jangada_draft_${opened.key}`, sumData.prompt);
          dom.messageInput.value = sumData.prompt;
          dom.messageInput.dispatchEvent(new Event("input", { bubbles: true }));
          dom.messageInput.focus();
        } catch {
          b.disabled = false;
        }
      };
      body.appendChild(b);
    }
  });
}
