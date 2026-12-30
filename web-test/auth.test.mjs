import test from "node:test";
import assert from "node:assert/strict";
import { createClient } from "../app/src/main/assets/web/api.mjs";
import {
  authErrorMessage,
  createSession,
  loadErrorMessage,
} from "../app/src/main/assets/web/session.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";

function makeResponse(status, body, csrf = null) {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name) => (csrf && name === "X-Jangada-CSRF" ? csrf : null) },
    async json() {
      return body;
    },
  };
}

function makeSession({ fetchImpl, client, tr = createI18n("pt").tr, hash = "" }) {
  const events = [];
  let replaced = 0;
  const storage = new Map();
  const state = { snapshot: { chats: [] }, lastSnapshotAt: null, selectedKey: null };
  let ready = 0;
  const actualClient = client || createClient({ fetchImpl });
  const session = createSession({
    client: actualClient,
    fetchImpl,
    tr,
    location: { search: "", hash },
    history: { replaceState: () => { replaced++; } },
    localStorage: { setItem: (k, v) => storage.set(k, String(v)) },
    state,
    showAuth: (msg) => events.push({ type: "auth", msg }),
    showApp: () => events.push({ type: "app" }),
    showLoadError: (msg) => events.push({ type: "load-error", msg }),
    onReady: () => { ready++; },
  });
  return { session, events, state, storage, client: actualClient, ready: () => ready, replaced: () => replaced };
}

test("bootstrap com falha de rede mostra erro com retry sem pedir PIN e depois carrega", async () => {
  let online = false;
  const { session, events, state, ready } = makeSession({
    fetchImpl: async () => {
      if (!online) throw new Error("offline");
      return makeResponse(200, { chats: [{ key: "c1" }] }, "tok-1");
    },
  });

  await session.bootstrap();
  assert.deepEqual(events, [{
    type: "load-error",
    msg: "Não foi possível carregar o estado do celular. Confira a conexão e tente de novo.",
  }]);
  assert.equal(ready(), 0);

  // "Tentar de novo": repete o bootstrap sem pedir o PIN.
  online = true;
  await session.bootstrap();
  assert.equal(events.filter((e) => e.type === "auth").length, 0);
  assert.equal(events.at(-1).type, "app");
  assert.equal(ready(), 1);
  assert.deepEqual(state.snapshot, { chats: [{ key: "c1" }] });
});

test("bootstrap com 5xx mostra erro com retry, não a tela do PIN", async () => {
  const { session, events, ready } = makeSession({
    fetchImpl: async () => makeResponse(503, { error: "unavailable" }),
  });

  await session.bootstrap();
  assert.deepEqual(events, [{
    type: "load-error",
    msg: "Não foi possível carregar o estado do celular. Confira a conexão e tente de novo.",
  }]);
  assert.equal(events.some((e) => e.type === "auth"), false);
  assert.equal(ready(), 0);
});

test("bootstrap com 401 abre a tela do PIN, sem tela de erro", async () => {
  const { session, events, ready } = makeSession({
    fetchImpl: async () => makeResponse(401, { error: "unauthorized" }),
  });

  await session.bootstrap();
  assert.deepEqual(events, [{ type: "auth", msg: undefined }]);
  assert.equal(events.some((e) => e.type === "load-error"), false);
  assert.equal(ready(), 0);
});

test("login com 403 e 5xx mostra mensagem genérica, não PIN inválido", async () => {
  for (const status of [403, 500, 503]) {
    const { session, events } = makeSession({
      fetchImpl: async (path) => {
        assert.equal(path, "/api/auth");
        return makeResponse(status, { error: `HTTP_${status}` });
      },
    });
    const ok = await session.login("123456");
    assert.equal(ok, false);
    assert.deepEqual(events, [{
      type: "auth",
      msg: "Não foi possível entrar. Tente de novo.",
    }]);
    assert.doesNotMatch(events[0].msg, /PIN inválido/);
  }
});

test("login distingue 401, 429 e falha de rede, em pt e en", async () => {
  const responses = new Map([
    ["401", async () => makeResponse(401, { error: "invalid_pin" })],
    ["429", async () => makeResponse(429, { error: "locked", retryAfter: 12 })],
    ["0", async () => { throw new Error("offline"); }],
  ]);
  for (const [key, fetchImpl] of responses) {
    const { session, events } = makeSession({ fetchImpl });
    await session.login("000000");
    const msg = events[0].msg;
    if (key === "401") assert.match(msg, /PIN inválido/);
    if (key === "429") assert.match(msg, /Aguarde 12s/);
    if (key === "0") assert.match(msg, /Não foi possível falar com o celular/);
  }

  const en = authErrorMessage({ status: 403, error: "forbidden" }, createI18n("en-US").tr);
  assert.equal(en, "Could not sign in. Try again.");
  assert.equal(
    loadErrorMessage(createI18n("en-US").tr),
    "Could not load the state from the phone. Check the connection and try again.",
  );
});

test("link com #pin inválido só usa PIN inválido para 401", async () => {
  for (const [status, expected] of [
    [401, /PIN inválido/],
    [403, /Não foi possível entrar\. Tente de novo\./],
    [500, /Não foi possível entrar\. Tente de novo\./],
    [429, /Muitas tentativas/],
  ]) {
    const { session, events, replaced } = makeSession({
      fetchImpl: async () => makeResponse(status, { error: "x" }),
      hash: "#pin=123456",
    });
    await session.bootstrap();
    assert.equal(replaced(), 1);
    assert.equal(events[0].type, "auth");
    assert.match(events[0].msg, expected);
  }
});
