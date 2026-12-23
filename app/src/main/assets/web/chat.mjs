// Renderização da conversa, anexos pendentes, barra de status e comandos "/" do chat.

import {
  arrangeVisibleItems,
  currentChat,
  filterSlashCommands,
  formatDuration,
  isContextWarning,
} from "./logic.mjs";
import { cardKey, cardSignature, renderCard } from "./cards.mjs";
import { escapeHtml } from "./markdown.mjs";

export function renderPendingAttachments(ctx) {
  const { dom, state, i18n: { tr } } = ctx;
  const chat = currentChat(state.snapshot, state.selectedKey);
  const attachments = state.pendingAttachments.get(chat?.key) || [];
  const container = dom.pendingAttachmentsEl;
  container.replaceChildren();
  container.classList.toggle("hidden", attachments.length === 0);
  for (const att of attachments) {
    const chip = document.createElement("div");
    chip.className = "attach-chip";
    if (att.previewUrl) {
      const img = document.createElement("img");
      img.className = "attach-thumb";
      img.src = att.previewUrl;
      img.alt = "";
      chip.appendChild(img);
    }
    const label = document.createElement("span");
    label.textContent = att.name;
    chip.appendChild(label);
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "attach-remove";
    remove.textContent = tr("Remover", "Remove");
    remove.setAttribute("aria-label", tr(`Remover ${att.name}`, `Remove ${att.name}`));
    remove.disabled = state.sending.has(chat.key);
    remove.onclick = () => {
      if (att.previewUrl) URL.revokeObjectURL(att.previewUrl);
      state.pendingAttachments.set(chat.key, attachments.filter((entry) => entry !== att));
      renderPendingAttachments(ctx);
    };
    chip.appendChild(remove);
    container.appendChild(chip);
  }
}

export function addAttachments(ctx, files) {
  const { state, i18n: { tr } } = ctx;
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (!chat || files.length === 0) return;
  const attachments = state.pendingAttachments.get(chat.key) || [];
  for (const file of files) {
    const image = file.type.startsWith("image/");
    attachments.push({
      file,
      name: file.name || (image ? "print.png" : tr("anexo", "attachment")),
      previewUrl: image ? URL.createObjectURL(file) : null,
    });
  }
  state.pendingAttachments.set(chat.key, attachments);
  renderPendingAttachments(ctx);
}

export function renderStatusStrip(ctx, chat) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  const statusStrip = dom.statusStrip;
  if (state.busyTimer) {
    clearInterval(state.busyTimer);
    state.busyTimer = null;
  }
  if (!chat || state.gitOpen || state.activeTermHandle) {
    statusStrip.classList.add("hidden");
    return;
  }
  const bg = chat.background || [];
  const show = chat.busy || chat.watching || bg.length > 0 || chat.interrupted;
  if (!show) {
    statusStrip.classList.add("hidden");
    return;
  }
  statusStrip.classList.remove("hidden");
  state.busyBaseSec = chat.turnElapsedSec || 0;
  state.busyBaseAt = Date.now();

  const draw = () => {
    const elapsed = chat.busy ? state.busyBaseSec + Math.floor((Date.now() - state.busyBaseAt) / 1000) : 0;
    let label = tr("Aguardando…", "Waiting…");
    if (chat.busy) label = tr(`Trabalhando há ${formatDuration(elapsed)}`, `Working for ${formatDuration(elapsed)}`);
    else if (chat.watching) label = tr("Acompanhando tarefa em segundo plano…", "Watching background task…");
    else if (chat.interrupted) label = tr("Turno interrompido.", "Turn interrupted.");

    const bgHtml = bg.map((t) => `
      <span class="badge">
        ${escapeHtml(t.description)}
        <button type="button" class="btn ghost tiny stop-bg-btn" data-id="${escapeHtml(t.id)}">${tr("Parar", "Stop")}</button>
      </span>
    `).join("");

    const contHtml = chat.interrupted
      ? `<button type="button" id="continue-chat-btn" class="btn small primary">${tr("Continuar", "Continue")}</button>`
      : "";

    statusStrip.innerHTML = `
      <div class="status-left">
        ${chat.busy || chat.watching ? '<span class="pulse-dot"></span>' : ""}
        <span>${escapeHtml(label)}</span>
      </div>
      <div class="header-controls">${bgHtml}${contHtml}</div>
    `;

    statusStrip.querySelectorAll(".stop-bg-btn").forEach((b) => {
      b.onclick = () => client.api("/api/chats/stop-bg", {
        method: "POST",
        body: JSON.stringify({ key: chat.key, taskId: b.dataset.id }),
      });
    });
    const contBtn = document.getElementById("continue-chat-btn");
    if (contBtn) {
      contBtn.onclick = () => client.api("/api/chats/continue", {
        method: "POST",
        body: JSON.stringify({ key: chat.key }),
      });
    }
  };

  draw();
  if (chat.busy) {
    state.busyTimer = setInterval(draw, 1000);
  }
}

/** Deixa os filhos de [parent] iguais a [wanted], mexendo só no que saiu do lugar. */
function syncChildren(parent, wanted) {
  const keep = new Set(wanted);
  for (const child of [...parent.children]) if (!keep.has(child)) child.remove();
  wanted.forEach((el, idx) => {
    if (parent.children[idx] !== el) parent.insertBefore(el, parent.children[idx] ?? null);
  });
}

export function renderChat(ctx) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  const {
    chatTitle,
    chatSubtitle,
    chatTopActions,
    chatQuickbar,
    composerWrap,
    statusStrip,
    messagesEl,
    emptyState,
    chipModel,
    chipContext,
    chipLimits,
    modeSelect,
    autoApproveToggle,
    stopBtn,
  } = dom;

  const chat = currentChat(state.snapshot, state.selectedKey);
  if (!chat) {
    chatTitle.textContent = tr("Nenhum trabalho selecionado", "No job selected");
    chatSubtitle.textContent = "";
    chatTopActions.classList.add("hidden");
    chatQuickbar.classList.add("hidden");
    composerWrap.classList.add("hidden");
    statusStrip.classList.add("hidden");
    state.cards = null;
    messagesEl.replaceChildren(emptyState);
    return;
  }

  chatTitle.textContent = `${chat.agentName} · ${chat.folder || tr("Raiz (~/projetos)", "Root (~/projetos)")}`;
  const parts = [chat.state];
  if (chat.model) parts.push(chat.model);
  chatSubtitle.textContent = parts.join(" · ");

  chatTopActions.classList.remove("hidden");
  chatQuickbar.classList.remove("hidden");
  if (!state.gitOpen && !state.activeTermHandle) {
    composerWrap.classList.remove("hidden");
  }

  const opts = chat.configOptions || [];
  if (opts.length > 0) {
    const modelOpt = opts.find((o) => o.category === "model");
    const effOpt = opts.find((o) => o.category === "thought_level");
    const mLabel = modelOpt?.choices?.find((c) => c.id === modelOpt.current)?.label || chat.model || tr("Modelo", "Model");
    const eLabel = effOpt?.choices?.find((c) => c.id === effOpt.current)?.label;
    chipModel.textContent = eLabel ? `${mLabel} · ${eLabel}` : mLabel;
    chipModel.classList.remove("hidden");
  } else if (chat.model) {
    chipModel.textContent = chat.model;
    chipModel.classList.remove("hidden");
  } else {
    chipModel.classList.add("hidden");
  }

  if (chat.contextUsage) {
    chipContext.textContent = `${tr("Contexto", "Context")} ${chat.contextUsage.percent}%`;
    chipContext.classList.toggle("warn", isContextWarning(chat.contextUsage));
    chipContext.classList.remove("hidden");
  } else {
    chipContext.classList.add("hidden");
  }

  const lim = chat.limits;
  if (lim && lim.windows && lim.windows.length > 0) {
    const worst = lim.windows.reduce((a, b) => (b.usedPercent > a.usedPercent ? b : a), lim.windows[0]);
    chipLimits.textContent = `Quota ${worst.usedPercent}%`;
    chipLimits.classList.toggle("warn", worst.usedPercent >= 80);
    chipLimits.classList.remove("hidden");
  } else if (lim && lim.usage) {
    chipLimits.textContent = `Zen US$ ${Number(lim.usage.zenCost || 0).toFixed(2)}`;
    chipLimits.classList.remove("warn");
    chipLimits.classList.remove("hidden");
  } else {
    chipLimits.classList.add("hidden");
  }

  if (chat.modeChoices && chat.modeChoices.length > 0) {
    // Refazer a lista fecharia o menu aberto na mão da pessoa a cada pedaço de resposta.
    const modes = JSON.stringify([chat.key, chat.currentMode, chat.modeChoices]);
    if (modeSelect.dataset.modes !== modes) {
      modeSelect.dataset.modes = modes;
      modeSelect.innerHTML = "";
      for (const m of chat.modeChoices) {
        const opt = document.createElement("option");
        opt.value = m.id;
        opt.textContent = m.label;
        if (m.id === chat.currentMode) opt.selected = true;
        modeSelect.appendChild(opt);
      }
    }
    modeSelect.classList.remove("hidden");
  } else {
    modeSelect.classList.add("hidden");
  }

  autoApproveToggle.checked = !!chat.autoApprove;
  stopBtn.classList.toggle("hidden", !chat.busy);
  renderStatusStrip(ctx, chat);

  const nearBottom = messagesEl.scrollHeight - messagesEl.scrollTop - messagesEl.clientHeight < 120;
  const prompt = (chat.items || []).length === 0 && chat.state === "READY"
    ? [{ type: "prompt", text: tr("Envie uma mensagem para começar a conversa.", "Send a message to start the conversation.") }]
    : [];
  const visibleItems = [...prompt, ...arrangeVisibleItems(chat.items || [], state.viewMode)];
  // Só o cartão que mudou é refeito: a resposta chegando não desfaz a seleção de texto, o foco nem a rolagem.
  const before = state.cards ?? new Map();
  state.cards = new Map();
  const shown = [];
  visibleItems.forEach((item, idx) => {
    let key = cardKey(chat, item, idx);
    if (state.cards.has(key)) key = `${key}#${idx}`;
    const signature = cardSignature(ctx, chat, item);
    const old = before.get(key);
    const el = old?.signature === signature ? old.el : renderCard(ctx, chat, item, old?.el);
    if (!el) return;
    state.cards.set(key, { signature, el });
    shown.push(el);
  });
  syncChildren(messagesEl, shown);
  if (nearBottom) {
    messagesEl.scrollTop = messagesEl.scrollHeight;
  }
}

/** Limpa a caixa, os anexos e o rascunho do trabalho antes de um comando do app. */
export function clearComposerForCommand(ctx, chat) {
  const { dom, state } = ctx;
  localStorage.removeItem(`jangada_draft_${chat.key}`);
  for (const attachment of state.pendingAttachments.get(chat.key) || []) {
    if (attachment.previewUrl) URL.revokeObjectURL(attachment.previewUrl);
  }
  state.pendingAttachments.delete(chat.key);
  if (state.composerKey !== chat.key) return;
  dom.messageInput.value = "";
  dom.messageInput.style.height = "auto";
  dom.slashPopover.classList.add("hidden");
  renderPendingAttachments(ctx);
}

/**
 * Pede ao servidor uma conversa nova (restart), fechando a atual no agente.
 * Devolve true só quando a conversa nova realmente começou.
 */
export async function startNewConversation(ctx, chat) {
  const { state, i18n, client } = ctx;
  const { tr } = i18n;
  if (chat.busy) {
    alert(tr("O agente ainda está respondendo. Espere o turno terminar para começar uma conversa nova.", "The agent is still replying. Wait for the turn to finish before starting a new conversation."));
    return false;
  }
  if (chat.running && (chat.background || []).length > 0) {
    alert(tr("O agente ainda tem uma tarefa em segundo plano. Espere terminar para começar uma conversa nova.", "The agent still has a background task running. Wait for it to finish before starting a new conversation."));
    return false;
  }
  const res = await client.api("/api/chats/open", {
    method: "POST",
    body: JSON.stringify({ agentId: chat.agentId, folder: chat.folder, restart: true }),
  });
  const data = await res.json().catch(() => ({}));
  if (data.key) {
    state.selectedKey = data.key;
    localStorage.setItem("jangada_selected_key", state.selectedKey);
    return true;
  }
  if (data.error === "max_chats_reached") {
    alert(tr("Não há memória para abrir outro agente agora. Feche um trabalho ou ponha outro para dormir.", "Not enough memory to open another agent right now. Close a job or put another one to sleep."));
  } else if (data.error === "linux_not_ready") {
    alert(tr("O Linux ainda não está pronto.", "Linux is not ready yet."));
  } else {
    alert(tr("Não foi possível começar uma conversa nova.", "Could not start a new conversation."));
  }
  return false;
}

/** Abre e recarrega o histórico do chat atual (o /resume do app). */
export function showHistoryFor(ctx, chat) {
  const { dom, i18n } = ctx;
  const { tr } = i18n;
  if (!chat.supportsHistory) {
    alert(tr(`O ${chat.agentName} não compartilha as conversas anteriores com o app.`, `${chat.agentName} does not share earlier conversations with the app.`));
    return;
  }
  if (chat.agentId !== "claude-code" && !chat.running) {
    alert(tr(`${chat.agentName} não está rodando. Mande uma mensagem para acordar e use /resume de novo.`, `${chat.agentName} is not running. Send a message to wake it up and use /resume again.`));
    return;
  }
  dom.historySection.classList.remove("hidden");
  // Força a recarga, já com a lista inteira (o /resume não herda a busca anterior).
  dom.historySearch.value = "";
  ctx.loadHistory(chat.agentId, chat.folder, "");
  // Só tem efeito na largura de celular; no computador o painel já está visível.
  dom.sidebar.classList.add("open");
  setTimeout(() => {
    dom.historySection.scrollIntoView({ behavior: "smooth", block: "nearest" });
    dom.historySearch.focus();
  }, 0);
}

/** Executa um comando do app: os do agente continuam sendo enviados como texto. */
export async function runAppCommand(ctx, chat, name) {
  if (name === "resume") {
    clearComposerForCommand(ctx, chat);
    showHistoryFor(ctx, chat);
    return;
  }
  if (name === "compact") {
    // Mesmo caminho do Enviar, sem deixar o texto na caixa.
    clearComposerForCommand(ctx, chat);
    await ctx.client.api("/api/chats/send", {
      method: "POST",
      body: JSON.stringify({ key: chat.key, text: "/compact", attachments: [] }),
    });
    return;
  }
  // new, clear e reset começam uma conversa nova; se não deu, o texto e os anexos ficam.
  if (await startNewConversation(ctx, chat)) clearComposerForCommand(ctx, chat);
}

export function updateSlashPopover(ctx) {
  const { dom, state, i18n } = ctx;
  const chat = currentChat(state.snapshot, state.selectedKey);
  const val = dom.messageInput.value;
  const matches = filterSlashCommands(chat, val, i18n.tr);
  if (matches.length === 0) {
    dom.slashPopover.classList.add("hidden");
    return;
  }
  dom.slashPopover.innerHTML = "";
  for (const c of matches) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "slash-item";
    const name = String(c.name).replace(/^\//, "");
    const cmdText = `/${name}`;
    btn.innerHTML = `<span class="slash-name">${escapeHtml(cmdText)}</span><span class="muted small-text">${escapeHtml(c.description || "")}</span>`;
    btn.onclick = () => {
      if (c.isApp) {
        runAppCommand(ctx, chat, name.toLowerCase());
        return;
      }
      dom.messageInput.value = `${cmdText} `;
      dom.slashPopover.classList.add("hidden");
      dom.messageInput.focus();
    };
    dom.slashPopover.appendChild(btn);
  }
  dom.slashPopover.classList.remove("hidden");
}
