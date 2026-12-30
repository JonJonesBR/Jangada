import test from "node:test";
import assert from "node:assert/strict";
import {
  clearComposerForCommand,
  renderChat,
  renderPendingAttachments,
  runAppCommand,
  showHistoryFor,
  startNewConversation,
  updateSlashPopover,
} from "../app/src/main/assets/web/chat.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

function makeChatCtx(overrides = {}) {
  const apiCalls = [];
  const historyCalls = [];
  const ctx = {
    dom: {
      pendingAttachmentsEl: new FakeElement("div"),
      messageInput: new FakeElement("textarea"),
      slashPopover: new FakeElement("div"),
      historySection: new FakeElement("section"),
      historySearch: new FakeElement("input"),
      sidebar: new FakeElement("aside"),
    },
    state: {
      pendingAttachments: new Map(),
      sending: new Set(),
      selectedKey: "claude-code|app",
      composerKey: "claude-code|app",
      snapshot: {
        chats: [
          {
            key: "claude-code|app",
            agentId: "claude-code",
            agentName: "Claude Code",
            folder: "app",
            running: true,
            busy: false,
            supportsHistory: true,
            background: [],
            commands: [{ name: "review", description: "Review code" }],
          },
        ],
      },
    },
    i18n: createI18n("pt"),
    client: {
      api: async (path, opts = {}) => {
        apiCalls.push({ path, opts });
        if (overrides.apiHandler) return overrides.apiHandler(path, opts);
        return { ok: true, json: async () => ({ key: "claude-code|app" }) };
      },
    },
    loadHistory: (agentId, folder, query) => historyCalls.push({ agentId, folder, query }),
  };
  return { ctx, apiCalls, historyCalls };
}

test("renderPendingAttachments esconde quando vazio e renderiza chips com remoção", () => {
  const env = installDomStub();
  try {
    const { ctx } = makeChatCtx();
    renderPendingAttachments(ctx);
    assert.equal(ctx.dom.pendingAttachmentsEl.classList.contains("hidden"), true);

    ctx.state.pendingAttachments.set("claude-code|app", [
      { id: "a1", name: "foto.png", size: 2048, uploaded: { path: "/tmp/foto.png" } },
    ]);
    renderPendingAttachments(ctx);
    assert.equal(ctx.dom.pendingAttachmentsEl.classList.contains("hidden"), false);
    assert.equal(ctx.dom.pendingAttachmentsEl.children.length, 1);
  } finally {
    env.restore();
  }
});

test("startNewConversation bloqueia com turno ativo ou tarefa em segundo plano e abre quando livre", async () => {
  const env = installDomStub();
  try {
    const { ctx, apiCalls } = makeChatCtx();
    const chat = ctx.state.snapshot.chats[0];

    chat.busy = true;
    assert.equal(await startNewConversation(ctx, chat), false);
    assert.equal(apiCalls.length, 0);
    assert.equal(env.alerts.length, 1);

    chat.busy = false;
    chat.background = [{ id: "bg1" }];
    assert.equal(await startNewConversation(ctx, chat), false);
    assert.equal(apiCalls.length, 0);
    assert.equal(env.alerts.length, 2);

    chat.background = [];
    assert.equal(await startNewConversation(ctx, chat), true);
    assert.equal(apiCalls.length, 1);
    assert.equal(apiCalls[0].path, "/api/chats/open");
    assert.deepEqual(JSON.parse(apiCalls[0].opts.body), {
      agentId: "claude-code",
      folder: "app",
      restart: true,
    });
    assert.equal(env.storage.get("jangada_selected_key"), "claude-code|app");
  } finally {
    env.restore();
  }
});

test("startNewConversation mescla o chat novo e renderiza a seleção", async () => {
  const env = installDomStub();
  try {
    const fresh = {
      key: "claude-code|app",
      agentId: "claude-code",
      agentName: "Claude Code",
      folder: "app",
      state: "READY",
      items: [],
    };
    let renders = 0;
    const { ctx } = makeChatCtx({
      apiHandler: async () => ({ ok: true, json: async () => ({ key: fresh.key, chat: fresh }) }),
    });
    ctx.renderAll = () => { renders++; };
    assert.equal(await startNewConversation(ctx, ctx.state.snapshot.chats[0]), true);
    assert.equal(ctx.state.snapshot.chats.length, 1);
    assert.deepEqual(ctx.state.snapshot.chats[0], fresh);
    assert.equal(ctx.state.selectedKey, fresh.key);
    assert.equal(renders, 1);
  } finally {
    env.restore();
  }
});

test("showHistoryFor valida suporte e estado rodando antes de abrir painel", () => {
  const env = installDomStub();
  try {
    const { ctx, historyCalls } = makeChatCtx();
    const chat = ctx.state.snapshot.chats[0];

    showHistoryFor(ctx, { ...chat, supportsHistory: false });
    assert.equal(historyCalls.length, 0);
    assert.equal(env.alerts.length, 1);

    showHistoryFor(ctx, { ...chat, agentId: "codex", agentName: "Codex", running: false });
    assert.equal(historyCalls.length, 0);
    assert.equal(env.alerts.length, 2);

    ctx.dom.historySection.classList.add("hidden");
    ctx.dom.historySearch.value = "velho";
    showHistoryFor(ctx, chat);
    assert.equal(ctx.dom.historySection.classList.contains("hidden"), false);
    assert.equal(ctx.dom.historySearch.value, "");
    assert.equal(ctx.dom.sidebar.classList.contains("open"), true);
    assert.deepEqual(historyCalls, [{ agentId: "claude-code", folder: "app", query: "" }]);
  } finally {
    env.restore();
  }
});

test("runAppCommand envia /compact e limpa compositor", async () => {
  const env = installDomStub();
  try {
    const { ctx, apiCalls } = makeChatCtx();
    const chat = ctx.state.snapshot.chats[0];
    ctx.dom.messageInput.value = "/compact";
    ctx.state.pendingAttachments.set("claude-code|app", [{ id: "1", name: "x.txt", size: 10 }]);

    await runAppCommand(ctx, chat, "compact");
    assert.equal(ctx.dom.messageInput.value, "");
    assert.equal(ctx.state.pendingAttachments.get("claude-code|app"), undefined);
    assert.equal(apiCalls.length, 1);
    assert.equal(apiCalls[0].path, "/api/chats/send");
    assert.equal(JSON.parse(apiCalls[0].opts.body).text, "/compact");
  } finally {
    env.restore();
  }
});

test("updateSlashPopover lista comandos correspondentes e preenche comando do agente ao clicar", () => {
  const env = installDomStub();
  try {
    const { ctx } = makeChatCtx();
    ctx.dom.messageInput.value = "/rev";
    updateSlashPopover(ctx);
    assert.equal(ctx.dom.slashPopover.classList.contains("hidden"), false);
    assert.equal(ctx.dom.slashPopover.children.length, 1);

    ctx.dom.slashPopover.children[0].onclick();
    assert.equal(ctx.dom.messageInput.value, "/review ");
    assert.equal(ctx.dom.slashPopover.classList.contains("hidden"), true);
    assert.equal(ctx.dom.messageInput.focused, true);

    ctx.dom.messageInput.value = "texto normal";
    updateSlashPopover(ctx);
    assert.equal(ctx.dom.slashPopover.classList.contains("hidden"), true);

    clearComposerForCommand(ctx, ctx.state.snapshot.chats[0]);
    assert.equal(ctx.dom.messageInput.value, "");
  } finally {
    env.restore();
  }
});

test("renderChat refaz só o cartão que mudou", () => {
  const env = installDomStub();
  try {
    document.getElementById = () => null;
    const dom = new Proxy({}, { get: (target, name) => (target[name] ??= new FakeElement("div")) });
    const ctx = { dom, state: { selectedKey: "k", viewMode: "normal" }, i18n: createI18n("pt"), client: {} };
    ctx.renderChat = () => renderChat(ctx);
    const show = (items, extra = {}) => {
      ctx.state.snapshot = { chats: [{ key: "k", agentName: "Claude", folder: "", state: "READY", items, ...extra }] };
      renderChat(ctx);
      return [...dom.messagesEl.children];
    };
    assert.equal(show([])[0].className, "empty-state");
    const user = { type: "user", index: 0, text: "oi" };
    const [first, partial] = show([user, { type: "assistant", index: 1, text: "Ol", streaming: true }]);
    assert.equal(dom.messagesEl.children.length, 2);
    // O estado chega inteiro a cada pedaço, sempre com objetos novos.
    const [sameFirst, full, tool] = show([
      { ...user },
      { type: "assistant", index: 1, text: "Olá", streaming: false },
      { type: "tool", index: 2, id: "t1", name: "Bash", state: "RUNNING" },
    ]);
    assert.equal(sameFirst, first);
    assert.notEqual(full, partial);
    assert.match(full.innerHTML, /<p>Olá<\/p>/);
    // O detalhe que a pessoa abriu continua aberto quando a ferramenta termina.
    tool.querySelector("details").open = true;
    const after = show([{ ...user }, { type: "tool", index: 2, id: "t1", name: "Bash", state: "DONE", output: "ok" }]);
    assert.equal(after.length, 2);
    assert.equal(after[0], first);
    assert.match(after[1].innerHTML, /<details open>/);
    // Outro trabalho não reaproveita cartões.
    ctx.state.selectedKey = "outro";
    ctx.state.snapshot = { chats: [{ key: "outro", agentName: "Claude", folder: "", state: "READY", items: [{ ...user }] }] };
    renderChat(ctx);
    assert.notEqual(dom.messagesEl.children[0], first);
  } finally {
    env.restore();
  }
});
