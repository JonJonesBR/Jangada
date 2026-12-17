import test from "node:test";
import assert from "node:assert/strict";
import {
  TERM_KEYS,
  closeTerminalPanel,
  currentGitFolder,
  loadMetadata,
  openTerminalPanel,
  renderTerminalScreen,
  sendTermData,
  showGitOutput,
} from "../app/src/main/assets/web/panels.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

function makePanelsCtx() {
  const apiCalls = [];
  let closedStream = false;
  let capturedHandlers = null;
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
    gitOutput: new FakeElement("pre"),
    messagesEl: new FakeElement("div"),
    statusStrip: new FakeElement("div"),
    composerWrap: new FakeElement("div"),
    terminalPanel: new FakeElement("div"),
    termTitle: new FakeElement("div"),
    termStatus: new FakeElement("div"),
    termScreen: new FakeElement("pre"),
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
    client: {
      api: async (path, opts = {}) => {
        apiCalls.push({ path, opts });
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
