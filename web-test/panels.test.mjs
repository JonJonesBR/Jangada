import test from "node:test";
import assert from "node:assert/strict";
import {
  TERM_KEYS,
  closeTerminalPanel,
  createTerminalJob,
  currentGitFolder,
  gitCommitPaths,
  loadGitDiff,
  loadHistory,
  loadMetadata,
  openTerminalPanel,
  refreshGitStatus,
  renderSidebar,
  renderTerminalScreen,
  sendTermData,
  showGitOutput,
} from "../app/src/main/assets/web/panels.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

function makePanelsCtx(overrides = {}) {
  const apiCalls = [];
  let closedStream = false;
  let capturedHandlers = null;
  let renderCalls = 0;
  const domMap = {
    agentSelect: new FakeElement("select"),
    projectSelect: new FakeElement("select"),
    historySection: new FakeElement("section"),
    historyActions: new FakeElement("div"),
    historyHint: new FakeElement("div"),
    historyList: new FakeElement("div"),
    historySearch: new FakeElement("input"),
    refreshHistoryBtn: new FakeElement("button"),
    chatsList: new FakeElement("div"),
    terminalsList: new FakeElement("div"),
    gitPanel: new FakeElement("div"),
    gitBranch: new FakeElement("span"),
    gitFiles: new FakeElement("div"),
    gitDiffView: new FakeElement("div"),
    gitOutput: new FakeElement("pre"),
    messagesEl: new FakeElement("div"),
    statusStrip: new FakeElement("div"),
    composerWrap: new FakeElement("div"),
    terminalPanel: new FakeElement("div"),
    termTitle: new FakeElement("div"),
    termStatus: new FakeElement("div"),
    termScreen: new FakeElement("pre"),
    sidebar: new FakeElement("aside"),
  };
  const dom = new Proxy(domMap, {
    get(target, prop) {
      if (!(prop in target)) target[prop] = new FakeElement("div");
      return target[prop];
    },
  });
  const ctx = {
    dom,
    state: {
      selectedKey: "claude-code|app",
      gitOpen: false,
      gitChanges: [],
      gitExcluded: new Set(),
      selectedGitPath: "",
      activeTermHandle: null,
      termEventSource: null,
      snapshot: {
        chats: [
          {
            key: "claude-code|app",
            agentId: "claude-code",
            agentName: "Claude Code",
            folder: "app",
            running: true,
            supportsHistory: false,
          },
        ],
        terminals: [],
      },
    },
    i18n: createI18n("pt"),
    renderAll: () => { renderCalls++; },
    client: {
      api: async (path, opts = {}) => {
        apiCalls.push({ path, opts });
        if (overrides.apiHandler) return overrides.apiHandler(path, opts);
        if (path === "/api/agents") {
          return { ok: true, json: async () => ({ agents: [{ id: "claude-code", name: "Claude Code" }] }) };
        }
        if (path === "/api/projects") {
          return { ok: true, json: async () => ({ projects: [{ name: "app", branch: "main" }] }) };
        }
        if (path.startsWith("/api/history")) {
          return { ok: true, json: async () => ({ conversations: [] }) };
        }
        return { ok: true, json: async () => ({ ok: true }) };
      },
      ...(overrides.apiJsonHandler
        ? {
            apiJson: async (path, opts = {}) => {
              apiCalls.push({ path, opts });
              return overrides.apiJsonHandler(path, opts);
            },
          }
        : {}),
      connectTerminalStream: (_handle, handlers) => {
        capturedHandlers = handlers;
        return { close: () => { closedStream = true; } };
      },
    },
  };
  return {
    ctx,
    apiCalls,
    isStreamClosed: () => closedStream,
    getHandlers: () => capturedHandlers,
    getRenderCalls: () => renderCalls,
  };
}

test("TERM_KEYS expõe sequências ANSI esperadas", () => {
  assert.equal(TERM_KEYS.ctrlc, "\x03");
  assert.equal(TERM_KEYS.ctrld, "\x04");
  assert.equal(TERM_KEYS.esc, "\x1b");
  assert.equal(TERM_KEYS.up, "\x1b[A");
});

test("loadMetadata popula agentes e projetos e preserva seleção anterior", async () => {
  const env = installDomStub();
  try {
    const { ctx } = makePanelsCtx();
    ctx.dom.agentSelect.value = "claude-code";
    ctx.dom.projectSelect.value = "app";

    await loadMetadata(ctx);
    assert.equal(ctx.dom.agentSelect.children.length, 1);
    assert.equal(ctx.dom.agentSelect.value, "claude-code");
    assert.equal(ctx.dom.projectSelect.children.length, 2);
    assert.equal(ctx.dom.projectSelect.children[1].textContent, "app (main)");
    assert.equal(ctx.dom.projectSelect.value, "app");
  } finally {
    env.restore();
  }
});

test("renderTerminalScreen, openTerminalPanel, closeTerminalPanel e sendTermData", async () => {
  const env = installDomStub();
  try {
    const { ctx, apiCalls, isStreamClosed, getHandlers } = makePanelsCtx();

    openTerminalPanel(ctx, "term-1");
    assert.equal(ctx.state.activeTermHandle, "term-1");
    assert.equal(ctx.dom.terminalPanel.classList.contains("hidden"), false);
    assert.equal(ctx.dom.messagesEl.classList.contains("hidden"), true);
    assert.equal(ctx.dom.termScreen.focused, true);

    renderTerminalScreen(ctx, { title: "bash", folder: "app", running: true, text: "$ ls\n" });
    assert.equal(ctx.dom.termTitle.textContent, "bash · app");
    assert.equal(ctx.dom.termStatus.textContent, "Ativo");
    assert.equal(ctx.dom.termScreen.textContent, "$ ls\n");

    await sendTermData(ctx, "pwd\n");
    assert.equal(apiCalls.length, 1);
    assert.equal(apiCalls[0].path, "/api/terminals/input");
    assert.deepEqual(JSON.parse(apiCalls[0].opts.body), { handle: "term-1", data: "pwd\n" });

    getHandlers().onClosed();
    assert.equal(isStreamClosed(), true);
    assert.equal(ctx.state.activeTermHandle, null);
    assert.equal(ctx.dom.terminalPanel.classList.contains("hidden"), true);
    assert.equal(ctx.dom.messagesEl.classList.contains("hidden"), false);

    await sendTermData(ctx, "ignored");
    assert.equal(apiCalls.length, 1);

    assert.equal(currentGitFolder(ctx), "app");
    showGitOutput(ctx, "ok");
    assert.equal(ctx.dom.gitOutput.textContent, "ok");
    assert.equal(ctx.dom.gitOutput.classList.contains("hidden"), false);
    closeTerminalPanel(ctx, true);
  } finally {
    env.restore();
  }
});

test("abrir conversa pelo histórico mescla o chat no snapshot e mantém a seleção", async () => {
  const env = installDomStub();
  try {
    const opened = {
      key: "opencode|app",
      chat: {
        key: "opencode|app",
        agentId: "opencode",
        agentName: "OpenCode",
        folder: "app",
        state: "READY",
        items: [],
      },
    };
    const { ctx, apiCalls } = makePanelsCtx({
      apiJsonHandler: async (path) => {
        if (path.startsWith("/api/history")) return { conversations: [{ id: "antiga", title: "Antiga" }] };
        if (path === "/api/chats/open") return opened;
        return { ok: true };
      },
    });
    ctx.renderAll = () => renderSidebar(ctx);
    await loadHistory(ctx, "claude-code", "app", "");
    const open = ctx.dom.historyList.children[0].children[1];
    assert.equal(open.textContent, "Antiga");

    await open.onclick();
    assert.equal(apiCalls.some((c) => c.path === "/api/chats/open"), true);
    assert.equal(ctx.state.selectedKey, "opencode|app");
    assert.equal(env.storage.get("jangada_selected_key"), "opencode|app");
    assert.equal(ctx.state.snapshot.chats.some((c) => c.key === "opencode|app"), true);
    // renderAll antes do snapshot antigo não devolve a seleção para o outro trabalho.
    assert.equal(ctx.state.snapshot.chats[0].key, "claude-code|app");
    assert.equal(ctx.state.selectedKey, "opencode|app");
  } finally {
    env.restore();
  }
});

test("refreshGitStatus trata árvore limpa, pasta sem Git e lista de alterações com seleção de diff individual", async () => {
  const env = installDomStub();
  try {
    let statusPayload = { ok: true, isRepo: true, branch: "main", changes: [] };
    let diffPayload = { diff: "+linha nova\n" };
    const { ctx, apiCalls } = makePanelsCtx({
      apiHandler: async (path) => {
        if (path.startsWith("/api/git/status")) return { ok: true, json: async () => statusPayload };
        if (path.startsWith("/api/git/diff")) return { ok: true, json: async () => diffPayload };
        return { ok: true, json: async () => ({ ok: true }) };
      },
    });

    await refreshGitStatus(ctx);
    assert.equal(ctx.dom.gitBranch.textContent, "main");
    assert.match(ctx.dom.gitFiles.innerHTML, /Árvore limpa/);
    assert.match(ctx.dom.gitDiffView.innerHTML, /Nenhuma alteração pendente/);
    assert.equal(apiCalls.filter((c) => c.path.startsWith("/api/git/diff")).length, 0);

    statusPayload = { ok: true, isRepo: false };
    await refreshGitStatus(ctx);
    assert.equal(ctx.dom.gitBranch.textContent, "Sem Git");
    assert.match(ctx.dom.gitFiles.innerHTML, /não é um repositório Git/);

    statusPayload = {
      ok: true,
      isRepo: true,
      branch: "feat/ui",
      changes: [
        { code: " M", path: "src/a.kt" },
        { code: "??", path: "src/b.kt" },
      ],
    };
    ctx.dom.gitFiles.querySelectorAll = () => {
      const [all, ...rows] = ctx.dom.gitFiles.children;
      return [all, ...rows.map((row) => row.children[1])].filter(Boolean);
    };
    await refreshGitStatus(ctx);
    assert.equal(ctx.dom.gitBranch.textContent, "feat/ui");
    assert.equal(ctx.dom.gitFiles.children.length, 3);
    assert.match(ctx.dom.gitFiles.children[0].innerHTML, /Todas as alterações \(2\)/);

    diffPayload = { diff: "@@ -1 +1 @@\n-old\n+new\n" };
    const [include, file] = ctx.dom.gitFiles.children[1].children;
    await file.onclick();
    assert.equal(ctx.state.selectedGitPath, "src/a.kt");
    assert.equal(file.classList.contains("active"), true);
    const diffCall = apiCalls.at(-1);
    assert.equal(diffCall.path, "/api/git/diff?folder=app&path=src%2Fa.kt");
    await new Promise((r) => setTimeout(r, 0));
    assert.match(ctx.dom.gitDiffView.innerHTML, /diff-add/);

    // Tudo marcado não manda caminhos; desmarcar um manda só os outros, e a escolha resiste a atualizar.
    assert.deepEqual(gitCommitPaths(ctx), {});
    assert.equal(ctx.dom.gitCommitBtn.textContent, "Commitar tudo");
    include.checked = false;
    include.onchange();
    assert.deepEqual(gitCommitPaths(ctx), { paths: ["src/b.kt"] });
    assert.equal(ctx.dom.gitCommitBtn.textContent, "Commitar 1");
    statusPayload = { ...statusPayload, changes: [...statusPayload.changes, { code: "??", path: "c.txt" }] };
    await refreshGitStatus(ctx);
    assert.deepEqual(gitCommitPaths(ctx), { paths: ["src/b.kt", "c.txt"] });
    statusPayload = { ...statusPayload, changes: [{ code: "??", path: "c.txt" }] };
    await refreshGitStatus(ctx);
    assert.deepEqual(gitCommitPaths(ctx), {});
  } finally {
    env.restore();
  }
});

test("loadGitDiff exibe estado vazio e mensagem de erro quando requisição rejeita", async () => {
  const env = installDomStub();
  try {
    let shouldReject = false;
    const { ctx } = makePanelsCtx({
      apiHandler: async () => {
        if (shouldReject) throw new Error("network_down");
        return { ok: true, json: async () => ({ diff: "   " }) };
      },
    });

    await loadGitDiff(ctx, "src/a.kt");
    assert.equal(ctx.state.selectedGitPath, "src/a.kt");
    assert.match(ctx.dom.gitDiffView.innerHTML, /Sem alterações para exibir/);

    shouldReject = true;
    await loadGitDiff(ctx, "src/a.kt");
    assert.match(ctx.dom.gitDiffView.innerHTML, /Erro ao carregar diff/);
  } finally {
    env.restore();
  }
});

test("renderSidebar exibe listas vazias de chats e terminais e loadHistory trata histórico vazio", async () => {
  const env = installDomStub();
  try {
    const { ctx, getRenderCalls } = makePanelsCtx({
      apiJsonHandler: async () => ({ conversations: [] }),
    });
    ctx.state.snapshot = { chats: [], terminals: [] };
    renderSidebar(ctx);
    assert.match(ctx.dom.chatsList.innerHTML, /Nenhum trabalho aberto/);
    assert.match(ctx.dom.terminalsList.innerHTML, /Nenhum terminal aberto/);

    await loadHistory(ctx, "claude-code", "app", "filtro");
    assert.equal(ctx.dom.historyList.textContent, "Nenhuma conversa encontrada.");

    await loadHistory(ctx, "claude-code", "app", "");
    assert.equal(ctx.dom.historyList.textContent, "Sem conversas anteriores nesta pasta.");

    ctx.state.snapshot = {
      chats: [{ key: "opencode|app", agentId: "opencode", agentName: "OpenCode", folder: "app", state: "READY", running: true, busy: false, canResume: true }],
      terminals: [{ handle: "term-1", title: "zsh", folder: "app", running: false }],
    };
    renderSidebar(ctx);
    assert.equal(ctx.dom.chatsList.children.length, 1);
    assert.equal(ctx.dom.terminalsList.children.length, 1);
    ctx.dom.chatsList.children[0].onclick();
    assert.equal(ctx.state.selectedKey, "opencode|app");
    assert.equal(getRenderCalls(), 1);
  } finally {
    env.restore();
  }
});

test("renderSidebar reaproveita as listas e não regrava a seleção quando nada mudou", () => {
  const env = installDomStub();
  try {
    const { ctx } = makePanelsCtx();
    ctx.state.snapshot = {
      chats: ctx.state.snapshot.chats,
      terminals: [{ handle: "term-1", title: "zsh", folder: "app", running: true }],
    };
    ctx.state.selectedKey = null;
    let writes = 0;
    const originalSet = globalThis.localStorage.setItem;
    globalThis.localStorage.setItem = (key, value) => {
      writes++;
      originalSet(key, value);
    };

    renderSidebar(ctx);
    const chatBtn = ctx.dom.chatsList.children[0];
    const termBtn = ctx.dom.terminalsList.children[0];
    assert.equal(ctx.state.selectedKey, "claude-code|app");
    assert.equal(writes, 1);

    renderSidebar(ctx);
    assert.equal(writes, 1);
    assert.equal(ctx.dom.chatsList.children[0], chatBtn);
    assert.equal(ctx.dom.terminalsList.children[0], termBtn);

    ctx.state.snapshot = {
      chats: [{ ...ctx.state.snapshot.chats[0], state: "WAITING" }],
      terminals: [{ ...ctx.state.snapshot.terminals[0], running: false }],
    };
    renderSidebar(ctx);
    assert.notEqual(ctx.dom.chatsList.children[0], chatBtn);
    assert.match(ctx.dom.chatsList.children[0].innerHTML, /WAITING/);
    assert.notEqual(ctx.dom.terminalsList.children[0], termBtn);
    assert.match(ctx.dom.terminalsList.children[0].innerHTML, /FIM/);
  } finally {
    env.restore();
  }
});

test("loadMetadata preserva seleção existente, descarta seleção removida e trata lista vazia de agentes", async () => {
  const env = installDomStub();
  try {
    let agents = [
      { id: "claude-code", name: "Claude Code" },
      { id: "opencode", name: "OpenCode" },
    ];
    let projects = [
      { name: "app", branch: "main" },
      { name: "docs", branch: "" },
    ];
    const { ctx } = makePanelsCtx({
      apiHandler: async (path) => {
        if (path === "/api/agents") return { ok: true, json: async () => ({ agents }) };
        if (path === "/api/projects") return { ok: true, json: async () => ({ projects }) };
        return { ok: true, json: async () => ({ ok: true }) };
      },
    });

    ctx.dom.agentSelect.value = "opencode";
    ctx.dom.projectSelect.value = "docs";
    await loadMetadata(ctx);
    assert.equal(ctx.dom.agentSelect.value, "opencode");
    assert.equal(ctx.dom.projectSelect.value, "docs");
    assert.equal(ctx.dom.projectSelect.children[2].textContent, "docs");

    // Se a seleção anterior sumir da lista, ela não deve permanecer entre as opções válidas.
    agents = [{ id: "claude-code", name: "Claude Code" }];
    projects = [{ name: "app", branch: "main" }];
    await loadMetadata(ctx);
    assert.deepEqual(ctx.dom.agentSelect.children.map((o) => o.value), ["claude-code"]);
    assert.deepEqual(ctx.dom.projectSelect.children.map((o) => o.value), ["", "app"]);

    agents = [];
    await loadMetadata(ctx);
    assert.equal(ctx.dom.agentSelect.children.length, 1);
    assert.equal(ctx.dom.agentSelect.children[0].disabled, true);
    assert.equal(ctx.dom.agentSelect.children[0].textContent, "Nenhum agente instalado no celular");
  } finally {
    env.restore();
  }
});

test("createTerminalJob diz por que não abriu outro terminal", async () => {
  const env = installDomStub();
  try {
    const { ctx } = makePanelsCtx({
      apiHandler: async () => ({ ok: true, json: async () => ({ ok: false, error: "max_terminals_reached" }) }),
    });
    assert.equal(await createTerminalJob(ctx, "app"), false);
    assert.match(env.alerts[0], /Feche um para abrir outro/);
    assert.equal(ctx.state.activeTermHandle, null);
  } finally {
    env.restore();
  }
});
