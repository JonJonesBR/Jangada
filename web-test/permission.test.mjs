import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { choosePermission } from "../app/src/main/assets/web/cards.mjs";
import { renderChat } from "../app/src/main/assets/web/chat.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

const ALLOW = { id: "allow", label: "Permitir", kind: "ALLOW_ONCE", allows: true };
const ALWAYS = { id: "always", label: "Sempre permitir este comando", kind: "ALLOW_ALWAYS", allows: true };
const DENY = { id: "deny", label: "Recusar", kind: "REJECT_ONCE", allows: false };

/** Desenha um pedido e devolve os botões do cartão, as chamadas à API e um jeito de redesenhar. */
function setup(permission) {
  const env = installDomStub();
  let created = [];
  document.getElementById = () => null;
  const create = document.createElement;
  document.createElement = (tag) => {
    const el = create(tag);
    created.push(el);
    return el;
  };
  const dom = new Proxy({}, { get: (target, name) => (target[name] ??= new FakeElement("div")) });
  const item = { type: "permission", index: 0, requestId: "r1", title: "Rodar comando", questions: [], risks: [], chosen: null, ...permission };
  const chat = {
    key: "claude-code|app", agentId: "claude-code", agentName: "Claude Code", folder: "app",
    state: "WAITING", running: true, busy: false, background: [], items: [item],
  };
  const calls = [];
  const ctx = {
    dom,
    state: { snapshot: { chats: [chat] }, selectedKey: chat.key, viewMode: "normal" },
    i18n: createI18n("pt"),
    client: { api: async (path, opts) => { calls.push(JSON.parse(opts.body)); return { ok: true }; } },
    renderChat: () => renderChat(ctx),
  };
  renderChat(ctx);
  return {
    env, ctx, chat, item, calls,
    card: () => created.filter((el) => el.className === "msg msg-permission").at(-1),
    buttons: () => {
      const actions = created.filter((el) => el.className === "perm-actions").at(-1);
      return actions ? actions.children : created.filter((el) => el.tagName === "BUTTON");
    },
    last: (cls) => created.filter((el) => String(el.className).startsWith(cls)).at(-1),
  };
}

test("botões do pedido mostram o texto de cada opção", async () => {
  const s = setup({ summary: "ls", options: [ALLOW, DENY, ALWAYS] });
  try {
    assert.deepEqual(s.buttons().map((b) => b.textContent), ["Permitir", "Recusar", "Sempre permitir este comando"]);
    // Só o Permitir se destaca; Recusar não se confunde com ele.
    assert.deepEqual(s.buttons().map((b) => b.className), ["btn primary small", "btn danger small", "btn small"]);
    assert.equal(s.card().innerHTML.includes("Alto risco"), false);
    await s.buttons()[0].onclick();
    assert.deepEqual(s.calls, [{ key: "claude-code|app", requestId: "r1", optionId: "allow" }]);
  } finally {
    s.env.restore();
  }
});

test("alto risco avisa e só permite no segundo clique; recusar é na hora", async () => {
  const s = setup({ summary: "git push", risks: ["enviar ao remoto (push)"], options: [ALLOW, DENY] });
  try {
    assert.match(s.card().innerHTML, /Alto risco: enviar ao remoto \(push\)/);
    await s.buttons()[0].onclick();
    assert.equal(s.calls.length, 0);
    assert.equal(s.buttons()[0].textContent, "Confirmar permissão");
    // A conversa é redesenhada o tempo todo: a confirmação não pode se perder nem valer para outro pedido.
    renderChat(s.ctx);
    assert.equal(s.buttons()[0].textContent, "Confirmar permissão");
    await choosePermission(s.ctx, s.chat, { ...s.item, requestId: "r2" }, ALLOW);
    assert.equal(s.calls.length, 0);
    await choosePermission(s.ctx, s.chat, s.item, ALLOW);
    assert.equal(s.calls.length, 0);
    await s.buttons()[0].onclick();
    assert.deepEqual(s.calls.map((c) => c.optionId), ["allow"]);
    await s.buttons()[1].onclick();
    assert.deepEqual(s.calls.map((c) => c.optionId), ["allow", "deny"]);
  } finally {
    s.env.restore();
  }
});

test("a confirmação de alto risco expira", async () => {
  const s = setup({ summary: "rm -rf x", risks: ["apagar arquivos"], options: [ALLOW, DENY] });
  const realNow = Date.now;
  try {
    await s.buttons()[0].onclick();
    Date.now = () => realNow() + 10_001;
    await s.buttons()[0].onclick();
    assert.equal(s.calls.length, 0);
  } finally {
    Date.now = realNow;
    s.env.restore();
  }
});

test("pedido respondido diz o que foi respondido", () => {
  for (const [chosen, cls] of [[ALLOW, "perm-answer allowed"], [DENY, "perm-answer denied"]]) {
    const s = setup({ summary: "ls", options: [ALLOW, DENY], chosen });
    try {
      const info = s.last("perm-answer");
      assert.equal(info.textContent, `Respondido: ${chosen.label}`);
      assert.equal(info.className, cls);
    } finally {
      s.env.restore();
    }
  }
});

test("pergunta do agente também pode ser pulada no painel", async () => {
  const skip = { ...DENY, label: "Pular" };
  const s = setup({
    summary: "", options: [{ ...ALLOW, label: "Responder" }, skip],
    questions: [{ text: "Qual?", header: "", multiSelect: false, options: [{ label: "A", description: "" }] }],
  });
  try {
    const buttons = s.buttons();
    assert.deepEqual(buttons.map((b) => b.textContent), ["Enviar respostas", "Pular"]);
    await buttons[1].onclick();
    assert.deepEqual(s.calls, [{ key: "claude-code|app", requestId: "r1", optionId: "deny" }]);
  } finally {
    s.env.restore();
  }
});

test("os pedidos que o app manda aparecem com nome em todos os botões", async () => {
  // O WebFixtureTest (Kotlin) confere que este arquivo é o que o app envia.
  const sent = JSON.parse(readFileSync(new URL("./fixtures/pedidos-claude.json", import.meta.url), "utf8"));
  const expected = [
    ["Permitir", "Recusar", "Sempre permitir este comando nesta conversa"],
    ["Permitir", "Recusar"],
    ["Aprovar plano", "Continuar planejando"],
    ["Enviar respostas", "Pular"],
  ];
  for (const [index, permission] of sent.entries()) {
    const s = setup({ ...permission, index: 0 });
    try {
      assert.deepEqual(s.buttons().map((b) => b.textContent), expected[index]);
      assert.equal(s.card().innerHTML.includes("Alto risco"), index === 1);
      await s.buttons()[0].onclick?.();
      if (index === 1) assert.equal(s.calls.length, 0, "alto risco pede o segundo clique");
    } finally {
      s.env.restore();
    }
  }
});
