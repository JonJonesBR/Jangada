// Barra lateral (trabalhos, histórico, metadados), painel Git e painel Terminal.

import { currentChat, renderDiff } from "./logic.mjs";
import { escapeHtml } from "./markdown.mjs";
import { discardChange } from "./tools.mjs";

export const TERM_KEYS = {
  ctrlc: "\x03",
  ctrld: "\x04",
  tab: "\t",
  esc: "\x1b",
  up: "\x1b[A",
  down: "\x1b[B",
};

export async function loadMetadata(ctx) {
  const { dom, i18n, client } = ctx;
  const { tr } = i18n;
  const [agentsRes, projRes] = await Promise.all([client.api("/api/agents"), client.api("/api/projects")]);
  const agentsData = await agentsRes.json();
  const projData = await projRes.json();

  const selectedAgent = dom.agentSelect.value;
  const selectedProject = dom.projectSelect.value;
  dom.agentSelect.innerHTML = "";
  const agents = agentsData.agents || [];
  if (agents.length === 0) {
    const opt = document.createElement("option");
    opt.value = "";
    opt.disabled = true;
    opt.selected = true;
    opt.textContent = tr("Nenhum agente instalado no celular", "No agent installed on phone");
    dom.agentSelect.appendChild(opt);
  } else {
    for (const a of agents) {
      const opt = document.createElement("option");
      opt.value = a.id;
      opt.textContent = a.name;
      dom.agentSelect.appendChild(opt);
    }
  }

  dom.projectSelect.innerHTML = "";
  const rootOpt = document.createElement("option");
  rootOpt.value = "";
  rootOpt.textContent = tr("Raiz (~/projetos)", "Root (~/projetos)");
  dom.projectSelect.appendChild(rootOpt);
  for (const p of projData.projects || []) {
    const opt = document.createElement("option");
    opt.value = p.name;
    opt.textContent = p.branch ? `${p.name} (${p.branch})` : p.name;
    dom.projectSelect.appendChild(opt);
  }
  if (agents.some((agent) => agent.id === selectedAgent)) dom.agentSelect.value = selectedAgent;
  if ((projData.projects || []).some((project) => project.name === selectedProject)) {
    dom.projectSelect.value = selectedProject;
  }
  renderHistoryPanel(ctx);
}

export function renderHistoryPanel(ctx) {
  const { dom, state, i18n: { tr } } = ctx;
  const active = currentChat(state.snapshot, state.selectedKey);
  const { agentId, folder } = active || { agentId: dom.agentSelect.value, folder: dom.projectSelect.value };
  const available = agentId === "claude-code" || !!(active?.running && active.supportsHistory);
  const key = agentId ? JSON.stringify([agentId, folder, available, active?.sessionId]) : null;
  dom.historySection.classList.toggle("hidden", !key);
  if (state.historyLoadedKey === key) return;
  state.historyLoadedKey = key;
  dom.historySearch.value = "";
  dom.historyActions.classList.add("hidden");
  dom.historyActions.inert = dom.historyList.inert = false;
  dom.historySearch.disabled = dom.refreshHistoryBtn.disabled = !available;
  if (available) {
    loadHistory(ctx, agentId, folder);
  } else {
    state.historyRequest = null;
    dom.historyList.textContent = !key ? "" : active
      ? tr("Histórico indisponível para este trabalho.", "History unavailable for this job.")
      : tr("Abra um trabalho para consultar o histórico deste agente.", "Open a job to view this agent’s history.");
  }
}

export function refreshHistory(ctx) {
  if (ctx.dom.historySearch.disabled || !ctx.state.historyLoadedKey) return;
  const [agentId, folder] = JSON.parse(ctx.state.historyLoadedKey);
  return loadHistory(ctx, agentId, folder, ctx.dom.historySearch.value);
}

export async function loadHistory(ctx, agentId, folder, query = "") {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  clearTimeout(state.historySearchTimer);
  state.historySearchTimer = null;
  const request = {};
  state.historyRequest = request;
  dom.historyActions.classList.add("hidden");
  dom.historyActions.inert = dom.historyList.inert = false;
  dom.historySearch.disabled = dom.refreshHistoryBtn.disabled = false;
  dom.historyList.textContent = tr("Carregando…", "Loading…");
  try {
    const qs = new URLSearchParams({ agentId, folder });
    if (query.trim()) qs.set("q", query.trim());
    const data = await client.apiJson(`/api/history?${qs.toString()}`);
    if (state.historyRequest !== request) return;
    const convs = data.conversations || [];
    dom.historyList.replaceChildren();
    if (convs.length === 0) {
      dom.historyList.textContent = query.trim()
        ? tr("Nenhuma conversa encontrada.", "No matching conversations.")
        : tr("Sem conversas anteriores nesta pasta.", "No earlier conversations in this folder.");
      return;
    }
    const selections = new Map();
    const title = (c) => c.title || tr("Conversa sem título", "Untitled conversation");
    const canDelete = (c) => c.canDelete ?? (agentId === "claude-code");
    const canExport = (c) => c.canExport !== false;
    const selected = (allowed) => convs.filter((c) => selections.get(c.id).checked && allowed(c));
    const updateSelection = () => {
      const count = selected(() => true).length;
      dom.historySelectAll.checked = count === convs.length;
      dom.historySelectAll.indeterminate = count > 0 && count < convs.length;
      const downloads = selected(canExport).length;
      const deletions = selected(canDelete).length;
      dom.historyDownload.disabled = downloads === 0;
      dom.historyDelete.disabled = deletions === 0;
      dom.historyDownload.textContent = downloads ? tr(`Baixar (${downloads})`, `Download (${downloads})`) : tr("Baixar", "Download");
      dom.historyDelete.textContent = deletions ? tr(`Excluir (${deletions})`, `Delete (${deletions})`) : tr("Excluir", "Delete");
    };
    const setBusy = (busy) => {
      if (state.historyRequest !== request) return;
      dom.historyActions.inert = dom.historyList.inert = busy;
      dom.historySearch.disabled = dom.refreshHistoryBtn.disabled = busy;
    };

    const removeConversations = async (entries) => {
      if (!entries.length) return;
      const message = entries.length === 1
        ? tr(`Excluir a conversa "${title(entries[0])}" do histórico?`, `Delete "${title(entries[0])}" from history?`)
        : tr(`Excluir ${entries.length} conversas do histórico?`, `Delete ${entries.length} conversations from history?`);
      if (!confirm(message)) return;

      // A exclusão da conversa ativa pode encerrar o agente que fornece o histórico.
      const activeId = currentChat(state.snapshot, state.selectedKey)?.sessionId;
      const ordered = [...entries].sort((a, b) => Number(a.id === activeId) - Number(b.id === activeId));
      setBusy(true);
      dom.historyDelete.textContent = tr("Excluindo…", "Deleting…");
      let removed = 0;
      let failures = 0;
      try {
        for (const c of ordered) {
          try {
            await client.apiJson("/api/history/delete", {
              method: "POST",
              body: JSON.stringify({ agentId, folder, id: c.id }),
            });
            removed++;
          } catch (err) {
            if (err.message === "unauthorized") break;
            failures++;
          }
        }
        if (failures) {
          alert(tr(
            `Não foi possível excluir ${failures} de ${entries.length}. Encerre turnos ou terminais em uso e tente novamente.`,
            `Could not delete ${failures} of ${entries.length}. Finish active turns or terminals and try again.`,
          ));
        }
      } finally {
        setBusy(false);
        if (state.historyRequest === request) {
          if (removed) refreshHistory(ctx);
          else updateSelection();
        }
      }
    };

    for (const c of convs) {
      const row = document.createElement("div");
      row.className = "history-row";
      const checkbox = document.createElement("input");
      checkbox.type = "checkbox";
      checkbox.setAttribute("aria-label", tr(`Selecionar ${title(c)}`, `Select ${title(c)}`));
      checkbox.onchange = updateSelection;
      selections.set(c.id, checkbox);
      row.appendChild(checkbox);
      const open = document.createElement("button");
      open.type = "button";
      open.className = "chat-item-btn";
      open.textContent = title(c);
      if (c.snippet) {
        const snippet = document.createElement("span");
        snippet.className = "history-snippet";
        snippet.textContent = c.snippet;
        open.appendChild(snippet);
      }
      open.onclick = async () => {
        setBusy(true);
        try {
          const data = await client.apiJson("/api/chats/open", {
            method: "POST",
            body: JSON.stringify({ agentId, folder, resume: c.id, restart: true }),
          });
          if (data.key) {
            applyOpenedChat(ctx, data);
            dom.sidebar.classList.remove("open");
            ctx.renderAll();
          }
        } catch (err) {
          if (err.message !== "unauthorized") alert(tr("Não foi possível abrir a conversa.", "Could not open the conversation."));
        } finally {
          setBusy(false);
        }
      };
      row.appendChild(open);
      if (canDelete(c)) {
        const remove = document.createElement("button");
        remove.type = "button";
        remove.className = "btn danger tiny";
        remove.textContent = tr("Excluir", "Delete");
        remove.setAttribute("aria-label", tr(`Excluir conversa ${title(c)}`, `Delete conversation ${title(c)}`));
        remove.onclick = () => removeConversations([c]);
        row.appendChild(remove);
      }
      dom.historyList.appendChild(row);
    }
    dom.historySelectAll.onchange = () => {
      for (const checkbox of selections.values()) checkbox.checked = dom.historySelectAll.checked;
      updateSelection();
    };
    dom.historyDelete.onclick = () => removeConversations(selected(canDelete));
    dom.historyDownload.onclick = async () => {
      const entries = selected(canExport);
      if (!entries.length) return;
      setBusy(true);
      dom.historyDownload.textContent = tr("Preparando…", "Preparing…");
      const parts = [];
      let failures = 0;
      try {
        for (const c of entries) {
          try {
            const response = await client.api("/api/history/export", {
              method: "POST",
              body: JSON.stringify({ agentId, folder, id: c.id, title: title(c) }),
            });
            if (!response.ok) throw new Error(`HTTP ${response.status}`);
            const markdown = await response.blob();
            if (parts.length) parts.push("\n\n---\n\n");
            parts.push(markdown);
          } catch (err) {
            if (err.message === "unauthorized") break;
            failures++;
          }
        }
        if (parts.length) {
          const file = new Blob(parts, { type: "text/markdown;charset=utf-8" });
          const url = URL.createObjectURL(file);
          const link = document.createElement("a");
          link.href = url;
          link.download = "jangada-historico.md";
          link.click();
          setTimeout(() => URL.revokeObjectURL(url), 1000);
        }
        if (failures) {
          alert(tr(
            `Não foi possível baixar ${failures} de ${entries.length} conversas.`,
            `Could not download ${failures} of ${entries.length} conversations.`,
          ));
        }
      } finally {
        setBusy(false);
        if (state.historyRequest === request) updateSelection();
      }
    };
    updateSelection();
    dom.historyActions.classList.remove("hidden");
    if (!convs.some(canDelete)) {
      const note = document.createElement("div");
      note.className = "muted small-text";
      note.textContent = tr("Este agente não oferece exclusão pelo histórico.", "This agent does not support deleting history.");
      dom.historyList.appendChild(note);
    }
  } catch {
    if (state.historyRequest === request) dom.historyList.textContent = tr("Erro ao carregar histórico.", "Error loading history.");
  }
}

export function renderSidebar(ctx) {
  const { dom, state, i18n } = ctx;
  const { tr } = i18n;
  const chats = state.snapshot.chats || [];
  const active = currentChat(state.snapshot, state.selectedKey);
  if (active && active.key !== state.selectedKey) {
    state.selectedKey = active.key;
    localStorage.setItem("jangada_selected_key", state.selectedKey);
  }

  const chatSig = JSON.stringify([
    state.selectedKey || "",
    chats.map((c) => [
      c.key,
      c.agentName,
      c.folder || "",
      c.state,
      c.pendingPermissions || 0,
      !!c.running,
      !!c.busy,
      !!c.canResume,
    ]),
  ]);
  if (state.sidebarChatsSig !== chatSig) {
    state.sidebarChatsSig = chatSig;
    dom.chatsList.innerHTML = "";
    if (chats.length === 0) {
      dom.chatsList.innerHTML = `<div class="muted">${tr("Nenhum trabalho aberto.", "No open jobs.")}</div>`;
    } else {
      for (const c of chats) {
        const btn = document.createElement("div");
        btn.className = `chat-item-btn ${active && active.key === c.key ? "active" : ""}`;
        const folderLabel = c.folder || tr("Raiz (~/projetos)", "Root (~/projetos)");
        const permBadge = c.pendingPermissions > 0 ? ` · ${c.pendingPermissions} perm.` : "";
        const canSleep = c.running && !c.busy && c.canResume;
        btn.innerHTML = `
          <div class="chat-item-top">
            <span>${escapeHtml(c.agentName)}</span>
            <span class="chat-row-actions">
              <span class="state-pill state-${escapeHtml(c.state)}">${escapeHtml(c.state)}</span>
              ${canSleep ? `<button type="button" class="btn ghost tiny sleep-chat-btn" title="${tr("Colocar para dormir", "Put to sleep")}">💤</button>` : ""}
              <button type="button" class="btn ghost tiny close-chat-btn" title="${tr("Fechar trabalho", "Close job")}">×</button>
            </span>
          </div>
          <div class="chat-item-sub">${escapeHtml(folderLabel)}${escapeHtml(permBadge)}</div>
        `;
        btn.onclick = () => {
          state.selectedKey = c.key;
          localStorage.setItem("jangada_selected_key", state.selectedKey);
          dom.sidebar.classList.remove("open");
          closeTerminalPanel(ctx, true);
          closeGitPanel(ctx);
          ctx.renderAll();
        };
        const sleepBtn = btn.querySelector(".sleep-chat-btn");
        if (sleepBtn) {
          sleepBtn.onclick = async (ev) => {
            ev.stopPropagation();
            await sleepChatJob(ctx, c.key);
          };
        }
        btn.querySelector(".close-chat-btn").onclick = async (ev) => {
          ev.stopPropagation();
          await closeChatJob(ctx, c.key);
        };
        dom.chatsList.appendChild(btn);
      }
    }
  }

  renderHistoryPanel(ctx);

  const terms = state.snapshot.terminals || [];
  const termSig = JSON.stringify([
    state.activeTermHandle || "",
    terms.map((t) => [t.handle, t.title, t.folder || "", !!t.running]),
  ]);
  if (state.sidebarTermsSig === termSig) return;
  state.sidebarTermsSig = termSig;
  dom.terminalsList.innerHTML = "";
  if (terms.length === 0) {
    dom.terminalsList.innerHTML = `<div class="muted">${tr("Nenhum terminal aberto.", "No open terminals.")}</div>`;
  } else {
    for (const t of terms) {
      const btn = document.createElement("div");
      btn.className = `chat-item-btn ${state.activeTermHandle === t.handle ? "active" : ""}`;
      const folderLabel = t.folder || tr("Raiz (~/projetos)", "Root (~/projetos)");
      btn.innerHTML = `
        <div class="chat-item-top">
          <span>&gt;_ ${escapeHtml(t.title)}</span>
          <span class="chat-row-actions">
            <span class="state-pill ${t.running ? "state-READY" : "state-STOPPED"}">${t.running ? tr("ATIVO", "ACTIVE") : tr("FIM", "DONE")}</span>
            <button type="button" class="btn ghost tiny close-term-btn" title="${tr("Encerrar terminal", "Close terminal")}">×</button>
          </span>
        </div>
        <div class="chat-item-sub">${escapeHtml(folderLabel)}</div>
      `;
      btn.onclick = () => {
        dom.sidebar.classList.remove("open");
        openTerminalPanel(ctx, t.handle);
      };
      btn.querySelector(".close-term-btn").onclick = async (ev) => {
        ev.stopPropagation();
        await closeTerminalJob(ctx, t.handle);
      };
      dom.terminalsList.appendChild(btn);
    }
  }
}

export function applyOpenedChat(ctx, data) {
  const { state } = ctx;
  state.selectedKey = data.key;
  localStorage.setItem("jangada_selected_key", state.selectedKey);
  if (data.chat) {
    const chats = Array.isArray(state.snapshot?.chats) ? [...state.snapshot.chats] : [];
    const idx = chats.findIndex((item) => item.key === data.key);
    if (idx >= 0) chats[idx] = data.chat; else chats.push(data.chat);
    state.snapshot = { ...(state.snapshot || { terminals: [] }), chats };
  }
}

export async function openChatJob(ctx, agentId, folder) {
  const { dom, state, i18n: { tr }, client } = ctx;
  if (!agentId) return false;
  const res = await client.api("/api/chats/open", {
    method: "POST",
    body: JSON.stringify({ agentId, folder }),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || data.ok === false || !data.key) {
    if (data.error === "max_chats_reached") {
      alert(tr(
        "Não há memória para abrir outro agente agora. Feche um trabalho ou ponha outro para dormir.",
        "Not enough memory to open another agent right now. Close a job or put another one to sleep.",
      ));
    } else if (data.error === "linux_not_ready") {
      alert(tr("O Linux ainda não está pronto.", "Linux is not ready yet."));
    } else if (data.error === "backup_busy") {
      alert(tr("Há um backup ou restauração em andamento.", "A backup or restore is currently in progress."));
    } else {
      alert(tr(
        `Não foi possível abrir o trabalho (${data.error || `HTTP ${res.status}`}).`,
        `Could not open job (${data.error || `HTTP ${res.status}`}).`,
      ));
    }
    return false;
  }
  applyOpenedChat(ctx, data);
  closeTerminalPanel(ctx, true);
  closeGitPanel(ctx);
  dom.sidebar?.classList?.remove("open");
  ctx.renderAll?.();
  return true;
}

export async function closeChatJob(ctx, key) {
  const { state, i18n: { tr }, client } = ctx;
  const res = await client.api("/api/chats/close", {
    method: "POST",
    body: JSON.stringify({ key }),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || data.ok === false) {
    alert(tr(
      `Não foi possível fechar o trabalho (${data.error || `HTTP ${res.status}`}).`,
      `Could not close job (${data.error || `HTTP ${res.status}`}).`,
    ));
    return false;
  }
  if (Array.isArray(state.snapshot?.chats)) {
    const remaining = state.snapshot.chats.filter((item) => item.key !== key);
    state.snapshot = { ...state.snapshot, chats: remaining };
    if (state.selectedKey === key) {
      state.selectedKey = remaining[0]?.key || null;
      if (state.selectedKey) localStorage.setItem("jangada_selected_key", state.selectedKey);
      else localStorage.removeItem("jangada_selected_key");
    }
  }
  ctx.renderAll?.();
  return true;
}

export async function sleepChatJob(ctx, key) {
  const { state, i18n: { tr }, client } = ctx;
  const res = await client.api("/api/chats/sleep", {
    method: "POST",
    body: JSON.stringify({ key }),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || data.ok === false) {
    alert(tr(
      `Não foi possível colocar o trabalho para dormir (${data.error || `HTTP ${res.status}`}).`,
      `Could not put job to sleep (${data.error || `HTTP ${res.status}`}).`,
    ));
    return false;
  }
  if (Array.isArray(state.snapshot?.chats)) {
    const chats = state.snapshot.chats.map((item) => (
      item.key === key ? { ...item, running: false, state: "ASLEEP" } : item
    ));
    state.snapshot = { ...state.snapshot, chats };
  }
  ctx.renderAll?.();
  return true;
}

/** Abre um terminal novo na pasta e mostra a tela dele. */
export async function createTerminalJob(ctx, folder) {
  const { i18n: { tr }, client } = ctx;
  const res = await client.api("/api/terminals/create", {
    method: "POST",
    body: JSON.stringify({ folder }),
  });
  const data = await res.json().catch(() => ({}));
  if (data.ok && data.handle) {
    openTerminalPanel(ctx, data.handle);
    return true;
  }
  if (data.error === "max_terminals_reached") {
    alert(tr("Há terminais demais rodando. Feche um para abrir outro.", "Too many terminals are running. Close one to open another."));
  } else if (data.error === "backup_busy") {
    alert(tr("Há um backup ou restauração em andamento.", "A backup or restore is currently in progress."));
  } else {
    alert(tr(
      `Não foi possível abrir o terminal (${data.error || `HTTP ${res.status}`}).`,
      `Could not open the terminal (${data.error || `HTTP ${res.status}`}).`,
    ));
  }
  return false;
}

export async function closeTerminalJob(ctx, handle) {
  const { state, i18n: { tr }, client } = ctx;
  const res = await client.api("/api/terminals/close", {
    method: "POST",
    body: JSON.stringify({ handle }),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || data.ok === false) {
    alert(tr(
      `Não foi possível encerrar o terminal (${data.error || `HTTP ${res.status}`}).`,
      `Could not close terminal (${data.error || `HTTP ${res.status}`}).`,
    ));
    return false;
  }
  if (Array.isArray(state.snapshot?.terminals)) {
    state.snapshot = {
      ...state.snapshot,
      terminals: state.snapshot.terminals.filter((item) => item.handle !== handle),
    };
  }
  if (state.activeTermHandle === handle) closeTerminalPanel(ctx);
  else ctx.renderAll?.();
  return true;
}

export function currentGitFolder(ctx) {
  const { dom, state } = ctx;
  const chat = currentChat(state.snapshot, state.selectedKey);
  return chat ? chat.folder : (dom.projectSelect.value || "");
}

export function showGitOutput(ctx, text) {
  const { gitOutput } = ctx.dom;
  if (!text) {
    gitOutput.classList.add("hidden");
    gitOutput.textContent = "";
  } else {
    gitOutput.textContent = text;
    gitOutput.classList.remove("hidden");
  }
}

export function refreshGitFilesActive(ctx) {
  const { dom, state } = ctx;
  dom.gitFiles.querySelectorAll(".git-file-btn").forEach((btn) => {
    const p = btn.dataset.path || "";
    btn.classList.toggle("active", p === state.selectedGitPath);
  });
}

export async function loadGitDiff(ctx, path) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  state.selectedGitPath = path || "";
  dom.gitDiffView.innerHTML = `<div class="muted">${tr("Carregando diff…", "Loading diff…")}</div>`;
  try {
    const qs = new URLSearchParams({ folder: currentGitFolder(ctx) });
    if (state.selectedGitPath) qs.set("path", state.selectedGitPath);
    const res = await client.api(`/api/git/diff?${qs.toString()}`);
    const data = await res.json();
    if (!data.diff || !data.diff.trim()) {
      dom.gitDiffView.innerHTML = `<div class="muted">${tr("Sem alterações para exibir.", "No changes to display.")}</div>`;
    } else {
      dom.gitDiffView.innerHTML = renderDiff(data.diff);
    }
  } catch {
    dom.gitDiffView.innerHTML = `<div class="muted">${tr("Erro ao carregar diff.", "Error loading diff.")}</div>`;
  }
}

/** Arquivos do commit: sem nada desmarcado, o celular inclui tudo (até o que não coube na lista). */
export function gitCommitPaths({ state }) {
  if (state.gitExcluded.size === 0) return {};
  return { paths: state.gitChanges.filter((path) => !state.gitExcluded.has(path)) };
}

function updateCommitButton({ dom, state, i18n: { tr } }) {
  const selected = state.gitChanges.length - state.gitExcluded.size;
  dom.gitCommitBtn.textContent = state.gitExcluded.size === 0
    ? tr("Commitar tudo", "Commit all")
    : tr(`Commitar ${selected}`, `Commit ${selected}`);
  dom.gitCommitBtn.disabled = state.gitChanges.length > 0 && selected === 0;
}

export async function refreshGitStatus(ctx) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  dom.gitFiles.innerHTML = `<div class="muted">${tr("Carregando…", "Loading…")}</div>`;
  dom.gitDiffView.innerHTML = "";
  try {
    const qs = new URLSearchParams({ folder: currentGitFolder(ctx) });
    const res = await client.api(`/api/git/status?${qs.toString()}`);
    const data = await res.json();
    if (!data.ok) {
      dom.gitBranch.textContent = "";
      dom.gitFiles.innerHTML = `<div class="muted">${tr("Linux ainda não está pronto.", "Linux is not ready yet.")}</div>`;
      return;
    }
    if (!data.isRepo) {
      dom.gitBranch.textContent = tr("Sem Git", "No Git");
      dom.gitFiles.innerHTML = `<div class="muted">${tr("Esta pasta não é um repositório Git.", "This folder is not a Git repository.")}</div>`;
      return;
    }
    dom.gitBranch.textContent = data.branch || tr("HEAD solto", "detached HEAD");
    const changes = data.changes || [];
    state.gitChanges = changes.map((ch) => ch.path);
    state.gitExcluded = new Set(state.gitChanges.filter((path) => state.gitExcluded.has(path)));
    updateCommitButton(ctx);
    dom.gitFiles.innerHTML = "";
    if (changes.length === 0) {
      dom.gitFiles.innerHTML = `<div class="muted">${tr("Árvore limpa.", "Clean working tree.")}</div>`;
      dom.gitDiffView.innerHTML = `<div class="muted">${tr("Nenhuma alteração pendente.", "No pending changes.")}</div>`;
      return;
    }
    const allBtn = document.createElement("button");
    allBtn.type = "button";
    allBtn.className = `git-file-btn ${state.selectedGitPath === "" ? "active" : ""}`;
    allBtn.innerHTML = `<span class="git-code-badge">*</span><span>${tr(`Todas as alterações (${changes.length})`, `All changes (${changes.length})`)}</span>`;
    allBtn.onclick = () => {
      state.selectedGitPath = "";
      refreshGitFilesActive(ctx);
      loadGitDiff(ctx, "");
    };
    dom.gitFiles.appendChild(allBtn);

    for (const ch of changes) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.dataset.path = ch.path;
      btn.className = `git-file-btn ${state.selectedGitPath === ch.path ? "active" : ""}`;
      btn.innerHTML = `<span class="git-code-badge">${escapeHtml(ch.code.trim() || "?")}</span><span>${escapeHtml(ch.path)}</span>`;
      btn.onclick = () => {
        state.selectedGitPath = ch.path;
        refreshGitFilesActive(ctx);
        loadGitDiff(ctx, ch.path);
      };
      const include = document.createElement("input");
      include.type = "checkbox";
      include.checked = !state.gitExcluded.has(ch.path);
      include.setAttribute("aria-label", tr(`Incluir ${ch.path} no commit`, `Include ${ch.path} in the commit`));
      include.onchange = () => {
        if (include.checked) state.gitExcluded.delete(ch.path);
        else state.gitExcluded.add(ch.path);
        updateCommitButton(ctx);
      };
      const row = document.createElement("div");
      row.className = "git-file-row";
      row.appendChild(include);
      row.appendChild(btn);
      const discard = document.createElement("button");
      discard.type = "button";
      discard.className = "btn ghost tiny";
      discard.textContent = tr("Descartar", "Discard");
      discard.setAttribute("aria-label", tr(`Descartar as mudanças de ${ch.path}`, `Discard the changes in ${ch.path}`));
      discard.onclick = async () => {
        const text = await discardChange(ctx, currentGitFolder(ctx), ch);
        if (text === null) return;
        showGitOutput(ctx, text);
        refreshGitStatus(ctx);
      };
      row.appendChild(discard);
      dom.gitFiles.appendChild(row);
    }
    loadGitDiff(ctx, state.selectedGitPath);
  } catch {
    dom.gitFiles.innerHTML = `<div class="muted">${tr("Erro ao consultar Git.", "Error querying Git.")}</div>`;
  }
}

export function openGitPanel(ctx) {
  const { dom, state } = ctx;
  closeTerminalPanel(ctx, false);
  state.gitOpen = true;
  state.selectedGitPath = "";
  state.gitExcluded = new Set();
  showGitOutput(ctx, "");
  dom.messagesEl.classList.add("hidden");
  dom.statusStrip.classList.add("hidden");
  dom.composerWrap.classList.add("hidden");
  dom.gitPanel.classList.remove("hidden");
  refreshGitStatus(ctx);
}

export function closeGitPanel(ctx) {
  const { dom, state } = ctx;
  state.gitOpen = false;
  dom.gitPanel.classList.add("hidden");
  if (!state.activeTermHandle) {
    dom.messagesEl.classList.remove("hidden");
    if (currentChat(state.snapshot, state.selectedKey)) dom.composerWrap.classList.remove("hidden");
  }
}

export async function runGitSync(ctx, action) {
  const { i18n, client } = ctx;
  const { tr } = i18n;
  showGitOutput(ctx, tr(`Executando git ${action}…`, `Running git ${action}…`));
  const res = await client.api("/api/git/sync", {
    method: "POST",
    body: JSON.stringify({ folder: currentGitFolder(ctx), action }),
  });
  const data = await res.json();
  showGitOutput(ctx, data.output || (data.ok ? tr(`git ${action} concluído.`, `git ${action} completed.`) : tr(`Falha em git ${action}.`, `git ${action} failed.`)));
  if (action === "pull" && data.ok) refreshGitStatus(ctx);
}

export function renderTerminalScreen(ctx, data) {
  const { dom, i18n } = ctx;
  const { tr } = i18n;
  dom.termTitle.textContent = `${data.title || "Terminal"}${data.folder ? ` · ${data.folder}` : ""}`;
  dom.termStatus.textContent = data.running ? tr("Ativo", "Active") : tr("Encerrado", "Closed");
  const nearBottom = dom.termScreen.scrollHeight - dom.termScreen.scrollTop - dom.termScreen.clientHeight < 100;
  dom.termScreen.textContent = data.text || "";
  if (nearBottom) {
    dom.termScreen.scrollTop = dom.termScreen.scrollHeight;
  }
}

function syncTerminalSize(ctx) {
  const { dom, state, client } = ctx;
  const handle = state.activeTermHandle;
  if (!handle || !dom.termScreen) return;
  const w = dom.termScreen.clientWidth || 0;
  const h = dom.termScreen.clientHeight || 0;
  if (w <= 0 || h <= 0) return;
  const cols = Math.max(20, Math.min(300, Math.floor((w - 24) / 8.2)));
  const rows = Math.max(8, Math.min(120, Math.floor((h - 24) / 18)));
  if (state.lastTermSize === `${cols}x${rows}`) return;
  state.lastTermSize = `${cols}x${rows}`;
  client.api("/api/terminals/resize", {
    method: "POST",
    body: JSON.stringify({ handle, cols, rows }),
  }).catch(() => {});
}

export function openTerminalPanel(ctx, handle) {
  const { dom, state, client } = ctx;
  if (state.termEventSource) {
    state.termEventSource.close();
    state.termEventSource = null;
  }
  if (state.termResizeObserver) {
    state.termResizeObserver.disconnect();
    state.termResizeObserver = null;
  }
  state.lastTermSize = "";
  state.gitOpen = false;
  dom.gitPanel.classList.add("hidden");
  state.activeTermHandle = handle;
  dom.messagesEl.classList.add("hidden");
  dom.statusStrip.classList.add("hidden");
  dom.composerWrap.classList.add("hidden");
  dom.terminalPanel.classList.remove("hidden");
  renderSidebar(ctx);

  state.termEventSource = client.connectTerminalStream(handle, {
    isActive: () => !!state.activeTermHandle,
    onChunk: (data) => renderTerminalScreen(ctx, data),
    onClosed: () => closeTerminalPanel(ctx, true),
  });
  syncTerminalSize(ctx);
  if (typeof ResizeObserver !== "undefined" && dom.termScreen) {
    let resizeTimer = null;
    state.termResizeObserver = new ResizeObserver(() => {
      clearTimeout(resizeTimer);
      resizeTimer = setTimeout(() => syncTerminalSize(ctx), 150);
    });
    state.termResizeObserver.observe(dom.termScreen);
  }
  dom.termScreen.focus();
}

export function closeTerminalPanel(ctx, showChat = true) {
  const { dom, state } = ctx;
  if (state.termEventSource) {
    state.termEventSource.close();
    state.termEventSource = null;
  }
  if (state.termResizeObserver) {
    state.termResizeObserver.disconnect();
    state.termResizeObserver = null;
  }
  state.lastTermSize = "";
  state.activeTermHandle = null;
  dom.terminalPanel.classList.add("hidden");
  if (showChat && !state.gitOpen) {
    dom.messagesEl.classList.remove("hidden");
    if (currentChat(state.snapshot, state.selectedKey)) dom.composerWrap.classList.remove("hidden");
  }
  renderSidebar(ctx);
}

export async function sendTermData(ctx, data) {
  const { state, client } = ctx;
  if (!state.activeTermHandle || !data) return;
  await client.api("/api/terminals/input", {
    method: "POST",
    body: JSON.stringify({ handle: state.activeTermHandle, data }),
  });
}
