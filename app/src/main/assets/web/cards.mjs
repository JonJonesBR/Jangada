// Cartões da conversa: cada item vira um elemento, refeito só quando o item muda.

import { renderDiff } from "./logic.mjs";
import { escapeHtml, renderMarkdown } from "./markdown.mjs";

/** Quanto tempo o Permitir de um pedido de alto risco espera o segundo clique (igual ao celular). */
export const CONFIRM_PERMISSION_MS = 10_000;

/** Identidade do cartão entre um estado e outro. */
export function cardKey(chat, item, idx) {
  const id = item.type === "tool_group" ? item.tools[0]?.id || item.tools[0]?.index : item.id || item.requestId || item.index;
  return `${chat.key}:${item.type}:${id || idx}`;
}

/** Tudo que muda a aparência do cartão: com a mesma assinatura, o elemento na tela continua valendo. */
export function cardSignature(ctx, chat, item) {
  const confirming = item.type === "permission" && isConfirming(ctx.state, chat, item);
  return JSON.stringify([ctx.i18n.locale, chat.agentName, confirming, item]);
}

const needsConfirm = (item, opt) => opt.allows && (item.risks || []).length > 0;

// O pedido armado fica no estado, não no botão: o cartão pode ser refeito no meio da espera.
function isConfirming(state, chat, item, now = Date.now()) {
  const armed = state.confirmingPermission;
  return !!armed && armed.key === chat.key && armed.requestId === item.requestId && now < armed.until;
}

function sendPermission(ctx, chat, item, answer) {
  return ctx.client.api("/api/chats/permission", {
    method: "POST",
    body: JSON.stringify({ key: chat.key, requestId: item.requestId, ...answer }),
  });
}

/** Clique numa opção: em alto risco, o primeiro clique no Permitir só arma a confirmação. */
export async function choosePermission(ctx, chat, item, opt) {
  const { state } = ctx;
  if (needsConfirm(item, opt) && !isConfirming(state, chat, item)) {
    const armed = { key: chat.key, requestId: item.requestId, until: Date.now() + CONFIRM_PERMISSION_MS };
    state.confirmingPermission = armed;
    ctx.renderChat();
    const timer = setTimeout(() => {
      if (state.confirmingPermission !== armed) return;
      state.confirmingPermission = null;
      ctx.renderChat();
    }, CONFIRM_PERMISSION_MS);
    timer?.unref?.();
    return;
  }
  state.confirmingPermission = null;
  await sendPermission(ctx, chat, item, { optionId: opt.id });
}

/** O elemento do item, ou null se ele não aparece. [old] é o cartão que ele substitui: o que a pessoa abriu ou marcou continua. */
export function renderCard(ctx, chat, item, old) {
  const { tr } = ctx.i18n;
  const card = document.createElement("div");
  const open = old?.querySelector("details")?.open ? " open" : "";
  switch (item.type) {
    case "prompt":
      card.className = "empty-state";
      card.textContent = item.text;
      break;
    case "user": {
      card.className = "msg msg-user";
      const suffix = item.queued ? tr(" · na fila", " · queued") : item.dropped ? tr(" · descartada", " · dropped") : "";
      const attachments = item.attachments?.length > 0
        ? `<div class="msg-attachments">${item.attachments.map((a) => `<span class="badge">📎 ${escapeHtml(a)}</span>`).join("")}</div>`
        : "";
      card.innerHTML = `<div class="msg-meta">${tr("Você", "You")}${suffix}</div><div>${escapeHtml(item.text).replace(/\n/g, "<br>")}</div>${attachments}`;
      break;
    }
    case "assistant": {
      card.className = "msg msg-assistant";
      const badge = item.streaming ? tr(" · escrevendo…", " · writing…") : "";
      card.innerHTML = `<div class="msg-meta">${escapeHtml(chat.agentName)}${badge}</div><div class="md">${renderMarkdown(item.text, tr)}</div>`;
      break;
    }
    case "tool": {
      if (item.hiddenByChild) return null;
      card.className = "msg msg-tool";
      const summary = item.summary ? ` — <span class="muted">${escapeHtml(item.summary)}</span>` : "";
      const output = item.output ? `<pre class="tool-output">${escapeHtml(item.output)}</pre>` : "";
      card.innerHTML = `<details${open}><summary>[${escapeHtml(item.state)}] ${escapeHtml(item.name)}${summary}</summary>${output}</details>`;
      break;
    }
    case "tool_group": {
      card.className = "msg msg-tool";
      const rows = item.tools.map((t) => `<li>[${escapeHtml(t.state)}] ${escapeHtml(t.name)} ${t.summary ? `— ${escapeHtml(t.summary)}` : ""}</li>`).join("");
      card.innerHTML = `<details${open}><summary>${tr(`${item.tools.length} ações executadas`, `${item.tools.length} actions executed`)}</summary><ul>${rows}</ul></details>`;
      break;
    }
    case "permission":
      fillPermission(ctx, chat, item, card, old);
      break;
    case "plan": {
      card.className = "msg msg-plan";
      const rows = (item.entries || []).map((e) => `<li>[${escapeHtml(e.status)}] ${escapeHtml(e.text)}</li>`).join("");
      card.innerHTML = `<div class="msg-meta">${tr("Plano", "Plan")}</div><ul>${rows}</ul>`;
      break;
    }
    case "thinking":
      card.className = "msg msg-thinking";
      card.innerHTML = `<details${open}><summary>${tr("Raciocínio", "Thinking")}</summary><div class="md" style="margin-top:6px">${renderMarkdown(item.text, tr)}</div></details>`;
      break;
    case "child": {
      card.className = "msg msg-child";
      const result = item.result ? `<div class="md" style="margin-top:6px">${renderMarkdown(item.result, tr)}</div>` : "";
      card.innerHTML = `<details${open}><summary>${tr("Subagente", "Subagent")} ${escapeHtml(item.agent || item.title)} [${escapeHtml(item.state)}]</summary><div class="muted">${escapeHtml(item.description || "")}</div>${result}</details>`;
      break;
    }
    case "login":
      card.className = "msg msg-info";
      card.innerHTML = `<strong>${tr("Login necessário", "Sign-in required")}</strong><div class="muted">${tr("Conclua o login deste agente diretamente no celular.", "Complete sign-in for this agent directly on your phone.")}</div>`;
      break;
    case "info": {
      card.className = `msg msg-info ${item.isError ? "error" : ""}`;
      const details = item.details
        ? `<details style="margin-top:6px"${open}><summary>${tr("Detalhes", "Details")}</summary><pre class="tool-output">${escapeHtml(item.details)}</pre></details>`
        : "";
      card.innerHTML = `<div>${escapeHtml(item.text).replace(/\n/g, "<br>")}</div>${details}`;
      break;
    }
    default:
      return null;
  }
  card.querySelectorAll(".copy-code-btn").forEach((btn) => {
    btn.onclick = async () => {
      const ok = await ctx.copyToClipboard(btn.closest(".code-wrap").querySelector("pre").textContent);
      btn.textContent = ok ? tr("Copiado!", "Copied!") : tr("Falhou", "Failed");
      setTimeout(() => { btn.textContent = tr("Copiar", "Copy"); }, 1200);
    };
  });
  return card;
}

function button(className, text, onclick) {
  const btn = document.createElement("button");
  btn.type = "button";
  btn.className = className;
  btn.textContent = text;
  btn.onclick = onclick;
  return btn;
}

function fillPermission(ctx, chat, item, card, old) {
  const { state, i18n: { tr } } = ctx;
  card.className = "msg msg-permission";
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
    const info = document.createElement("div");
    info.className = item.chosen.allows ? "perm-answer allowed" : "perm-answer denied";
    info.textContent = `${tr("Respondido", "Answered")}: ${item.chosen.label}`;
    card.appendChild(info);
    return;
  }
  if (item.questions?.length > 0) {
    card.appendChild(questionForm(ctx, chat, item, old));
    return;
  }
  const actions = document.createElement("div");
  actions.className = "perm-actions";
  for (const opt of item.options || []) {
    const confirming = needsConfirm(item, opt) && isConfirming(state, chat, item);
    actions.appendChild(button(
      opt.kind === "ALLOW_ONCE" ? "btn primary small" : opt.allows ? "btn small" : "btn danger small",
      confirming ? tr("Confirmar permissão", "Confirm permission") : opt.label,
      () => choosePermission(ctx, chat, item, opt),
    ));
  }
  card.appendChild(actions);
}

/** O que já foi marcado e escrito nas perguntas do cartão [old]. */
function questionDraft(old) {
  const draft = { checked: {}, other: {} };
  if (!old) return draft;
  old.querySelectorAll("input.question-other[data-qi]").forEach((inp) => { draft.other[inp.dataset.qi] = inp.value; });
  old.querySelectorAll('input[type="radio"]:checked, input[type="checkbox"]:checked').forEach((inp) => {
    (draft.checked[inp.dataset.qi] ??= new Set()).add(inp.value);
  });
  return draft;
}

function questionForm(ctx, chat, item, old) {
  const { tr } = ctx.i18n;
  const draft = questionDraft(old);
  const form = document.createElement("div");
  item.questions.forEach((q, qi) => {
    const block = document.createElement("div");
    block.className = "question-block";
    block.innerHTML = `<div><strong>${escapeHtml(q.header || `${tr("Pergunta", "Question")} ${qi + 1}`)}</strong>: ${escapeHtml(q.text)}</div>`;
    const options = document.createElement("div");
    options.className = "question-opts";
    for (const qo of q.options || []) {
      const label = document.createElement("label");
      label.className = "question-opt";
      const input = document.createElement("input");
      input.type = q.multiSelect ? "checkbox" : "radio";
      input.name = `q_${item.requestId}_${qi}`;
      input.dataset.qi = String(qi);
      input.value = qo.label;
      input.checked = !!draft.checked[qi]?.has(qo.label);
      const span = document.createElement("span");
      span.innerHTML = `<strong>${escapeHtml(qo.label)}</strong>${qo.description ? ` — <span class="muted">${escapeHtml(qo.description)}</span>` : ""}`;
      label.appendChild(input);
      label.appendChild(span);
      options.appendChild(label);
    }
    const other = document.createElement("input");
    other.type = "text";
    other.className = "question-other";
    other.placeholder = tr("Outra resposta (opcional)", "Other answer (optional)");
    other.dataset.qi = String(qi);
    other.value = draft.other[qi] || "";
    block.appendChild(options);
    block.appendChild(other);
    form.appendChild(block);
  });
  const error = document.createElement("div");
  error.className = "auth-error hidden";
  error.style.marginTop = "8px";
  form.appendChild(error);
  const send = button("btn primary small", tr("Enviar respostas", "Send answers"), async () => {
    const answers = {};
    let missing = false;
    item.questions.forEach((q, qi) => {
      const checked = [...form.querySelectorAll(`input[data-qi="${qi}"]:checked`)].map((el) => el.value);
      const other = form.querySelector(`input.question-other[data-qi="${qi}"]`)?.value?.trim();
      if (other) checked.push(other);
      if (checked.length === 0) missing = true;
      answers[q.text] = checked.join(", ");
    });
    if (missing) {
      error.textContent = tr("Responda todas as perguntas antes de enviar.", "Answer all questions before sending.");
      error.classList.remove("hidden");
      return;
    }
    error.classList.add("hidden");
    await sendPermission(ctx, chat, item, { answers });
  });
  send.style.marginTop = "10px";
  form.appendChild(send);
  const skip = (item.options || []).find((opt) => opt.kind === "REJECT_ONCE");
  if (skip) {
    const skipBtn = button("btn danger small", skip.label, () => sendPermission(ctx, chat, item, { optionId: skip.id }));
    skipBtn.style.marginLeft = "8px";
    form.appendChild(skipBtn);
  }
  return form;
}
