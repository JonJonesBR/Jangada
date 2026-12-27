// Janelas do que no celular tem tela própria: tarefas agendadas, pontos, servidores MCP, skills e abrir PR.

import { isPrivatePage } from "./api.mjs";
import { httpsNeeded, openModal } from "./modals.mjs";

/** Cria um elemento: [props] vão direto nele; os filhos podem ser texto. */
function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (name === "label") node.setAttribute("aria-label", value);
    else node[name] = value;
  }
  for (const child of children) node.appendChild(typeof child === "string" ? el("span", { textContent: child }) : child);
  return node;
}

const button = (text, onclick, kind = "") => el("button", { type: "button", className: `btn small ${kind}`.trim(), textContent: text, onclick });
const note = (text, extra = "") => el("div", { className: `muted small-text ${extra}`.trim(), textContent: text });

/** Uma ação das ferramentas. Nunca lança: sem resposta do celular, devolve o erro como código. */
export async function callTool(ctx, action, body = {}) {
  try {
    const res = await ctx.client.api(`/api/tools/${action}`, { method: "POST", body: JSON.stringify(body) });
    return await res.json();
  } catch {
    return { ok: false, error: "no_answer" };
  }
}

/** O motivo de uma recusa, em palavras, e a saída do git se houver. */
export function toolError(tr, data) {
  const known = {
    no_answer: ["O celular não respondeu. Tente de novo.", "The phone did not answer. Try again."],
    linux_not_ready: ["Linux ainda não está pronto.", "Linux is not ready yet."],
    backup_busy: ["Há um backup em andamento. Tente quando ele terminar.", "A backup is running. Try again when it ends."],
    folder_missing: ["Esta pasta não existe mais.", "This folder no longer exists."],
    folder_busy: ["Espere os agentes desta pasta terminarem.", "Wait for the agents in this folder to finish."],
    agent_missing: ["Este agente não está instalado.", "This agent is not installed."],
    not_found: ["Isto não existe mais. Abra a janela de novo.", "This no longer exists. Open the window again."],
    bad_request: ["Confira os campos.", "Check the fields."],
    expired: ["Este ponto já venceu.", "This restore point has expired."],
    changes_moved: ["Os arquivos mudaram enquanto isso. Confira e tente de novo.", "The files changed in the meantime. Check them and try again."],
    mcp_name: ["No nome, use letras, números, hífen e sublinhado.", "In the name, use letters, numbers, hyphens and underscores."],
    mcp_target: ["Confira o comando ou o endereço.", "Check the command or the address."],
    mcp_insecure_url: ["Use um endereço https:// (http só para localhost).", "Use an https:// address (http only for localhost)."],
    mcp_values: ["Escreva um valor por linha, como NOME=valor.", "Write one value per line, like NAME=value."],
    mcp_json: ["Não consegui ler esta configuração.", "Could not read this configuration."],
    mcp_exists: ["Este nome já está em uso.", "This name is already in use."],
    skill_exists: ["Este nome já está em uso.", "This name is already in use."],
    skill_name: ["No nome, use letras minúsculas, números e hífen.", "In the name, use lowercase letters, numbers and hyphens."],
    skill_description: ["Escreva uma descrição de até 1024 caracteres.", "Write a description of up to 1024 characters."],
    skill_instructions: ["Escreva as instruções.", "Write the instructions."],
    discard_rename: ["Renomeações são desfeitas pelo terminal.", "Undo renames in the terminal."],
    no_commit: ["Ainda não há commit nesta pasta.", "There is no commit in this folder yet."],
    review_origin: ["Vincule um repositório do GitHub ou GitLab primeiro.", "Link a GitHub or GitLab repository first."],
    review_prepare: [
      `Confira se a branch atual tem um commit e se ${data.tool || "gh"} está instalado e com login.`,
      `Check that the current branch has a commit and that ${data.tool || "gh"} is installed and signed in.`,
    ],
    review_refs: [
      "Confira se a branch e o origin continuam os mesmos e se o nome da branch de destino é válido.",
      "Check that the branch and origin are still the same and that the target branch name is valid.",
    ],
    review_pushed: [
      "A branch foi enviada, mas o site recusou a solicitação de revisão.",
      "The branch was pushed, but the site refused the review request.",
    ],
  };
  if (data.error === "https_required") return httpsNeeded(tr);
  const reason = tr(...(known[data.error] || ["Não deu certo.", "It did not work."]));
  return data.output ? `${reason}\n\n${data.output}` : reason;
}

/** Abre a janela, mostra "Carregando…" e desenha com a resposta, se a janela ainda for a mesma. */
async function openTool(ctx, title, action, body, draw) {
  const { tr } = ctx.i18n;
  let modalBody;
  openModal(ctx, title, (b) => {
    modalBody = b;
    b.appendChild(note(tr("Carregando…", "Loading…")));
  });
  const seq = ctx.state.modalSeq;
  const data = await callTool(ctx, action, body);
  if (ctx.state.modalSeq !== seq) return;
  modalBody.replaceChildren();
  if (data.ok) draw(modalBody, data);
  else modalBody.appendChild(note(toolError(tr, data), "tool-output"));
}

/** Botão que trabalha uma vez por toque e escreve a recusa em [msg]. */
function working(ctx, msg, run) {
  return async (event) => {
    const target = event?.currentTarget;
    if (target) target.disabled = true;
    msg.textContent = "";
    const data = await run();
    if (target) target.disabled = false;
    if (data && !data.ok) msg.textContent = toolError(ctx.i18n.tr, data);
  };
}

// ---- Tarefas agendadas ----

/** Domingo primeiro; os números são os do celular (1 = segunda). */
const WEEK = [7, 1, 2, 3, 4, 5, 6];

export const clock = (minute) => `${String(Math.floor(minute / 60)).padStart(2, "0")}:${String(minute % 60).padStart(2, "0")}`;

export function minuteOf(text) {
  const match = /^(\d{1,2}):(\d{2})/.exec(text || "");
  return match && Number(match[1]) < 24 && Number(match[2]) < 60 ? Number(match[1]) * 60 + Number(match[2]) : -1;
}

function dayName(tr, day) {
  return tr(...[
    ["seg", "Mon"], ["ter", "Tue"], ["qua", "Wed"], ["qui", "Thu"], ["sex", "Fri"], ["sáb", "Sat"], ["dom", "Sun"],
  ][day - 1]);
}

export function daysLabel(tr, days) {
  if (!days.length) return tr("uma vez", "once");
  if (days.length === 7) return tr("todo dia", "every day");
  return WEEK.filter((day) => days.includes(day)).map((day) => dayName(tr, day)).join(", ");
}

const moment = (ms) => new Date(ms).toLocaleString([], { weekday: "short", day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" });

export function showSchedulesModal(ctx) {
  const { tr } = ctx.i18n;
  return openTool(ctx, tr("Tarefas agendadas", "Scheduled tasks"), "schedules", {}, (body, data) => {
    const msg = note("", "tool-output");
    const reload = () => showSchedulesModal(ctx);
    body.appendChild(note(tr(
      "O celular manda o pedido ao agente na hora marcada, numa conversa nova. Os horários são os do celular.",
      "The phone sends the request to the agent at the set time, in a new conversation. Times are the phone's.",
    )));
    body.appendChild(button(tr("+ Nova tarefa", "+ New task"), () => showScheduleForm(ctx, null), "primary"));
    body.appendChild(msg);
    for (const task of data.tasks) {
      const enabled = el("input", { type: "checkbox", checked: task.enabled });
      enabled.onchange = async () => {
        const result = await callTool(ctx, "schedule-toggle", { id: task.id, enabled: enabled.checked });
        if (result.ok) return reload();
        enabled.checked = task.enabled;
        msg.textContent = toolError(tr, result);
      };
      const card = el("div", { className: "settings-group" },
        el("label", { className: "setting-row" }, `${clock(task.minute)} · ${daysLabel(tr, task.days)}`, enabled),
        note(`${task.agentName} · ${task.folder || "~/projetos"}`),
        el("div", { className: "tool-text", textContent: task.text }));
      if (task.approveAll) card.appendChild(note(tr("Aprova tudo sem perguntar", "Approves everything without asking"), "tool-risk"));
      if (task.next > 0) card.appendChild(note(`${tr("Próxima vez", "Next run")}: ${moment(task.next)}`));
      if (task.result) card.appendChild(note(`${tr("Última vez", "Last run")}: ${moment(task.last)} · ${task.result}`));
      card.appendChild(el("div", { className: "inline-form" },
        button(tr("Editar", "Edit"), () => showScheduleForm(ctx, task)),
        button(tr("Apagar", "Delete"), working(ctx, msg, async () => {
          if (!confirm(tr("Apagar esta tarefa agendada?", "Delete this scheduled task?"))) return null;
          const result = await callTool(ctx, "schedule-delete", { id: task.id });
          if (result.ok) reload();
          return result;
        }), "danger")));
      body.appendChild(card);
    }
    if (!data.tasks.length) body.appendChild(note(tr("Nenhuma tarefa agendada.", "No scheduled tasks.")));
  });
}

function showScheduleForm(ctx, task) {
  const { dom, i18n: { tr } } = ctx;
  openModal(ctx, task ? tr("Editar tarefa", "Edit task") : tr("Nova tarefa agendada", "New scheduled task"), (body) => {
    const copy = (source, label) => {
      const select = el("select", { label });
      for (const option of source.children) {
        if (!option.disabled) select.appendChild(el("option", { value: option.value, textContent: option.textContent }));
      }
      select.value = source.value;
      return select;
    };
    const agent = task ? null : copy(dom.agentSelect, tr("Agente", "Agent"));
    const project = task ? null : copy(dom.projectSelect, tr("Projeto", "Project"));
    const text = el("textarea", { rows: 4, value: task?.text || "", label: tr("Pedido ao agente", "Request to the agent"), placeholder: tr("O que o agente deve fazer", "What the agent should do") });
    const time = el("input", { type: "time", value: clock(task?.minute ?? 9 * 60), label: tr("Hora", "Time") });
    const days = WEEK.map((day) => [day, el("input", { type: "checkbox", checked: !!task?.days.includes(day) })]);
    const approve = el("input", { type: "checkbox", checked: !!task?.approveAll });
    approve.onchange = () => {
      if (approve.checked && !confirm(tr(
        "O agente fará tudo sem perguntar, inclusive ações de alto risco, sem ninguém olhando. Continuar?",
        "The agent will do everything without asking, high-risk actions included, with nobody watching. Continue?",
      ))) approve.checked = false;
    };
    const msg = note("", "tool-output");
    const save = working(ctx, msg, async () => {
      const result = await callTool(ctx, "schedule-save", {
        id: task?.id || "",
        agentId: agent?.value || "",
        folder: project?.value || "",
        text: text.value.trim(),
        minute: minuteOf(time.value),
        days: days.filter(([, box]) => box.checked).map(([day]) => day),
        approveAll: approve.checked,
      });
      if (result.ok) showSchedulesModal(ctx);
      return result;
    });
    if (task) body.appendChild(note(`${task.agentName} · ${task.folder || "~/projetos"}`));
    else body.appendChild(el("div", { className: "inline-form" }, agent, project));
    body.appendChild(text);
    body.appendChild(el("label", { className: "setting-row" }, tr("Hora (do celular)", "Time (on the phone)"), time));
    body.appendChild(el("div", { className: "inline-form" }, ...days.map(([day, box]) => el("label", { className: "toggle-chip" }, box, dayName(tr, day)))));
    body.appendChild(note(tr("Sem nenhum dia marcado, a tarefa roda uma vez.", "With no day selected, the task runs once.")));
    body.appendChild(el("label", { className: "setting-row" }, tr("Aprovar tudo sem perguntar", "Approve everything without asking"), approve));
    body.appendChild(note(tr("Sem isso, o agente espera a sua resposta quando precisar de permissão.", "Without it, the agent waits for your answer when it needs permission.")));
    body.appendChild(el("div", { className: "inline-form" },
      button(tr("Salvar", "Save"), save, "primary"),
      button(tr("Voltar", "Back"), () => showSchedulesModal(ctx))));
    body.appendChild(msg);
  });
}

// ---- Pontos ----

const MAX_PATHS = 8;

/** O que muda ao voltar a um ponto, em linhas, para confirmar. */
export function pointSummary(tr, preview) {
  const lines = [];
  for (const [label, paths] of [
    [tr("Voltam ao que eram", "Go back to what they were"), preview.changed],
    [tr("Reaparecem", "Come back"), preview.restored],
    [tr("São apagados", "Are deleted"), preview.removed],
  ]) {
    if (!paths.length) continue;
    lines.push(`${label}: ${paths.length}`, ...paths.slice(0, MAX_PATHS).map((path) => `• ${path}`));
    if (paths.length > MAX_PATHS) lines.push("…");
  }
  return lines.join("\n");
}

export function showPointsModal(ctx, folder) {
  const { tr } = ctx.i18n;
  const title = tr("Voltar a um ponto", "Go back to a point");
  if (!folder) {
    openModal(ctx, title, (body) => body.appendChild(note(tr("Os pontos valem para um projeto, e não para a raiz.", "Points exist for a project, not for the root."))));
    return Promise.resolve();
  }
  return openTool(ctx, title, "points", { folder }, (body, data) => {
    if (!data.points.length) {
      body.appendChild(note(data.skipped
        ? tr("Esta pasta é grande demais para o Jangada guardar antes de cada mensagem. Use os commits do git.", "This folder is too big for Jangada to save before each message. Use git commits.")
        : tr("Ainda não há pontos. O Jangada guarda os arquivos antes de cada mensagem que você enviar.", "No points yet. Jangada saves the files before each message you send.")));
      return;
    }
    body.appendChild(note(tr(
      "Escolha a mensagem: os arquivos do projeto voltam ao que eram antes dela. A conversa continua.",
      "Choose the message: the project's files go back to what they were before it. The conversation continues.",
    )));
    const msg = note("", "tool-output");
    body.appendChild(msg);
    for (const point of data.points) {
      const row = button(point.label || "…", working(ctx, msg, () => previewPoint(ctx, folder, point, msg)));
      body.appendChild(el("div", { className: "setting-row" }, row, moment(point.time)));
    }
  });
}

async function previewPoint(ctx, folder, point, msg) {
  const { tr } = ctx.i18n;
  const where = { folder, time: point.time, tree: point.tree };
  const seq = ctx.state.modalSeq;
  const preview = await callTool(ctx, "point-preview", where);
  if (!preview.ok || ctx.state.modalSeq !== seq) return preview;
  const summary = pointSummary(tr, preview);
  if (!summary) {
    msg.textContent = tr("Os arquivos já estão como eram nesse ponto.", "The files are already as they were at that point.");
    return null;
  }
  openModal(ctx, tr("Voltar a este ponto?", "Go back to this point?"), (body) => {
    const failed = note("", "tool-output");
    body.appendChild(note(tr(`Os arquivos voltam a antes de “${point.label}”.`, `The files go back to before “${point.label}”.`)));
    body.appendChild(el("pre", { className: "tool-output", textContent: summary }));
    body.appendChild(note(tr(
      "Os commits continuam no histórico. O estado de agora também vira um ponto, para dar para desfazer.",
      "Commits stay in the history. The current state also becomes a point, so you can undo this.",
    )));
    body.appendChild(el("div", { className: "inline-form" },
      button(tr("Voltar os arquivos", "Go back"), working(ctx, failed, async () => {
        const result = await callTool(ctx, "point-restore", { ...where, now: preview.now });
        if (result.ok) finishRestore(ctx, result);
        return result;
      }), "danger"),
      button(tr("Cancelar", "Cancel"), () => showPointsModal(ctx, folder))));
    body.appendChild(failed);
  });
  return null;
}

/** O aviso para o agente fica pronto na caixa, sem tirar o que já estava escrito. */
function finishRestore(ctx, result) {
  const { dom, i18n: { tr } } = ctx;
  const input = dom.messageInput;
  input.value = input.value.trim() ? `${input.value}\n\n${result.suggest}` : result.suggest;
  input.dispatchEvent(new Event("input"));
  openModal(ctx, tr("Os arquivos voltaram", "The files are back"), (body) => body.appendChild(note(tr(
    "Deixei na caixa de mensagem um aviso para o agente ler os arquivos de novo.",
    "A message asking the agent to read the files again is ready in the message box.",
  ))));
}

// ---- Servidores MCP e skills ----

export async function showExtrasModal(ctx, folder) {
  const { tr } = ctx.i18n;
  let skills;
  await openTool(ctx, tr("MCP e skills", "MCP and skills"), "mcp", { folder: folder || "" }, (body, data) => {
    drawServers(ctx, body, data.servers, data.folder ?? folder);
    skills = el("div", { className: "settings-group" }, note(tr("Carregando skills…", "Loading skills…")));
    body.appendChild(skills);
  });
  if (!skills) return;
  const data = await callTool(ctx, "skills", { folder });
  skills.replaceChildren();
  drawSkills(ctx, skills, data, folder);
}

function drawServers(ctx, body, servers, folder) {
  const { tr } = ctx.i18n;
  const reload = () => showExtrasModal(ctx, folder);
  const msg = note("", "tool-output");
  const intro = folder
    ? tr(
      `Marcar ou desmarcar aqui vale só para o projeto ${folder}, a partir da próxima conversa. Cada servidor ligado ocupa parte do contexto.`,
      `Toggling a server here applies only to project ${folder}, from the next conversation on. Each enabled server uses part of the context.`,
    )
    : tr(
      "Dão ferramentas novas aos agentes e rodam com o mesmo acesso deles. Cada servidor ligado consome contexto em toda mensagem — prefira ferramentas de terminal quando houver e adicione só os que você conhece.",
      "They give agents new tools and run with the same access. Each enabled server uses context on every message — prefer CLI tools when available and add only the ones you know.",
    );
  const group = el("div", { className: "settings-group" },
    el("div", { className: "section-title", textContent: tr("Servidores MCP", "MCP servers") }),
    note(intro));
  for (const server of servers) {
    const enabled = el("input", { type: "checkbox", checked: server.enabled });
    enabled.onchange = async () => {
      const payload = folder
        ? { folder, name: server.name, enabled: enabled.checked }
        : { name: server.name, enabled: enabled.checked };
      const result = await callTool(ctx, "mcp-toggle", payload);
      if (result.ok) {
        if (folder) reload();
        return;
      }
      enabled.checked = server.enabled;
      msg.textContent = toolError(tr, result);
    };
    group.appendChild(el("label", { className: "setting-row" }, server.name, enabled));
    group.appendChild(note(server.target, "tool-output"));
    if (server.override) {
      group.appendChild(note(tr("Diferente do padrão geral", "Differs from global default")));
    }
    if (server.missing.length) {
      group.appendChild(note(`${tr("Falta salvar a chave", "Missing key")}: ${server.missing.join(", ")}`, "tool-risk"));
    }
    group.appendChild(button(tr("Apagar", "Delete"), working(ctx, msg, async () => {
      if (!confirm(tr(`Apagar o servidor ${server.name}?`, `Delete the server ${server.name}?`))) return null;
      const result = await callTool(ctx, "mcp-delete", { name: server.name });
      if (result.ok) reload();
      return result;
    }), "danger"));
  }
  if (folder && servers.some((s) => s.override)) {
    group.appendChild(button(tr("Usar padrão geral neste projeto", "Use global default in this project"), working(ctx, msg, async () => {
      const result = await callTool(ctx, "mcp-reset", { folder });
      if (result.ok) reload();
      return result;
    })));
  }
  group.appendChild(msg);
  if (isPrivatePage()) group.appendChild(serverForm(ctx, msg, reload));
  else group.appendChild(note(httpsNeeded(tr)));
  body.appendChild(group);
}

function serverForm(ctx, msg, reload) {
  const { tr } = ctx.i18n;
  const field = (placeholder) => el("input", { type: "text", className: "compact-input", placeholder, label: placeholder });
  const name = field(tr("Nome", "Name"));
  const target = field(tr("Comando ou endereço https://", "Command or https:// address"));
  const values = el("textarea", { rows: 2, placeholder: tr("Variáveis, uma por linha: NOME=valor", "Variables, one per line: NAME=value"), label: tr("Variáveis", "Variables") });
  const snippet = el("textarea", { rows: 3, placeholder: tr("Ou cole a configuração em JSON", "Or paste the JSON configuration"), label: tr("Configuração em JSON", "JSON configuration") });
  return el("div", { className: "tool-form" }, name, target, values, snippet,
    button(tr("Adicionar servidor", "Add server"), working(ctx, msg, async () => {
      const result = await callTool(ctx, "mcp-add", { name: name.value, target: target.value, values: values.value, snippet: snippet.value });
      if (result.ok) reload();
      return result;
    }), "primary"));
}

function drawSkills(ctx, group, data, folder) {
  const { tr } = ctx.i18n;
  const reload = () => showExtrasModal(ctx, folder);
  const msg = note("", "tool-output");
  group.appendChild(el("div", { className: "section-title", textContent: "Skills" }));
  group.appendChild(note(tr("Instruções que o agente carrega quando a tarefa pede.", "Instructions the agent loads when a task needs them.")));
  group.appendChild(msg);
  if (!data.ok) {
    msg.textContent = toolError(tr, data);
    return;
  }
  for (const skill of data.skills) {
    const text = el("pre", { className: "tool-output hidden" });
    group.appendChild(el("div", { className: "tool-text", textContent: skill.project ? `${skill.name} · ${skill.project}` : skill.name }));
    if (skill.description) group.appendChild(note(skill.description));
    group.appendChild(el("div", { className: "inline-form" },
      button(tr("Ver", "View"), working(ctx, msg, async () => {
        if (!text.classList.toggle("hidden")) {
          const result = await callTool(ctx, "skill-read", { folder, path: skill.path });
          if (result.ok) text.textContent = result.text;
          return result;
        }
        return null;
      })),
      button(tr("Apagar", "Delete"), working(ctx, msg, async () => {
        if (!confirm(tr(`Apagar a skill ${skill.name}? A pasta ${skill.path} sai do celular.`, `Delete the skill ${skill.name}? The folder ${skill.path} leaves the phone.`))) return null;
        const result = await callTool(ctx, "skill-delete", { folder, path: skill.path });
        if (result.ok) reload();
        return result;
      }), "danger")));
    group.appendChild(text);
  }
  const name = el("input", { type: "text", className: "compact-input", placeholder: tr("nome-da-skill", "skill-name"), label: tr("Nome da skill", "Skill name") });
  const description = el("input", { type: "text", className: "compact-input", placeholder: tr("Quando usar", "When to use it"), label: tr("Descrição da skill", "Skill description") });
  const instructions = el("textarea", { rows: 4, placeholder: tr("Instruções", "Instructions"), label: tr("Instruções", "Instructions") });
  group.appendChild(el("div", { className: "tool-form" }, name, description, instructions,
    button(tr("Criar skill", "Create skill"), working(ctx, msg, async () => {
      const result = await callTool(ctx, "skill-create", { name: name.value, description: description.value, instructions: instructions.value });
      if (result.ok) reload();
      return result;
    }), "primary")));
}

// ---- Git: descartar e abrir PR ----

/** Pergunta e descarta as mudanças de um arquivo. Devolve o que mostrar, ou null se a pessoa desistiu. */
export async function discardChange(ctx, folder, change) {
  const { tr } = ctx.i18n;
  const message = change.code === "??"
    ? tr(`Apagar ${change.path}? Este arquivo nunca teve commit e não dá para desfazer.`, `Delete ${change.path}? It was never committed and this cannot be undone.`)
    : tr(`Descartar as mudanças de ${change.path}? O arquivo volta ao último commit e não dá para desfazer.`, `Discard the changes in ${change.path}? The file goes back to the last commit and this cannot be undone.`);
  if (!confirm(message)) return null;
  const result = await callTool(ctx, "discard", { folder, path: change.path, code: change.code });
  return result.ok ? tr("Mudanças descartadas.", "Changes discarded.") : toolError(tr, result);
}

export function showReviewModal(ctx, folder) {
  const { tr } = ctx.i18n;
  return openTool(ctx, tr("Abrir solicitação de revisão (PR)", "Open a pull request"), "review-prepare", { folder }, (body, draft) => {
    const title = el("input", { type: "text", className: "compact-input", value: draft.title, label: tr("Título", "Title") });
    const base = el("input", { type: "text", className: "compact-input", value: draft.base, label: tr("Branch de destino", "Target branch") });
    const text = el("textarea", { rows: 4, placeholder: tr("Descrição (opcional)", "Description (optional)"), label: tr("Descrição", "Description") });
    const msg = note("", "tool-output");
    body.appendChild(note(tr(
      `Envia a branch ${draft.branch} para ${draft.repository}. Só as mudanças com commit vão.`,
      `Pushes the branch ${draft.branch} to ${draft.repository}. Only committed changes are sent.`,
    )));
    body.appendChild(el("div", { className: "tool-form" },
      note(tr("Título", "Title")), title, note(tr("Branch de destino", "Target branch")), base, text,
      button(tr("Enviar e abrir", "Push and open"), working(ctx, msg, async () => {
        msg.textContent = tr("Enviando…", "Pushing…");
        const result = await callTool(ctx, "review-create", { folder, branch: draft.branch, base: base.value, title: title.value, body: text.value });
        if (!result.ok) return result;
        body.replaceChildren(note(tr("Solicitação de revisão aberta.", "Pull request opened.")));
        if (/^https:\/\//.test(result.url)) {
          body.appendChild(el("a", { href: result.url, target: "_blank", rel: "noopener noreferrer", textContent: result.url }));
        }
        return null;
      }), "primary")));
    body.appendChild(msg);
  });
}
