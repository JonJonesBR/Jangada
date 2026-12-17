import test from "node:test";
import assert from "node:assert/strict";
import {
  closeModal,
  downloadBackup,
  openModal,
  renderLimitsInto,
  showContextModal,
} from "../app/src/main/assets/web/modals.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

function makeModalsCtx() {
  const apiCalls = [];
  const ctx = {
    dom: {
      modalTitle: new FakeElement("h2"),
      modalBody: new FakeElement("div"),
      modalBackdrop: new FakeElement("div"),
    },
    state: {
      catalogTimer: null,
      catalogHadRunning: false,
      backupFrame: null,
    },
    i18n: createI18n("pt"),
    client: {
      api: async (path, opts = {}) => {
        apiCalls.push({ path, opts });
        return { ok: true, json: async () => ({ ok: true }) };
      },
    },
  };
  ctx.dom.modalBackdrop.classList.add("hidden");
  return { ctx, apiCalls };
}

test("openModal abre com título/conteúdo e closeModal limpa timer e corpo", () => {
  const env = installDomStub();
  try {
    const { ctx } = makeModalsCtx();
    ctx.state.catalogTimer = setTimeout(() => {}, 10_000);
    ctx.state.catalogHadRunning = true;

    openModal(ctx, "Título teste", (body) => {
      const p = document.createElement("p");
      p.textContent = "Conteúdo";
      body.appendChild(p);
    });
    assert.equal(ctx.dom.modalTitle.textContent, "Título teste");
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), false);
    assert.equal(ctx.dom.modalBody.children.length, 1);

    closeModal(ctx);
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), true);
    assert.equal(ctx.dom.modalBody.children.length, 0);
    assert.equal(ctx.state.catalogTimer, null);
    assert.equal(ctx.state.catalogHadRunning, false);
  } finally {
    env.restore();
  }
});

test("downloadBackup submete formulário GET no iframe oculto e exibe erro JSON retornado", () => {
  const env = installDomStub();
  try {
    const { ctx } = makeModalsCtx();
    const msgEl = new FakeElement("div");

    downloadBackup(ctx, "everything", msgEl);
    assert.ok(ctx.state.backupFrame);
    assert.equal(ctx.state.backupFrame.name, "jangada-backup-download");

    const form = env.body.children.find((el) => el.tagName === "FORM");
    assert.ok(form);
    assert.equal(form.action, "/api/backup/export");
    assert.equal(form.submitted, true);
    assert.equal(form.removed, true);
    assert.equal(form.children[0].value, "everything");

    ctx.state.backupFrame.contentDocument = {
      body: { textContent: JSON.stringify({ error: "backup_busy" }) },
    };
    ctx.state.backupFrame.onload();
    assert.match(msgEl.textContent, /backup_busy/);
  } finally {
    env.restore();
  }
});

test("renderLimitsInto exibe estado vazio e janelas com destaque de alerta", () => {
  const env = installDomStub();
  try {
    const { ctx } = makeModalsCtx();
    const emptyBox = new FakeElement("div");
    renderLimitsInto(ctx, emptyBox, null, "Claude");
    assert.equal(emptyBox.children.length, 2);
    assert.match(emptyBox.children[1].textContent, /Sem leitura/);

    const fullBox = new FakeElement("div");
    renderLimitsInto(ctx, fullBox, {
      windows: [{ kind: "five_hour", usedPercent: 85 }],
      usage: { days: 7, zenCost: 1.5, freeTokens: 100 },
    }, null);
    assert.equal(fullBox.children.length, 2);
    assert.match(fullBox.children[0].innerHTML, /progress-fill warn/);
    assert.match(fullBox.children[1].textContent, /1\.50/);
  } finally {
    env.restore();
  }
});

test("showContextModal exibe progresso e botão de compactar envia /compact", async () => {
  const env = installDomStub();
  try {
    const { ctx, apiCalls } = makeModalsCtx();
    showContextModal(ctx, {
      key: "claude-code|app",
      contextUsage: { used: 120000, size: 200000, percent: 60 },
    });
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), false);
    const compactBtn = ctx.dom.modalBody.children.find((el) => el.tagName === "BUTTON");
    assert.ok(compactBtn);

    await compactBtn.onclick();
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), true);
    assert.equal(apiCalls.length, 1);
    assert.equal(apiCalls[0].path, "/api/chats/send");
    assert.equal(JSON.parse(apiCalls[0].opts.body).text, "/compact");
  } finally {
    env.restore();
  }
});
