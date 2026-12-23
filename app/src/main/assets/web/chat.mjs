// Renderização da conversa, anexos pendentes, barra de status e comandos "/" do chat.

import {
  arrangeVisibleItems,
  currentChat,
  escapeHtml,
  filterSlashCommands,
  formatDuration,
  isContextWarning,
  renderDiff,
  renderMarkdown,
} from "./logic.mjs";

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

/** Quanto tempo o Permitir de um pedido de alto risco espera o segundo clique (igual ao celular). */
export const CONFIRM_PERMISSION_MS = 10_000;

const needsConfirm = (item, opt) => opt.allows && (item.risks || []).length > 0;

// O pedido armado fica no estado, não no botão: a conversa é redesenhada a cada mudança.
function isConfirming(state, chat, item, now = Date.now()) {
  const armed = state.confirmingPermission;
  return !!armed && armed.key === chat.key && armed.requestId === item.requestId && now < armed.until;
}

function answerPermission(ctx, chat, item, opt) {
  return ctx.client.api("/api/chats/permission", {
    method: "POST",
    body: JSON.stringify({ key: chat.key, requestId: item.requestId, optionId: opt.id }),
  });
}

/** Clique numa opção: em alto risco, o primeiro clique no Permitir só arma a confirmação. */
export async function choosePermission(ctx, chat, item, opt) {
  const { state } = ctx;
  if (needsConfirm(item, opt) && !isConfirming(state, chat, item)) {
    const armed = { key: chat.key, requestId: item.requestId, until: Date.now() + CONFIRM_PERMISSION_MS };
    state.confirmingPermission = armed;
    renderChat(ctx);
    const timer = setTimeout(() => {
      if (state.confirmingPermission !== armed) return;
      state.confirmingPermission = null;
      renderChat(ctx);
    }, CONFIRM_PERMISSION_MS);
    timer?.unref?.();
    return;
  }
  state.confirmingPermission = null;
  await answerPermission(ctx, chat, item, opt);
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
    messagesEl.innerHTML = "";
    messagesEl.appendChild(emptyState);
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
    modeSelect.innerHTML = "";
    for (const m of chat.modeChoices) {
      const opt = document.createElement("option");
      opt.value = m.id;
      opt.textContent = m.label;
      if (m.id === chat.currentMode) opt.selected = true;
      modeSelect.appendChild(opt);
    }
    modeSelect.classList.remove("hidden");
  } else {
    modeSelect.classList.add("hidden");
  }

  autoApproveToggle.checked = !!chat.autoApprove;
  stopBtn.classList.toggle("hidden", !chat.busy);
  renderStatusStrip(ctx, chat);

  const nearBottom = messagesEl.scrollHeight - messagesEl.scrollTop - messagesEl.clientHeight < 120;
  const openDetailsKeys = new Set();
  messagesEl.querySelectorAll("[data-details-key]").forEach((cardEl) => {
    const det = cardEl.querySelector("details");
    if (det && det.open) openDetailsKeys.add(cardEl.dataset.detailsKey);
  });
  const questionDrafts = new Map();
  messagesEl.querySelectorAll("[data-perm-id]").forEach((cardEl) => {
    const reqId = cardEl.dataset.permId;
    const checkedByQ = {};
    const otherByQ = {};
    cardEl.querySelectorAll("input.question-other[data-qi]").forEach((inp) => {
      const qi = inp.dataset.qi;
      if (inp.value) otherByQ[qi] = inp.value;
    });
    cardEl.querySelectorAll('input[type="radio"]:checked, input[type="checkbox"]:checked').forEach((inp) => {
      const qi = inp.dataset.qi;
      if (qi !== undefined) {
        if (!checkedByQ[qi]) checkedByQ[qi] = new Set();
        checkedByQ[qi].add(inp.value);
      }
    });
    if (Object.keys(checkedByQ).length > 0 || Object.keys(otherByQ).length > 0) {
      questionDrafts.set(reqId, { checkedByQ, otherByQ });
    }
  });
  messagesEl.innerHTML = "";

  const visibleItems = arrangeVisibleItems(chat.items || [], state.viewMode);
  if ((chat.items || []).length === 0 && chat.state === "READY") {
    const prompt = document.createElement("div");
    prompt.className = "empty-state";
    prompt.textContent = tr("Envie uma mensagem para começar a conversa.", "Send a message to start the conversation.");
    messagesEl.appendChild(prompt);
  }
  for (let itemIdx = 0; itemIdx < visibleItems.length; itemIdx++) {
    const item = visibleItems[itemIdx];
    const card = document.createElement("div");
    const detailsKey = `${chat.key}:${item.type}:${item.id || item.requestId || item.index || itemIdx}`;
    if (item.type === "user") {
      card.className = "msg msg-user";
      const suffix = item.queued ? tr(" · na fila", " · queued") : item.dropped ? tr(" · descartada", " · dropped") : "";
      const attHtml = item.attachments && item.attachments.length > 0
        ? `<div class="msg-attachments">${item.attachments.map((a) => `<span class="badge">📎 ${escapeHtml(a)}</span>`).join("")}</div>`
        : "";
      card.innerHTML = `<div class="msg-meta">${tr("Você", "You")}${suffix}</div><div>${escapeHtml(item.text).replace(/\n/g, "<br>")}</div>${attHtml}`;
    } else if (item.type === "assistant") {
      card.className = "msg msg-assistant";
      const badge = item.streaming ? tr(" · escrevendo…", " · writing…") : "";
      card.innerHTML = `<div class="msg-meta">${escapeHtml(chat.agentName)}${badge}</div><div class="md">${renderMarkdown(item.text, tr)}</div>`;
    } else if (item.type === "tool") {
      if (item.hiddenByChild) continue;
      card.className = "msg msg-tool";
      card.dataset.detailsKey = detailsKey;
      const openAttr = openDetailsKeys.has(detailsKey) ? " open" : "";
      const summary = item.summary ? ` — <span class="muted">${escapeHtml(item.summary)}</span>` : "";
      const outHtml = item.output ? `<pre class="tool-output">${escapeHtml(item.output)}</pre>` : "";
      card.innerHTML = `<details${openAttr}><summary>[${escapeHtml(item.state)}] ${escapeHtml(item.name)}${summary}</summary>${outHtml}</details>`;
    } else if (item.type === "tool_group") {
      card.className = "msg msg-tool";
      const groupKey = `${chat.key}:tool_group:${item.tools[0]?.id || item.tools[0]?.index || itemIdx}`;
      card.dataset.detailsKey = groupKey;
      const openAttr = openDetailsKeys.has(groupKey) ? " open" : "";
      const rows = item.tools.map((t) => `<li>[${escapeHtml(t.state)}] ${escapeHtml(t.name)} ${t.summary ? `— ${escapeHtml(t.summary)}` : ""}</li>`).join("");
      card.innerHTML = `<details${openAttr}><summary>${tr(`${item.tools.length} ações executadas`, `${item.tools.length} actions executed`)}</summary><ul>${rows}</ul></details>`;
    } else if (item.type === "permission") {
      card.className = "msg msg-permission";
      card.dataset.permId = String(item.requestId);
      const header = `<div class="msg-meta">${tr("Permissão", "Permission")} · ${escapeHtml(item.title)}</div>`;
      const body = item.markdown
        ? `<div class="md">${renderMarkdown(item.summary, tr)}</div>`
        : `<div><strong>${escapeHtml(item.summary)}</strong></div>`;
      const detail = item.detail ? `<div class="muted">${escapeHtml(item.detail)}</div>` : "";
      const diff = item.diff ? renderDiff(item.diff) : "";
      const risks = item.risks || [];
      const risk = risks.length > 0
        ? `<div class="perm-risk">⚠ ${tr("Alto risco", "High risk")}: ${escapeHtml(risks.join(", "))}</div>`
        : "";
      card.innerHTML = `${header}${body}${detail}${diff}${risk}`;

      if (item.chosen) {
        const chosenInfo = document.createElement("div");
        chosenInfo.className = item.chosen.allows ? "perm-answer allowed" : "perm-answer denied";
        chosenInfo.textContent = `${tr("Respondido", "Answered")}: ${item.chosen.label}`;
        card.appendChild(chosenInfo);
      } else if (item.questions && item.questions.length > 0) {
        const draft = questionDrafts.get(String(item.requestId));
        const qForm = document.createElement("div");
        item.questions.forEach((q, qi) => {
          const qiKey = String(qi);
          const savedSet = draft?.checkedByQ?.[qiKey];
          const block = document.createElement("div");
          block.className = "question-block";
          block.innerHTML = `<div><strong>${escapeHtml(q.header || `${tr("Pergunta", "Question")} ${qi + 1}`)}</strong>: ${escapeHtml(q.text)}</div>`;
          const optsDiv = document.createElement("div");
          optsDiv.className = "question-opts";
          (q.options || []).forEach((qo) => {
            const lbl = document.createElement("label");
            lbl.className = "question-opt";
            const inp = document.createElement("input");
            inp.type = q.multiSelect ? "checkbox" : "radio";
            inp.name = `q_${item.requestId}_${qi}`;
            inp.dataset.qi = qiKey;
            inp.value = qo.label;
            if (savedSet && savedSet.has(qo.label)) inp.checked = true;
            lbl.appendChild(inp);
            const span = document.createElement("span");
            span.innerHTML = `<strong>${escapeHtml(qo.label)}</strong>${qo.description ? ` — <span class="muted">${escapeHtml(qo.description)}</span>` : ""}`;
            lbl.appendChild(span);
            optsDiv.appendChild(lbl);
          });
          const other = document.createElement("input");
          other.type = "text";
          other.className = "question-other";
          other.placeholder = tr("Outra resposta (opcional)", "Other answer (optional)");
          other.dataset.qi = qiKey;
          if (draft?.otherByQ?.[qiKey]) other.value = draft.otherByQ[qiKey];
          block.appendChild(optsDiv);
          block.appendChild(other);
          qForm.appendChild(block);
        });
        const qErr = document.createElement("div");
        qErr.className = "auth-error hidden";
        qErr.style.marginTop = "8px";
        qForm.appendChild(qErr);
        const sendQ = document.createElement("button");
        sendQ.type = "button";
        sendQ.className = "btn primary small";
        sendQ.style.marginTop = "10px";
        sendQ.textContent = tr("Enviar respostas", "Send answers");
        sendQ.onclick = async () => {
          const answers = {};
          let missing = false;
          item.questions.forEach((q, qi) => {
            const checked = [...qForm.querySelectorAll(`input[name="q_${item.requestId}_${qi}"]:checked`)].map((el) => el.value);
            const otherVal = qForm.querySelector(`input.question-other[data-qi="${qi}"]`)?.value?.trim();
            if (otherVal) checked.push(otherVal);
            if (checked.length === 0) missing = true;
            answers[q.text] = checked.join(", ");
          });
          if (missing) {
            qErr.textContent = tr("Responda todas as perguntas antes de enviar.", "Answer all questions before sending.");
            qErr.classList.remove("hidden");
            return;
          }
          qErr.classList.add("hidden");
          await client.api("/api/chats/permission", {
            method: "POST",
            body: JSON.stringify({ key: chat.key, requestId: item.requestId, answers }),
          });
        };
        qForm.appendChild(sendQ);
        const skip = (item.options || []).find((opt) => opt.kind === "REJECT_ONCE");
        if (skip) {
          const skipBtn = document.createElement("button");
          skipBtn.type = "button";
          skipBtn.className = "btn danger small";
          skipBtn.style.marginLeft = "8px";
          skipBtn.textContent = skip.label;
          skipBtn.onclick = () => answerPermission(ctx, chat, item, skip);
          qForm.appendChild(skipBtn);
        }
        card.appendChild(qForm);
      } else {
        const actions = document.createElement("div");
        actions.className = "perm-actions";
        for (const opt of item.options || []) {
          const btn = document.createElement("button");
          btn.type = "button";
          const confirming = needsConfirm(item, opt) && isConfirming(state, chat, item);
          btn.className = opt.kind === "ALLOW_ONCE" ? "btn primary small" : opt.allows ? "btn small" : "btn danger small";
          btn.textContent = confirming ? tr("Confirmar permissão", "Confirm permission") : opt.label;
          btn.onclick = () => choosePermission(ctx, chat, item, opt);
          actions.appendChild(btn);
        }
        card.appendChild(actions);
      }
    } else if (item.type === "plan") {
      card.className = "msg msg-plan";
      const rows = (item.entries || []).map((e) => `<li>[${escapeHtml(e.status)}] ${escapeHtml(e.text)}</li>`).join("");
      card.innerHTML = `<div class="msg-meta">${tr("Plano", "Plan")}</div><ul>${rows}</ul>`;
    } else if (item.type === "thinking") {
      card.className = "msg msg-thinking";
      card.dataset.detailsKey = detailsKey;
      const openAttr = openDetailsKeys.has(detailsKey) ? " open" : "";
      card.innerHTML = `<details${openAttr}><summary>${tr("Raciocínio", "Thinking")}</summary><div class="md" style="margin-top:6px">${renderMarkdown(item.text, tr)}</div></details>`;
    } else if (item.type === "child") {
      card.className = "msg msg-child";
      card.dataset.detailsKey = detailsKey;
      const openAttr = openDetailsKeys.has(detailsKey) ? " open" : "";
      card.innerHTML = `<details${openAttr}><summary>${tr("Subagente", "Subagent")} ${escapeHtml(item.agent || item.title)} [${escapeHtml(item.state)}]</summary><div class="muted">${escapeHtml(item.description || "")}</div>${item.result ? `<div class="md" style="margin-top:6px">${renderMarkdown(item.result, tr)}</div>` : ""}</details>`;
    } else if (item.type === "login") {
      card.className = "msg msg-info";
      card.innerHTML = `<strong>${tr("Login necessário", "Sign-in required")}</strong><div class="muted">${tr("Conclua o login deste agente diretamente no celular.", "Complete sign-in for this agent directly on your phone.")}</div>`;
    } else if (item.type === "info") {
      card.className = `msg msg-info ${item.isError ? "error" : ""}`;
      card.dataset.detailsKey = detailsKey;
      const openAttr = openDetailsKeys.has(detailsKey) ? " open" : "";
      card.innerHTML = `<div>${escapeHtml(item.text).replace(/\n/g, "<br>")}</div>${item.details ? `<details style="margin-top:6px"${openAttr}><summary>${tr("Detalhes", "Details")}</summary><pre class="tool-output">${escapeHtml(item.details)}</pre></details>` : ""}`;
    } else {
      continue;
    }
    messagesEl.appendChild(card);
  }

  messagesEl.querySelectorAll(".copy-code-btn").forEach((btn) => {
    btn.onclick = async () => {
      const code = btn.closest(".code-wrap").querySelector("pre").textContent;
      const ok = await ctx.copyToClipboard(code);
      btn.textContent = ok ? tr("Copiado!", "Copied!") : tr("Falhou", "Failed");
      setTimeout(() => { btn.textContent = tr("Copiar", "Copy"); }, 1200);
    };
  });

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
