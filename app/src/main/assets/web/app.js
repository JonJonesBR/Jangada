// Ponto de entrada da Web UI do Jangada: estado compartilhado, bootstrap e eventos DOM.

import { applyStaticI18n, createI18n } from "./i18n.mjs";
import { currentChat, formatClock, latestUnseenNotice, totalPendingPermissions } from "./logic.mjs";
import { createClient } from "./api.mjs";
import {
  clearComposerForCommand,
  renderChat,
  renderPendingAttachments,
  showHistoryFor,
  startNewConversation,
  updateSlashPopover,
  addAttachments,
} from "./chat.mjs";
import {
  gitCommitPaths,
  TERM_KEYS,
  closeGitPanel,
  closeTerminalPanel,
  createTerminalJob,
  currentGitFolder,
  loadHistory,
  refreshHistory,
  renderHistoryPanel,
  loadMetadata,
  openChatJob,
  openGitPanel,
  openTerminalPanel,
  refreshGitStatus,
  renderSidebar,
  runGitSync,
  sendTermData,
  showGitOutput,
} from "./panels.mjs";
import {
  closeModal,
  showAttachmentsModal,
  showCatalogModal,
  showContextModal,
  showHandoffModal,
  showLimitsModal,
  showModelModal,
  showProjectsModal,
  showSettingsModal,
  showSystemModal,
} from "./modals.mjs";
import { showExtrasModal, showPointsModal, showReviewModal, showSchedulesModal } from "./tools.mjs";

const dom = {
  authScreen: document.getElementById("auth-screen"),
  appScreen: document.getElementById("app-screen"),
  authForm: document.getElementById("auth-form"),
  pinInput: document.getElementById("pin-input"),
  authError: document.getElementById("auth-error"),
  logoutBtn: document.getElementById("logout-btn"),
  catalogBtn: document.getElementById("catalog-btn"),
  projectsBtn: document.getElementById("projects-btn"),
  systemBtn: document.getElementById("system-btn"),
  schedulesBtn: document.getElementById("schedules-btn"),
  extrasBtn: document.getElementById("extras-btn"),
  pointsBtn: document.getElementById("points-btn"),
  gitReviewBtn: document.getElementById("git-review-btn"),
  settingsBtn: document.getElementById("settings-btn"),
  storedAttachmentsBtn: document.getElementById("stored-attachments-btn"),
  sidebar: document.getElementById("sidebar"),
  menuToggle: document.getElementById("menu-toggle"),
  chatsList: document.getElementById("chats-list"),
  newChatForm: document.getElementById("new-chat-form"),
  agentSelect: document.getElementById("agent-select"),
  projectSelect: document.getElementById("project-select"),
  historySection: document.getElementById("history-section"),
  historySearch: document.getElementById("history-search"),
  historyList: document.getElementById("history-list"),
  historyActions: document.getElementById("history-actions"),
  historySelectAll: document.getElementById("history-select-all"),
  historyDownload: document.getElementById("history-download"),
  historyDelete: document.getElementById("history-delete"),
  refreshHistoryBtn: document.getElementById("refresh-history-btn"),
  toggleProjectToolsBtn: document.getElementById("toggle-project-tools"),
  projectTools: document.getElementById("project-tools"),
  createProjectForm: document.getElementById("create-project-form"),
  newProjectName: document.getElementById("new-project-name"),
  newProjectGit: document.getElementById("new-project-git"),
  cloneProjectForm: document.getElementById("clone-project-form"),
  cloneUrl: document.getElementById("clone-url"),
  cloneFolder: document.getElementById("clone-folder"),
  projectToolsMsg: document.getElementById("project-tools-msg"),
  connBanner: document.getElementById("conn-banner"),
  connBannerText: document.getElementById("conn-banner-text"),
  connRetry: document.getElementById("conn-retry"),
  connSub: document.getElementById("conn-sub"),
  connLabel: document.getElementById("conn-label"),
  noticeBanner: document.getElementById("notice-banner"),
  noticeText: document.getElementById("notice-text"),
  noticeDismiss: document.getElementById("notice-dismiss"),
  chatTitle: document.getElementById("chat-title"),
  chatSubtitle: document.getElementById("chat-subtitle"),
  chatTopActions: document.getElementById("chat-top-actions"),
  chatQuickbar: document.getElementById("chat-quickbar"),
  newConvBtn: document.getElementById("new-conv-btn"),
  openTermBtn: document.getElementById("open-term-btn"),
  exportChatBtn: document.getElementById("export-chat-btn"),
  handoffBtn: document.getElementById("handoff-btn"),
  chipModel: document.getElementById("chip-model"),
  modeSelect: document.getElementById("mode-select"),
  autoApproveToggle: document.getElementById("auto-approve-toggle"),
  viewSelect: document.getElementById("view-select"),
  chipContext: document.getElementById("chip-context"),
  chipLimits: document.getElementById("chip-limits"),
  stopBtn: document.getElementById("stop-btn"),
  messagesEl: document.getElementById("messages"),
  emptyState: document.getElementById("empty-state"),
  statusStrip: document.getElementById("status-strip"),
  composerWrap: document.getElementById("composer-wrap"),
  slashPopover: document.getElementById("slash-popover"),
  pendingAttachmentsEl: document.getElementById("pending-attachments"),
  composer: document.getElementById("composer"),
  fileInput: document.getElementById("file-input"),
  attachBtn: document.getElementById("attach-btn"),
  messageInput: document.getElementById("message-input"),
  chatMain: document.querySelector(".chat-main"),
  gitToggleBtn: document.getElementById("git-toggle-btn"),
  gitPanel: document.getElementById("git-panel"),
  gitBranch: document.getElementById("git-branch"),
  gitRefreshBtn: document.getElementById("git-refresh-btn"),
  gitPullBtn: document.getElementById("git-pull-btn"),
  gitPushBtn: document.getElementById("git-push-btn"),
  gitBackBtn: document.getElementById("git-back-btn"),
  gitFiles: document.getElementById("git-files"),
  gitDiffView: document.getElementById("git-diff-view"),
  gitCommitForm: document.getElementById("git-commit-form"),
  gitCommitMsg: document.getElementById("git-commit-msg"),
  gitCommitBtn: document.getElementById("git-commit-btn"),
  gitOutput: document.getElementById("git-output"),
  terminalsList: document.getElementById("terminals-list"),
  newTerminalBtn: document.getElementById("new-terminal-btn"),
  terminalPanel: document.getElementById("terminal-panel"),
  termTitle: document.getElementById("term-title"),
  termStatus: document.getElementById("term-status"),
  termScreen: document.getElementById("term-screen"),
  termInputForm: document.getElementById("term-input-form"),
  termCmdInput: document.getElementById("term-cmd-input"),
  termCloseBtn: document.getElementById("term-close-btn"),
  termBackBtn: document.getElementById("term-back-btn"),
  modalBackdrop: document.getElementById("modal-backdrop"),
  modalTitle: document.getElementById("modal-title"),
  modalBody: document.getElementById("modal-body"),
  modalClose: document.getElementById("modal-close"),
};

const state = {
  snapshot: { chats: [], terminals: [] },
  selectedKey: localStorage.getItem("jangada_selected_key") || null,
  viewMode: localStorage.getItem("jangada_view_mode") || "normal",
  eventSource: null,
  lastSnapshotAt: null,
  disconnectedAt: null,
  historyLoadedKey: null,
  gitOpen: false,
  gitChanges: [],
  gitExcluded: new Set(),
  selectedGitPath: "",
  pendingAttachments: new Map(),
  sending: new Set(),
  composerKey: null,
  historySearchTimer: null,
  activeTermHandle: null,
  termEventSource: null,
  busyTimer: null,
  busyBaseSec: 0,
  busyBaseAt: 0,
  catalogTimer: null,
  catalogHadRunning: false,
  backupFrame: null,
};

dom.viewSelect.value = state.viewMode;

const i18n = createI18n();
const { tr } = i18n;
applyStaticI18n(document, tr, i18n.htmlLang);

function fallbackCopyText(str) {
  try {
    const ta = document.createElement("textarea");
    ta.value = str;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.top = "-9999px";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    const ok = document.execCommand("copy");
    document.body.removeChild(ta);
    return !!ok;
  } catch {
    return false;
  }
}

function copyToClipboard(text) {
  const str = String(text || "");
  if (navigator.clipboard && window.isSecureContext) {
    return navigator.clipboard.writeText(str).then(() => true).catch(() => fallbackCopyText(str));
  }
  return Promise.resolve(fallbackCopyText(str));
}

function showAuth(msg) {
  if (state.eventSource) {
    state.eventSource.close();
    state.eventSource = null;
  }
  if (state.termEventSource) {
    state.termEventSource.close();
    state.termEventSource = null;
  }
  if (state.busyTimer) {
    clearInterval(state.busyTimer);
    state.busyTimer = null;
  }
  if (state.catalogTimer) {
    clearTimeout(state.catalogTimer);
    state.catalogTimer = null;
  }
  if (state.historySearchTimer) {
    clearTimeout(state.historySearchTimer);
    state.historySearchTimer = null;
  }
  closeModal(ctx);
  dom.appScreen.classList.add("hidden");
  dom.authScreen.classList.remove("hidden");
  if (msg) {
    dom.authError.textContent = msg;
    dom.authError.classList.remove("hidden");
  } else {
    dom.authError.classList.add("hidden");
  }
  dom.pinInput.focus();
}

function showApp() {
  dom.authScreen.classList.add("hidden");
  dom.appScreen.classList.remove("hidden");
}

function renderAll() {
  const totalPending = totalPendingPermissions(state.snapshot);
  document.title = totalPending > 0 ? `(${totalPending}) Jangada` : "Jangada";
  renderNotices();
  renderSidebar(ctx);
  renderChat(ctx);
  const chat = currentChat(state.snapshot, state.selectedKey);
  const key = chat?.key ?? null;
  if (state.composerKey !== key) {
    state.composerKey = key;
    dom.messageInput.value = key ? localStorage.getItem(`jangada_draft_${key}`) || "" : "";
    dom.messageInput.style.height = "auto";
    dom.messageInput.style.height = `${Math.min(dom.messageInput.scrollHeight, 160)}px`;
    renderPendingAttachments(ctx);
  }
  dom.composer.querySelector('[type="submit"]').disabled = state.sending.has(key);
}

function setConnection(connected) {
  dom.connBanner.classList.toggle("hidden", connected);
  dom.connSub.classList.toggle("offline", !connected);
  dom.connLabel.textContent = connected ? tr("Conectado", "Connected") : tr("Sem conexão", "Offline");
  if (connected) {
    state.disconnectedAt = null;
    return;
  }
  if (state.disconnectedAt == null) state.disconnectedAt = Date.now();
  const since = formatClock(state.disconnectedAt, i18n.locale);
  dom.connBannerText.textContent = state.lastSnapshotAt == null
    ? tr(`Sem conexão com o celular desde ${since}.`, `Disconnected from phone since ${since}.`)
    : tr(
      `Sem conexão com o celular desde ${since}. Mostrando o estado de ${formatClock(state.lastSnapshotAt, i18n.locale)}.`,
      `Disconnected from phone since ${since}. Showing the state from ${formatClock(state.lastSnapshotAt, i18n.locale)}.`,
    );
}

/**
 * Aviso efêmero que o painel não viu (erro/dormir antes de reconectar ou com o chat já fora da
 * memória). Só o mais novo aparece, e "Dispensar" guarda a hora para não repetir.
 */
function renderNotices() {
  const seenAt = Number(localStorage.getItem("jangada_notices_seen")) || 0;
  const notice = latestUnseenNotice(state.snapshot?.notices, seenAt);
  if (!notice) {
    dom.noticeBanner.classList.add("hidden");
    return;
  }
  const where = [notice.agentName, notice.folder].filter(Boolean).join(" · ");
  const kind = notice.isError ? tr("Falha", "Failure") : tr("Aviso", "Notice");
  // O texto do aviso pode ter quebra de linha (motivo + dica): numa linha só, usa um separador.
  const text = String(notice.text || "").replace(/\s*\n\s*/g, " — ").trim();
  dom.noticeText.textContent = `${kind} ${formatClock(notice.at, i18n.locale)}${where ? ` · ${where}` : ""} · ${text}`;
  dom.noticeText.title = text;
  dom.noticeBanner.classList.remove("hidden");
}

dom.noticeDismiss.addEventListener("click", () => {
  const at = (state.snapshot?.notices || []).reduce((max, notice) => Math.max(max, Number(notice?.at) || 0), 0);
  localStorage.setItem("jangada_notices_seen", String(at));
  dom.noticeBanner.classList.add("hidden");
});

const client = createClient({
  onUnauthorized: () => showAuth(),
  onState: (nextSnapshot) => {
    state.snapshot = nextSnapshot;
    state.lastSnapshotAt = Date.now();
    renderAll();
  },
  onConnectionChange: setConnection,
});

const ctx = {
  dom,
  state,
  i18n,
  client,
  copyToClipboard,
  renderAll,
  renderChat: () => renderChat(ctx),
  loadMetadata: () => loadMetadata(ctx),
  loadHistory: (agentId, folder, query) => loadHistory(ctx, agentId, folder, query),
};

function connectEvents() {
  if (state.eventSource) state.eventSource.close();
  state.eventSource = client.connectEvents();
}

dom.connRetry.addEventListener("click", () => {
  dom.connRetry.disabled = true;
  connectEvents();
  setTimeout(() => {
    dom.connRetry.disabled = false;
  }, 3000);
});

async function bootstrap() {
  const params = new URLSearchParams(location.search);
  const hash = new URLSearchParams(location.hash.replace(/^#/, ""));
  const chatParam = params.get("chat");
  // O link compartilhado traz o PIN no fragmento (#pin=), que o servidor nunca vê: ele é trocado
  // por uma sessão aqui e some da barra de endereços antes de qualquer pedido.
  const linkPin = hash.get("pin");
  if (chatParam || linkPin) history.replaceState({}, "", "/");
  if (chatParam) {
    state.selectedKey = chatParam;
    localStorage.setItem("jangada_selected_key", state.selectedKey);
  }
  if (linkPin) {
    const result = await client.authenticate(linkPin.trim());
    if (!result.ok) {
      showAuth(
        result.status === 429
          ? tr(`Muitas tentativas. Aguarde ${result.retryAfter || 30}s.`, `Too many attempts. Wait ${result.retryAfter || 30}s.`)
          : result.status === 0 || result.error === "network_error"
            ? tr(
              "Não foi possível falar com o celular. Confira a conexão e tente de novo.",
              "Could not reach the phone. Check the connection and try again.",
            )
            : tr("PIN inválido. Confira o código no celular.", "Invalid PIN. Check the code on your phone."),
      );
      return;
    }
  }
  try {
    const res = await fetch("/api/state", { credentials: "same-origin" });
    if (res.status === 401) {
      showAuth();
      return;
    }
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const csrf = res.headers?.get?.("X-Jangada-CSRF");
    if (csrf) client.setCsrfToken(csrf);
    state.snapshot = await res.json();
    state.lastSnapshotAt = Date.now();
    showApp();
    renderAll();
    connectEvents();
  } catch {
    showAuth(tr(
      "Não foi possível carregar o estado do celular. Confira a conexão e tente de novo.",
      "Could not load the state from the phone. Check the connection and try again.",
    ));
    return;
  }
  loadMetadata(ctx).catch((error) => console.warn("Falha ao carregar agentes e projetos", error));
}

dom.authForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  dom.authError.classList.add("hidden");
  const result = await client.authenticate(dom.pinInput.value.trim());
  if (result.ok) {
    dom.pinInput.value = "";
    await bootstrap();
    return;
  }
  if (result.status === 429) {
    showAuth(tr(`Muitas tentativas. Aguarde ${result.retryAfter || 30}s.`, `Too many attempts. Wait ${result.retryAfter || 30}s.`));
  } else if (result.status === 0 || result.error === "network_error") {
    showAuth(tr(
      "Não foi possível falar com o celular. Confira a conexão e tente de novo.",
      "Could not reach the phone. Check the connection and try again.",
    ));
  } else {
    showAuth(tr("PIN inválido. Confira o código no celular.", "Invalid PIN. Check the code on your phone."));
  }
});

dom.logoutBtn.addEventListener("click", async () => {
  await client.logout();
  showAuth();
});

dom.catalogBtn.addEventListener("click", () => showCatalogModal(ctx));
dom.projectsBtn.addEventListener("click", () => showProjectsModal(ctx));
dom.systemBtn.addEventListener("click", () => showSystemModal(ctx));
dom.settingsBtn.addEventListener("click", () => showSettingsModal(ctx));
dom.schedulesBtn.addEventListener("click", () => showSchedulesModal(ctx));
dom.extrasBtn.addEventListener("click", () => showExtrasModal(ctx, currentGitFolder(ctx)));
dom.pointsBtn.addEventListener("click", () => showPointsModal(ctx, currentGitFolder(ctx)));
dom.gitReviewBtn.addEventListener("click", () => showReviewModal(ctx, currentGitFolder(ctx)));
dom.storedAttachmentsBtn.addEventListener("click", () => showAttachmentsModal(ctx));
dom.modalClose.addEventListener("click", () => closeModal(ctx));
dom.modalBackdrop.addEventListener("click", (e) => {
  if (e.target === dom.modalBackdrop) closeModal(ctx);
});

dom.menuToggle.addEventListener("click", () => dom.sidebar.classList.toggle("open"));

dom.newChatForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  await openChatJob(ctx, dom.agentSelect.value, dom.projectSelect.value);
});

dom.newConvBtn.addEventListener("click", async () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (chat) await startNewConversation(ctx, chat);
});

dom.openTermBtn.addEventListener("click", async () => {
  const folder = currentGitFolder(ctx);
  const existing = (state.snapshot.terminals || []).find((t) => t.running && t.folder === folder);
  if (existing) {
    openTerminalPanel(ctx, existing.handle);
    return;
  }
  await createTerminalJob(ctx, folder);
});

dom.exportChatBtn.addEventListener("click", () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (!chat) return;
  const link = document.createElement("a");
  link.href = `/api/chats/export?key=${encodeURIComponent(chat.key)}`;
  link.download = "";
  link.style.display = "none";
  document.body.appendChild(link);
  link.click();
  link.remove();
});

dom.handoffBtn.addEventListener("click", () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (chat) showHandoffModal(ctx, chat).catch(() => {});
});

const authInsecureEl = document.getElementById("auth-insecure");
if (authInsecureEl && window.location.protocol === "https:") {
  authInsecureEl.classList.add("hidden");
}

dom.chipModel.addEventListener("click", () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (chat) showModelModal(ctx, chat);
});
dom.chipLimits.addEventListener("click", () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (chat) showLimitsModal(ctx, chat);
});
dom.chipContext.addEventListener("click", () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (chat) showContextModal(ctx, chat);
});

dom.viewSelect.addEventListener("change", () => {
  state.viewMode = dom.viewSelect.value;
  localStorage.setItem("jangada_view_mode", state.viewMode);
  renderChat(ctx);
});

dom.agentSelect.addEventListener("change", () => renderHistoryPanel(ctx));
dom.projectSelect.addEventListener("change", () => renderHistoryPanel(ctx));
dom.refreshHistoryBtn.addEventListener("click", () => refreshHistory(ctx));

dom.historySearch.addEventListener("input", () => {
  state.historyRequest = null;
  dom.historyActions.classList.add("hidden");
  dom.historyList.inert = true;
  clearTimeout(state.historySearchTimer);
  state.historySearchTimer = setTimeout(() => refreshHistory(ctx), 300);
});

dom.toggleProjectToolsBtn.addEventListener("click", () => {
  dom.projectTools.classList.toggle("hidden");
  dom.projectToolsMsg.textContent = "";
});

dom.createProjectForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  const name = dom.newProjectName.value.trim();
  if (!name) return;
  dom.projectToolsMsg.textContent = tr("Criando projeto…", "Creating project…");
  const res = await client.api("/api/projects/create", {
    method: "POST",
    body: JSON.stringify({ name, gitInit: dom.newProjectGit.checked }),
  });
  const data = await res.json();
  if (data.ok) {
    dom.newProjectName.value = "";
    dom.projectToolsMsg.textContent = tr(`Projeto ${data.folder} criado.`, `Project ${data.folder} created.`);
    await loadMetadata(ctx);
    dom.projectSelect.value = data.folder;
  } else {
    dom.projectToolsMsg.textContent = `${tr("Erro", "Error")}: ${data.error || tr("falha ao criar", "failed to create")}`;
  }
});

dom.cloneProjectForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  const url = dom.cloneUrl.value.trim();
  const folder = dom.cloneFolder.value.trim();
  if (!url) return;
  dom.projectToolsMsg.textContent = tr("Iniciando clone no celular…", "Starting clone on phone…");
  const res = await client.api("/api/projects/clone", {
    method: "POST",
    body: JSON.stringify({ url, folder }),
  });
  const data = await res.json();
  if (data.ok) {
    dom.cloneUrl.value = "";
    dom.cloneFolder.value = "";
    dom.projectToolsMsg.textContent = tr(`Clonando em ${data.folder}…`, `Cloning into ${data.folder}…`);
    setTimeout(() => loadMetadata(ctx), 4000);
  } else {
    dom.projectToolsMsg.textContent = `${tr("Erro", "Error")}: ${data.error || tr("URL ou pasta inválida", "invalid URL or folder")}`;
  }
});

dom.modeSelect.addEventListener("change", async () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (!chat) return;
  await client.api("/api/chats/mode", {
    method: "POST",
    body: JSON.stringify({ key: chat.key, modeId: dom.modeSelect.value }),
  });
});

dom.autoApproveToggle.addEventListener("change", async () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (!chat) return;
  await client.api("/api/chats/auto-approve", {
    method: "POST",
    body: JSON.stringify({ key: chat.key, enabled: dom.autoApproveToggle.checked }),
  });
});

dom.stopBtn.addEventListener("click", async () => {
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (!chat) return;
  await client.api("/api/chats/stop", {
    method: "POST",
    body: JSON.stringify({ key: chat.key }),
  });
});

dom.composer.addEventListener("submit", async (e) => {
  e.preventDefault();
  const chat = currentChat(state.snapshot, state.selectedKey);
  const text = dom.messageInput.value;
  if (!chat || state.sending.has(chat.key)) return;
  const pending = [...(state.pendingAttachments.get(chat.key) || [])];
  if (!text.trim() && pending.length === 0) return;
  // Comandos do app não vão para o agente; com anexos, o envio segue normal.
  const appCmd = text.trim().toLowerCase();
  if (pending.length === 0 && ["/new", "/clear", "/reset"].includes(appCmd)) {
    // Se a conversa não pôde começar (agente respondendo), o texto fica na caixa.
    if (await startNewConversation(ctx, chat)) clearComposerForCommand(ctx, chat);
    return;
  }
  if (pending.length === 0 && appCmd === "/resume") {
    clearComposerForCommand(ctx, chat);
    showHistoryFor(ctx, chat);
    return;
  }
  state.sending.add(chat.key);
  const sendButton = dom.composer.querySelector('[type="submit"]');
  sendButton.disabled = true;
  renderPendingAttachments(ctx);
  try {
    const attachments = [];
    for (const att of pending) {
      if (!att.uploaded) {
        const result = await client.uploadAttachment(att.file, att.name);
        if (result.status === 401) return;
        if (!result.ok) {
          alert(tr(`Não foi possível enviar o anexo "${att.name}".`, `Could not upload "${att.name}".`));
          return;
        }
        const { name, guestPath, mimeType } = result.data;
        att.uploaded = { name, guestPath, mimeType };
      }
      attachments.push(att.uploaded);
    }
    await client.apiJson("/api/chats/send", {
      method: "POST",
      body: JSON.stringify({ key: chat.key, text, attachments }),
    });
    for (const att of pending) {
      if (att.previewUrl) URL.revokeObjectURL(att.previewUrl);
    }
    const remaining = (state.pendingAttachments.get(chat.key) || []).filter((att) => !pending.includes(att));
    state.pendingAttachments.set(chat.key, remaining);
    const draftKey = `jangada_draft_${chat.key}`;
    if (localStorage.getItem(draftKey) === text) localStorage.removeItem(draftKey);
    if (state.composerKey === chat.key && dom.messageInput.value === text) {
      dom.messageInput.value = "";
      dom.messageInput.style.height = "auto";
      dom.slashPopover.classList.add("hidden");
    }
  } catch (err) {
    if (err.message !== "unauthorized") alert(tr("Não foi possível enviar a mensagem.", "Could not send the message."));
  } finally {
    state.sending.delete(chat.key);
    sendButton.disabled = state.sending.has(state.composerKey);
    renderPendingAttachments(ctx);
  }
});

dom.attachBtn.addEventListener("click", () => dom.fileInput.click());
dom.fileInput.addEventListener("change", () => {
  const files = [...(dom.fileInput.files || [])];
  dom.fileInput.value = "";
  addAttachments(ctx, files);
});

dom.messageInput.addEventListener("paste", (e) => {
  const items = [...(e.clipboardData?.items || [])];
  const files = items.filter((it) => it.kind === "file").map((it) => it.getAsFile()).filter(Boolean);
  if (files.length === 0) return;
  e.preventDefault();
  addAttachments(ctx, files);
});

dom.chatMain.addEventListener("dragover", (e) => {
  if (!currentChat(state.snapshot, state.selectedKey)) return;
  e.preventDefault();
  dom.chatMain.classList.add("drop-active");
});
dom.chatMain.addEventListener("dragleave", () => dom.chatMain.classList.remove("drop-active"));
dom.chatMain.addEventListener("drop", (e) => {
  dom.chatMain.classList.remove("drop-active");
  if (!currentChat(state.snapshot, state.selectedKey)) return;
  e.preventDefault();
  const files = [...(e.dataTransfer?.files || [])];
  addAttachments(ctx, files);
});

dom.messageInput.addEventListener("keydown", (e) => {
  if (e.key === "Enter" && !e.shiftKey) {
    e.preventDefault();
    dom.composer.requestSubmit();
  }
});

dom.messageInput.addEventListener("input", () => {
  dom.messageInput.style.height = "auto";
  dom.messageInput.style.height = `${Math.min(dom.messageInput.scrollHeight, 160)}px`;
  const chat = currentChat(state.snapshot, state.selectedKey);
  if (chat) {
    if (dom.messageInput.value) localStorage.setItem(`jangada_draft_${chat.key}`, dom.messageInput.value);
    else localStorage.removeItem(`jangada_draft_${chat.key}`);
  }
  updateSlashPopover(ctx);
});

dom.gitToggleBtn.addEventListener("click", () => {
  if (state.gitOpen) closeGitPanel(ctx); else openGitPanel(ctx);
});
dom.gitBackBtn.addEventListener("click", () => closeGitPanel(ctx));
dom.gitRefreshBtn.addEventListener("click", () => refreshGitStatus(ctx));

dom.gitCommitForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  const message = dom.gitCommitMsg.value.trim();
  if (!message) return;
  showGitOutput(ctx, tr("Commitando…", "Committing…"));
  const res = await client.api("/api/git/commit", {
    method: "POST",
    body: JSON.stringify({ folder: currentGitFolder(ctx), message, ...gitCommitPaths(ctx) }),
  });
  const data = await res.json();
  if (data.error === "changes_moved") {
    showGitOutput(ctx, tr("As mudanças da pasta são outras agora. Confira a lista e tente de novo.", "The folder's changes are different now. Check the list and try again."));
    refreshGitStatus(ctx);
    return;
  }
  showGitOutput(ctx, data.output || (data.ok ? tr("Commit realizado.", "Commit completed.") : tr("Falha no commit.", "Commit failed.")));
  if (data.ok) {
    dom.gitCommitMsg.value = "";
    refreshGitStatus(ctx);
  }
});

dom.gitPullBtn.addEventListener("click", () => runGitSync(ctx, "pull"));
dom.gitPushBtn.addEventListener("click", () => runGitSync(ctx, "push"));

dom.newTerminalBtn.addEventListener("click", async () => {
  if (await createTerminalJob(ctx, currentGitFolder(ctx))) dom.sidebar.classList.remove("open");
});

dom.termBackBtn.addEventListener("click", () => closeTerminalPanel(ctx, true));
dom.termCloseBtn.addEventListener("click", async () => {
  if (!state.activeTermHandle) return;
  await client.api("/api/terminals/close", {
    method: "POST",
    body: JSON.stringify({ handle: state.activeTermHandle }),
  });
  closeTerminalPanel(ctx, true);
});

dom.termInputForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  const cmd = dom.termCmdInput.value;
  dom.termCmdInput.value = "";
  await sendTermData(ctx, `${cmd}\r`);
});

document.querySelectorAll(".term-key-btn").forEach((btn) => {
  btn.addEventListener("click", () => {
    const seq = TERM_KEYS[btn.dataset.key];
    if (seq) sendTermData(ctx, seq);
    dom.termScreen.focus();
  });
});

dom.termScreen.addEventListener("keydown", (e) => {
  if (!state.activeTermHandle) return;
  if (e.ctrlKey && !e.altKey && !e.metaKey && e.key.length === 1) {
    const code = e.key.toUpperCase().charCodeAt(0) - 64;
    if (code >= 1 && code <= 26) {
      e.preventDefault();
      sendTermData(ctx, String.fromCharCode(code));
      return;
    }
  }
  const special = {
    Enter: "\r",
    Backspace: "\x7f",
    Tab: "\t",
    Escape: "\x1b",
    ArrowUp: "\x1b[A",
    ArrowDown: "\x1b[B",
    ArrowRight: "\x1b[C",
    ArrowLeft: "\x1b[D",
  };
  if (special[e.key]) {
    e.preventDefault();
    sendTermData(ctx, special[e.key]);
  } else if (e.key.length === 1 && !e.ctrlKey && !e.metaKey) {
    e.preventDefault();
    sendTermData(ctx, e.key);
  }
});

bootstrap();
