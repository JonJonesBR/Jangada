import test from "node:test";
import assert from "node:assert/strict";
import { createClient, isPrivatePage } from "../app/src/main/assets/web/api.mjs";

function makeJsonResponse(status, body) {
  return {
    ok: status >= 200 && status < 300,
    status,
    async json() {
      return body;
    },
  };
}

function makeFakeEventSourceClass() {
  const instances = [];
  class FakeEventSource {
    constructor(url) {
      this.url = url;
      this.listeners = new Map();
      this.closed = false;
      this.onopen = null;
      this.onerror = null;
      instances.push(this);
    }
    addEventListener(type, fn) {
      if (!this.listeners.has(type)) this.listeners.set(type, []);
      this.listeners.get(type).push(fn);
    }
    emit(type, data) {
      for (const fn of this.listeners.get(type) || []) {
        fn({ data: typeof data === "string" ? data : JSON.stringify(data) });
      }
    }
    close() {
      this.closed = true;
    }
  }
  return { FakeEventSource, instances };
}

test("api() envia credentials same-origin, trata 401 e apiJson lê erro JSON", async () => {
  const calls = [];
  let unauthorizedCount = 0;

  const client = createClient({
    onUnauthorized: () => { unauthorizedCount++; },
    fetchImpl: async (path, opts) => {
      calls.push({ path, opts });
      if (path === "/api/unauth") return makeJsonResponse(401, { error: "unauthorized" });
      if (path === "/api/fail") return makeJsonResponse(400, { error: "invalid_folder" });
      return makeJsonResponse(200, { ok: true });
    },
  });

  const okRes = await client.api("/api/ping", { method: "POST", body: "{}" });
  assert.equal(okRes.status, 200);
  assert.equal(calls[0].opts.credentials, "same-origin");
  assert.equal(calls[0].opts.headers["Content-Type"], "application/json");

  client.setCsrfToken("tok-csrf");
  await client.api("/api/ping", { method: "POST", body: "{}" });
  assert.equal(calls[1].opts.headers["X-Jangada-CSRF"], "tok-csrf");

  await assert.rejects(() => client.api("/api/unauth"), /unauthorized/);
  assert.equal(unauthorizedCount, 1);

  await assert.rejects(() => client.apiJson("/api/fail"), /invalid_folder/);
});

test("uploadAttachment e FormData não forçam Content-Type application/json", async () => {
  const calls = [];
  const client = createClient({
    fetchImpl: async (path, opts) => {
      calls.push({ path, opts });
      return makeJsonResponse(200, { ok: true, name: "foto.png", guestPath: "/tmp/foto.png" });
    },
  });

  const fd = new FormData();
  fd.append("file", new Blob(["abc"], { type: "text/plain" }), "a.txt");
  await client.api("/api/upload-fd", { method: "POST", body: fd });
  assert.equal(calls[0].opts.credentials, "same-origin");
  assert.equal(calls[0].opts.headers?.["Content-Type"], undefined);

  const upFd = await client.uploadAttachment(fd);
  assert.equal(upFd.ok, true);
  assert.equal(calls[1].opts.headers?.["Content-Type"], undefined);

  const blob = new Blob(["png"], { type: "image/png" });
  const upRaw = await client.uploadAttachment(blob);
  assert.equal(upRaw.ok, true);
  assert.match(calls[2].path, /^\/api\/attachments\?name=print\.png$/);
  assert.equal(calls[2].opts.headers["Content-Type"], "image/png");
});

test("authenticate trata 200, 401 e 429 com retryAfter, e logout faz POST", async () => {
  const calls = [];
  const client = createClient({
    fetchImpl: async (path, opts) => {
      calls.push({ path, opts });
      if (path === "/api/logout") return makeJsonResponse(200, { ok: true });
      const { pin } = JSON.parse(opts.body);
      if (pin === "123456") return makeJsonResponse(200, { ok: true });
      if (pin === "999999") return makeJsonResponse(429, { error: "locked", retryAfter: 45 });
      return makeJsonResponse(401, { error: "invalid_pin" });
    },
  });

  assert.deepEqual(await client.authenticate("123456"), { ok: true, status: 200 });
  assert.deepEqual(await client.authenticate("000000"), { ok: false, status: 401, error: "invalid_pin" });
  assert.deepEqual(await client.authenticate("999999"), { ok: false, status: 429, error: "locked", retryAfter: 45 });

  await client.logout();
  const logoutCall = calls.at(-1);
  assert.equal(logoutCall.path, "/api/logout");
  assert.equal(logoutCall.opts.method, "POST");
  assert.equal(logoutCall.opts.credentials, "same-origin");
});

test("authenticate devolve network_error quando a conexão falha", async () => {
  const client = createClient({
    fetchImpl: async () => {
      throw new Error("offline");
    },
  });
  assert.deepEqual(await client.authenticate("123456"), { ok: false, status: 0, error: "network_error" });
});

test("logout offline não rejeita e limpa o token CSRF local", async () => {
  const calls = [];
  let offline = true;
  const client = createClient({
    fetchImpl: async (path, opts) => {
      calls.push({ path, opts });
      if (path === "/api/logout" && offline) throw new Error("offline");
      return makeJsonResponse(200, { ok: true });
    },
  });
  client.setCsrfToken("tok-csrf");
  await client.logout();
  offline = false;
  await client.api("/api/ping", { method: "POST", body: "{}" });
  assert.equal(calls.at(-1).path, "/api/ping");
  assert.equal(calls.at(-1).opts.headers["X-Jangada-CSRF"], undefined);
});

test("connectEvents recupera o fim do turno e reconecta após erro", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { FakeEventSource, instances } = makeFakeEventSourceClass();
  const states = [];
  const connChanges = [];
  const fetchPaths = [];
  const busy = { chats: [{ key: "c1", busy: true }] };
  const finished = { chats: [{ key: "c1", busy: false, items: [{ text: "Resposta" }] }] };
  const client = createClient({
    EventSourceImpl: FakeEventSource,
    onState: (s) => states.push(s),
    onConnectionChange: (c) => connChanges.push(c),
    fetchImpl: async (path) => {
      fetchPaths.push(path);
      return makeJsonResponse(200, finished);
    },
  });

  const subscription = client.connectEvents();
  const [es] = instances;
  assert.equal(es.url, "/api/events");
  es.emit("snapshot", busy);
  es.onerror();
  await new Promise(setImmediate);

  assert.equal(es.closed, true);
  assert.deepEqual(states, [busy, finished]);
  assert.deepEqual(fetchPaths, ["/api/state"]);
  t.mock.timers.tick(3000);
  assert.equal(instances.length, 2);
  instances[1].emit("snapshot", finished);
  assert.deepEqual(connChanges, [true, false, true]);

  subscription.close();
  t.mock.timers.tick(40_000);
  assert.equal(instances.length, 2);
});

test("connectEvents detecta fluxo sem eventos, respeita pings e cancela recuperação ao fechar", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { FakeEventSource, instances } = makeFakeEventSourceClass();
  const states = [];
  let finishFetch;
  const client = createClient({
    EventSourceImpl: FakeEventSource,
    onState: (s) => states.push(s),
    fetchImpl: () => new Promise((resolve) => { finishFetch = resolve; }),
  });

  const subscription = client.connectEvents();
  const [es] = instances;
  es.emit("snapshot", { chats: [] });
  t.mock.timers.tick(15_000);
  es.emit("ping", {});
  t.mock.timers.tick(20_000);
  assert.equal(es.closed, false);
  t.mock.timers.tick(15_000);
  assert.equal(es.closed, true);

  subscription.close();
  finishFetch(makeJsonResponse(200, { chats: [{ key: "obsoleto" }] }));
  await new Promise(setImmediate);
  t.mock.timers.tick(3000);
  assert.equal(instances.length, 1);
  assert.deepEqual(states, [{ chats: [] }]);
});

test("connectEvents para de reconectar quando a sessão expira", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { FakeEventSource, instances } = makeFakeEventSourceClass();
  let unauth = 0;
  const client = createClient({
    EventSourceImpl: FakeEventSource,
    fetchImpl: async () => makeJsonResponse(401, { error: "unauthorized" }),
    onUnauthorized: () => {
      unauth++;
      subscription.close();
    },
  });
  const subscription = client.connectEvents();

  instances[0].onerror();
  await new Promise(setImmediate);
  t.mock.timers.tick(3000);
  assert.equal(unauth, 1);
  assert.equal(instances.length, 1);
});

test("connectTerminalStream entrega chunks screen e trata 404 como encerrado", async () => {
  const { FakeEventSource } = makeFakeEventSourceClass();
  const chunks = [];
  let closedCount = 0;
  let screenStatus = 200;

  const client = createClient({
    EventSourceImpl: FakeEventSource,
    onTermChunk: (d) => chunks.push(d),
    onTermClosed: () => { closedCount++; },
    fetchImpl: async () => {
      if (screenStatus === 404) return makeJsonResponse(404, { error: "terminal_not_found" });
      return makeJsonResponse(200, { title: "bash", text: "ls\n", running: true });
    },
  });

  const es = client.connectTerminalStream("term 1", { isActive: () => true });
  assert.equal(es.url, "/api/terminals/stream?handle=term%201");

  es.emit("screen", { title: "bash", text: "$ ", running: true });
  assert.equal(chunks.length, 1);
  assert.equal(chunks[0].text, "$ ");

  es.onerror();
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(chunks.length, 2);
  assert.equal(chunks[1].text, "ls\n");

  screenStatus = 404;
  es.onerror();
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(closedCount, 1);
});

test("isPrivatePage só aceita HTTPS ou o próprio aparelho", () => {
  assert.equal(isPrivatePage({ protocol: "https:", hostname: "192.168.0.7" }), true);
  assert.equal(isPrivatePage({ protocol: "http:", hostname: "127.0.0.1" }), true);
  assert.equal(isPrivatePage({ protocol: "http:", hostname: "localhost" }), true);
  assert.equal(isPrivatePage({ protocol: "http:", hostname: "192.168.0.7" }), false);
  assert.equal(isPrivatePage({ protocol: "http:", hostname: "jangada.local" }), false);
});
