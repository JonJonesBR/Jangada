import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { createClient } from "../app/src/main/assets/web/api.mjs";
import {
  closeChatJob,
  closeTerminalJob,
  loadMetadata,
  openChatJob,
  renderSidebar,
  sendTermData,
  sleepChatJob,
} from "../app/src/main/assets/web/panels.mjs";
import { runAppCommand } from "../app/src/main/assets/web/chat.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

/**
 * Servidor HTTP real em loopback que reproduz o contrato do LanServer.kt:
 * cookie de sessão, proteção X-Jangada-CSRF (403 invalid_csrf), /api/csrf,
 * /api/state, /api/agents, /api/projects, /api/chats/* e /api/terminals/*.
 */
function startFakeLanServer() {
  const PIN = "123456";
  const SESSION = "sess-test-1";
  let csrf = "csrf-v1";
  let openShouldFailWith = null;
  const chats = new Map();
  const terminals = new Map();
  const sentMessages = [];
  const termInputs = [];

  const server = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const rawBody = Buffer.concat(chunks).toString("utf8");
    const url = new URL(req.url, "http://127.0.0.1");

    const writeJson = (status, data, extraHeaders = {}) => {
      res.writeHead(status, { "Content-Type": "application/json; charset=utf-8", ...extraHeaders });
      res.end(JSON.stringify(data));
    };

    if (req.method === "POST" && url.pathname === "/api/auth") {
      const body = JSON.parse(rawBody || "{}");
      if (body.pin !== PIN) return writeJson(401, { error: "invalid_pin" });
      return writeJson(
        200,
        { ok: true, csrfToken: csrf },
        { "Set-Cookie": `jangada_session=${SESSION}; Path=/; HttpOnly`, "X-Jangada-CSRF": csrf },
      );
    }

    const cookie = String(req.headers.cookie || "");
    if (!cookie.includes(`jangada_session=${SESSION}`)) {
      return writeJson(401, { error: "unauthorized" });
    }

    if (req.method === "POST" && url.pathname === "/api/logout") {
      return writeJson(200, { ok: true }, { "Set-Cookie": "jangada_session=; Max-Age=0" });
    }

    if (req.method === "POST" && req.headers["x-jangada-csrf"] !== csrf) {
      return writeJson(403, { error: "invalid_csrf" });
    }

    if (req.method === "GET" && url.pathname === "/api/csrf") {
      return writeJson(200, { ok: true, csrfToken: csrf }, { "X-Jangada-CSRF": csrf });
    }

    if (req.method === "GET" && url.pathname === "/api/state") {
      return writeJson(
        200,
        { chats: [...chats.values()], terminals: [...terminals.values()], notices: [] },
        { "X-Jangada-CSRF": csrf },
      );
    }

    if (req.method === "GET" && url.pathname === "/api/agents") {
      return writeJson(200, { agents: [{ id: "claude-code", name: "Claude Code" }] });
    }

    if (req.method === "GET" && url.pathname === "/api/projects") {
      return writeJson(200, { projects: [{ name: "app", branch: "main" }] });
    }

    if (req.method === "POST" && url.pathname === "/api/chats/open") {
      if (openShouldFailWith) {
        return writeJson(409, { ok: false, error: openShouldFailWith });
      }
      const { agentId, folder = "" } = JSON.parse(rawBody || "{}");
      const key = `${agentId}|${folder}`;
      const chat = {
        key,
        agentId,
        agentName: "Claude Code",
        folder,
        running: true,
        busy: false,
        canResume: true,
        supportsHistory: true,
        state: "READY",
        items: [],
      };
      chats.set(key, chat);
      return writeJson(200, { ok: true, key, chat });
    }

    if (req.method === "POST" && url.pathname === "/api/chats/send") {
      const { key, text } = JSON.parse(rawBody || "{}");
      if (!chats.has(key)) return writeJson(404, { ok: false, error: "not_found" });
      sentMessages.push({ key, text });
      return writeJson(200, { ok: true });
    }

    if (req.method === "POST" && url.pathname === "/api/chats/sleep") {
      const { key } = JSON.parse(rawBody || "{}");
      const chat = chats.get(key);
      if (!chat) return writeJson(404, { ok: false, error: "not_found" });
      chat.running = false;
      chat.state = "ASLEEP";
      return writeJson(200, { ok: true });
    }

    if (req.method === "POST" && url.pathname === "/api/chats/close") {
      const { key } = JSON.parse(rawBody || "{}");
      if (!chats.delete(key)) return writeJson(404, { ok: false, error: "not_found" });
      return writeJson(200, { ok: true });
    }

    if (req.method === "POST" && url.pathname === "/api/terminals/create") {
      const { folder = "" } = JSON.parse(rawBody || "{}");
      const handle = "term-1";
      terminals.set(handle, { handle, title: "bash", folder, running: true });
      return writeJson(200, { ok: true, handle });
    }

    if (req.method === "POST" && url.pathname === "/api/terminals/input") {
      const { handle, data } = JSON.parse(rawBody || "{}");
      if (!terminals.has(handle)) return writeJson(404, { ok: false, error: "not_found" });
      termInputs.push({ handle, data });
      return writeJson(200, { ok: true });
    }

    if (req.method === "POST" && url.pathname === "/api/terminals/close") {
      const { handle } = JSON.parse(rawBody || "{}");
      if (!terminals.delete(handle)) return writeJson(404, { ok: false, error: "not_found" });
      return writeJson(200, { ok: true });
    }

    writeJson(404, { error: "not_found" });
  });

  return new Promise((resolve) => {
    server.listen(0, "127.0.0.1", () => {
      const { port } = server.address();
      resolve({
        baseUrl: `http://127.0.0.1:${port}`,
        PIN,
        chats,
        terminals,
        sentMessages,
        termInputs,
        rotateCsrf(next) { csrf = next; },
        setOpenError(err) { openShouldFailWith = err; },
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

function makeCookieFetch(baseUrl) {
  let cookieHeader = "";
  return async (path, opts = {}) => {
    const headers = { ...(opts.headers || {}) };
    if (cookieHeader) headers.Cookie = cookieHeader;
    const res = await fetch(`${baseUrl}${path}`, { ...opts, headers });
    const setCookie = res.headers.get("set-cookie");
    if (setCookie) {
      if (setCookie.includes("Max-Age=0")) cookieHeader = "";
      else cookieHeader = setCookie.split(";")[0];
    }
    return res;
  };
}

function makeE2eCtx(client) {
  const domMap = {
    agentSelect: new FakeElement("select"),
    projectSelect: new FakeElement("select"),
    chatsList: new FakeElement("div"),
    terminalsList: new FakeElement("div"),
    historySection: new FakeElement("section"),
    historyActions: new FakeElement("div"),
    historyList: new FakeElement("div"),
    historySearch: new FakeElement("input"),
    refreshHistoryBtn: new FakeElement("button"),
    sidebar: new FakeElement("aside"),
    gitPanel: new FakeElement("div"),
    terminalPanel: new FakeElement("div"),
    messagesEl: new FakeElement("div"),
    statusStrip: new FakeElement("div"),
    composerWrap: new FakeElement("div"),
    messageInput: new FakeElement("textarea"),
    slashPopover: new FakeElement("div"),
    pendingAttachmentsEl: new FakeElement("div"),
  };
  const dom = new Proxy(domMap, {
    get(target, prop) {
      if (!(prop in target)) target[prop] = new FakeElement("div");
      return target[prop];
    },
  });
  let renderCount = 0;
  const ctx = {
    dom,
    state: {
      selectedKey: null,
      composerKey: null,
      gitOpen: false,
      activeTermHandle: null,
      termEventSource: null,
      pendingAttachments: new Map(),
      sending: new Set(),
      snapshot: { chats: [], terminals: [], notices: [] },
    },
    i18n: createI18n("pt"),
    client,
    renderAll() {
      renderCount++;
      renderSidebar(ctx);
    },
  };
  return { ctx, getRenderCount: () => renderCount };
}

test("fluxo ponta a ponta da Web UI: auth, abrir/dormir/fechar chat, envio e recuperação automática de CSRF", async () => {
  const env = installDomStub();
  const srv = await startFakeLanServer();
  try {
    const client = createClient({ fetchImpl: makeCookieFetch(srv.baseUrl) });
    const { ctx, getRenderCount } = makeE2eCtx(client);

    // 1. Autentica com PIN e carrega metadados (agentes + projetos)
    const auth = await client.authenticate(srv.PIN);
    assert.equal(auth.ok, true);
    await loadMetadata(ctx);
    assert.equal(ctx.dom.agentSelect.children[0].value, "claude-code");
    assert.equal(ctx.dom.projectSelect.children[1].value, "app");

    // 2. Abre trabalho mesmo após rotação/perda do token CSRF (recuperação automática via /api/csrf)
    srv.rotateCsrf("csrf-v2");
    const opened = await openChatJob(ctx, "claude-code", "app");
    assert.equal(opened, true);
    assert.equal(ctx.state.selectedKey, "claude-code|app");
    assert.equal(ctx.state.snapshot.chats.length, 1);
    assert.equal(srv.chats.has("claude-code|app"), true);
    assert.ok(getRenderCount() >= 1);

    // 3. Envia /compact pelo comando do app
    ctx.state.composerKey = "claude-code|app";
    await runAppCommand(ctx, ctx.state.snapshot.chats[0], "compact");
    assert.deepEqual(srv.sentMessages, [{ key: "claude-code|app", text: "/compact" }]);

    // 4. Coloca chat para dormir e verifica estado atualizado imediatamente
    const slept = await sleepChatJob(ctx, "claude-code|app");
    assert.equal(slept, true);
    assert.equal(ctx.state.snapshot.chats[0].state, "ASLEEP");
    assert.equal(srv.chats.get("claude-code|app").state, "ASLEEP");

    // 5. Fecha trabalho e verifica remoção no servidor e na UI
    const closed = await closeChatJob(ctx, "claude-code|app");
    assert.equal(closed, true);
    assert.equal(srv.chats.size, 0);
    assert.equal(ctx.state.snapshot.chats.length, 0);
    assert.equal(ctx.state.selectedKey, null);

    // 6. Falha ao abrir (ex.: max_chats_reached) exibe aviso ao usuário em vez de falhar calado
    srv.setOpenError("max_chats_reached");
    const failedOpen = await openChatJob(ctx, "claude-code", "app");
    assert.equal(failedOpen, false);
    assert.equal(env.alerts.length, 1);
    assert.match(env.alerts[0], /memória/i);

    // 7. Terminal: cria, envia entrada e encerra
    const termRes = await client.api("/api/terminals/create", {
      method: "POST",
      body: JSON.stringify({ folder: "app" }),
    });
    const termData = await termRes.json();
    assert.equal(termData.ok, true);
    ctx.state.snapshot.terminals = [{ handle: termData.handle, title: "bash", folder: "app", running: true }];
    ctx.state.activeTermHandle = termData.handle;
    await sendTermData(ctx, "ls\n");
    assert.deepEqual(srv.termInputs, [{ handle: "term-1", data: "ls\n" }]);

    const closedTerm = await closeTerminalJob(ctx, "term-1");
    assert.equal(closedTerm, true);
    assert.equal(srv.terminals.size, 0);
    assert.equal(ctx.state.snapshot.terminals.length, 0);

    // 8. Logout invalida sessão
    await client.logout();
    await assert.rejects(() => client.api("/api/state"), /unauthorized/);
  } finally {
    await srv.close();
    env.restore();
  }
});
