// Modais da Web UI: fachada pública e modais de chat (modelo, limites, contexto, catálogo e handoff).

import {
  formatReset,
  isContextWarning,
  limitKindLabel,
} from "./logic.mjs";
import { escapeHtml } from "./markdown.mjs";
import { closeModal, openModal } from "./modal-shell.mjs";

export { closeModal, httpsNeeded, openModal } from "./modal-shell.mjs";
export { BACKUP_PASSWORD_MIN, downloadBackup, downloadSealedBackup } from "./modal-backup.mjs";
export { renderSettingsBody, showSettingsModal } from "./modal-settings.mjs";
export {
  renderSystemBody,
  showAttachmentsModal,
  showProjectsModal,
  showSystemModal,
} from "./modal-system.mjs";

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
