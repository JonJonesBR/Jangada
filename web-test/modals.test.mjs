import test from "node:test";
import assert from "node:assert/strict";
import {
  closeModal,
  downloadBackup,
  downloadSealedBackup,
  openModal,
  renderCatalogInto,
  renderLimitsInto,
  renderSettingsBody,
  showAttachmentsModal,
  showContextModal,
  showHandoffModal,
  showModelModal,
  showProjectsModal,
  showSettingsModal,
  showSystemModal,
} from "../app/src/main/assets/web/modals.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

class RichFakeElement extends FakeElement {
  constructor(tag = "div") {
    super(tag);
    this.isConnected = true;
    this.checked = false;
    this.indeterminate = false;
    this.parentElement = null;
  }
  appendChild(child) {
    if (child && typeof child === "object") child.parentElement = this;
    return super.appendChild(child);
  }
  append(...nodes) {
    for (const n of nodes) this.appendChild(n);
  }
  replaceChildren(...nodes) {
    for (const n of nodes) {
      if (n && typeof n === "object") n.parentElement = this;
    }
    super.replaceChildren(...nodes);
  }
  get nextElementSibling() {
    if (!this.parentElement) return null;
    const idx = this.parentElement.children.indexOf(this);
    return idx >= 0 ? (this.parentElement.children[idx + 1] ?? null) : null;
  }
  contains(node) {
    if (node === this) return true;
    return this.children.some((c) => typeof c?.contains === "function" && c.contains(node));
  }
  insertAdjacentHTML() {}
  after() {}
  dispatchEvent() {}
  querySelector(selector) {
    if (this._queried?.has(selector)) return this._queried.get(selector);
    const el = new RichFakeElement("div");
    if (selector === "[data-all]") {
      const wrap = new RichFakeElement("label");
      wrap.appendChild(el);
      wrap.appendChild(new RichFakeElement("span"));
    }
    if (!this._queried) this._queried = new Map();
    this._queried.set(selector, el);
    return el;
  }
}

function installRichDomStub() {
  const env = installDomStub();
  const prevPrompt = globalThis.prompt;
  const prevConfirm = globalThis.confirm;
  globalThis.document.createElement = (tag) => new RichFakeElement(tag);
  return {
    ...env,
    restore() {
      globalThis.prompt = prevPrompt;
      globalThis.confirm = prevConfirm;
      env.restore();
    },
  };
}

function makeModalsCtx(overrides = {}) {
  const apiCalls = [];
  let metadataReloads = 0;
  const ctx = {
    dom: {
      modalTitle: new RichFakeElement("h2"),
      modalBody: new RichFakeElement("div"),
      modalBackdrop: new RichFakeElement("div"),
      messageInput: new RichFakeElement("textarea"),
    },
    state: {
      catalogTimer: null,
      catalogHadRunning: false,
      backupFrame: null,
      modalSeq: 0,
      selectedKey: "claude-code|app",
    },
    i18n: createI18n("pt"),
    loadMetadata: async () => { metadataReloads++; },
    client: {
      api: async (path, opts = {}) => {
        apiCalls.push({ path, opts });
        if (overrides.apiHandler) return overrides.apiHandler(path, opts);
        return { ok: true, json: async () => ({ ok: true }) };
      },
      apiJson: async (path, opts = {}) => {
        apiCalls.push({ path, opts });
        if (overrides.apiJsonHandler) return overrides.apiJsonHandler(path, opts);
        return { ok: true };
      },
    },
  };
  ctx.dom.modalBackdrop.classList.add("hidden");
  return { ctx, apiCalls, getMetadataReloads: () => metadataReloads };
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

test("renderSettingsBody oferece a economia do agy e do Codex com e sem o modelo leve", () => {
  const env = installRichDomStub();
  try {
    const { ctx } = makeModalsCtx();
    renderSettingsBody(ctx, { agyEconomy: "light", codexEconomy: "on" });
    const selects = [];
    const walk = (el) => { if (el.tagName === "SELECT") selects.push(el); (el.children || []).forEach(walk); };
    walk(ctx.dom.modalBody);
    const values = selects.map((sel) => sel.children.map((o) => o.value));
    assert.equal(values.filter((v) => v.join() === "off,on,light").length, 2, JSON.stringify(values));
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

    const form = env.body.appended.find((el) => el.tagName === "FORM");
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

test("backup de tudo manda a senha por POST e só o bilhete no download", async () => {
  const env = installDomStub();
  try {
    const { ctx } = makeModalsCtx();
    const calls = [];
    ctx.client = { api: async (url, opts) => { calls.push([url, opts]); return { ok: true, json: async () => ({ ok: true, ticket: "bilhete-1" }) }; } };
    const msgEl = new FakeElement("div");

    assert.equal(await downloadSealedBackup(ctx, "curta", "curta", msgEl), false);
    assert.match(msgEl.textContent, /10 caracteres/);
    assert.equal(await downloadSealedBackup(ctx, "senha-comprida", "outra-senha-x", msgEl), false);
    assert.match(msgEl.textContent, /iguais/);
    assert.equal(calls.length, 0);

    assert.equal(await downloadSealedBackup(ctx, "senha-comprida", "senha-comprida", msgEl), true);
    assert.equal(calls[0][0], "/api/backup/password");
    assert.equal(JSON.parse(calls[0][1].body).password, "senha-comprida");
    const form = env.body.appended.find((el) => el.tagName === "FORM");
    assert.deepEqual(form.children.map((el) => [el.name, el.value]), [["scope", "everything"], ["ticket", "bilhete-1"]]);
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
      contextUsage: { used: 120000, size: 200000, percent: 60, cacheHitPercent: 85, cacheWarm: true },
    });
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), false);
    assert.match(ctx.dom.modalBody.children[0].innerHTML, /85%/);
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

test("guarda modalSeq impede que resposta atrasada sobrescreva outro modal ou reabra após fechar", async () => {
  const env = installRichDomStub();
  try {
    let resolveSettings;
    let rejectSystem;
    const { ctx } = makeModalsCtx({
      apiHandler: (path) => {
        if (path === "/api/settings") {
          return new Promise((resolve) => { resolveSettings = resolve; });
        }
        if (path === "/api/system/info") {
          return new Promise((_resolve, reject) => { rejectSystem = reject; });
        }
        return { ok: true, json: async () => ({ ok: true }) };
      },
    });

    const settingsPromise = showSettingsModal(ctx);
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), false);
    assert.match(ctx.dom.modalBody.innerHTML, /Carregando configurações/);

    // Outro modal abre antes da resposta anterior chegar: resposta atrasada deve ser descartada.
    openModal(ctx, "Modal ativo", (body) => {
      const span = document.createElement("span");
      span.textContent = "Conteúdo preservado";
      body.appendChild(span);
    });
    resolveSettings({ ok: true, json: async () => ({ simpleMode: true }) });
    await settingsPromise;
    assert.equal(ctx.dom.modalTitle.textContent, "Modal ativo");
    assert.equal(ctx.dom.modalBody.children[0].textContent, "Conteúdo preservado");

    // Fechar o modal antes da falha de /api/system/info também descarta a escrita de erro.
    const systemPromise = showSystemModal(ctx);
    closeModal(ctx);
    rejectSystem(new Error("network"));
    await systemPromise;
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), true);
    assert.equal(ctx.dom.modalBody.children.length, 0);
    assert.doesNotMatch(ctx.dom.modalBody.innerHTML, /Erro ao carregar informações do sistema/);
  } finally {
    env.restore();
  }
});

test("renderCatalogInto agenda timer enquanto roda, cancela desinstalação sem confirm e closeModal limpa timer", async () => {
  const env = installRichDomStub();
  try {
    const { ctx, apiCalls, getMetadataReloads } = makeModalsCtx();
    globalThis.confirm = () => false;

    const body = document.createElement("div");
    renderCatalogInto(ctx, body, {
      agents: [
        { id: "claude-code", name: "Claude Code", installed: true, taskState: "RUNNING", taskLine: "Baixando..." },
        { id: "opencode", name: "OpenCode", installed: true, taskState: "IDLE" },
      ],
    });
    assert.equal(ctx.state.catalogHadRunning, true);
    assert.ok(ctx.state.catalogTimer);

    const uninstallBtn = body.children[1].children[0].children.find((b) => b.textContent === "Desinstalar");
    assert.ok(uninstallBtn);
    await uninstallBtn.onclick();
    assert.equal(apiCalls.length, 0);

    closeModal(ctx);
    assert.equal(ctx.state.catalogTimer, null);
    assert.equal(ctx.state.catalogHadRunning, false);

    // Quando catálogo tinha agente rodando e passa a ocioso, recarrega metadados.
    ctx.state.catalogHadRunning = true;
    renderCatalogInto(ctx, body, { agents: [{ id: "opencode", name: "OpenCode", installed: true }] });
    assert.equal(getMetadataReloads(), 1);
    assert.equal(ctx.state.catalogHadRunning, false);
  } finally {
    env.restore();
  }
});

test("showProjectsModal ignora nomes vazios/inválidos no prompt e exclui projeto quando confirmado", async () => {
  const env = installRichDomStub();
  try {
    const prompts = ["", "   ", "app"];
    globalThis.prompt = () => prompts.shift();
    globalThis.confirm = () => true;

    const { ctx, apiCalls } = makeModalsCtx({
      apiJsonHandler: async (path) => {
        if (path === "/api/projects") return { projects: [{ name: "app", branch: "main" }] };
        return { ok: true };
      },
    });

    showProjectsModal(ctx);
    await new Promise((r) => setTimeout(r, 0));

    const view = ctx.dom.modalBody.children[0];
    const gProj = view.children[0];
    const entry = gProj.children[0];
    const actions = entry.children[0];
    const wtBtn = actions.children.find((b) => b.textContent === "Worktree");
    const copyBtn = actions.children.find((b) => b.textContent === "Duplicar");
    const renBtn = actions.children.find((b) => b.textContent === "Renomear");
    const delBtn = actions.children.find((b) => b.textContent === "Excluir");

    await wtBtn.onclick();
    await copyBtn.onclick();
    await renBtn.onclick();
    assert.equal(apiCalls.filter((c) => c.path !== "/api/projects").length, 0);

    await delBtn.onclick();
    const deleteCall = apiCalls.find((c) => c.path === "/api/projects/delete");
    assert.ok(deleteCall);
    assert.deepEqual(JSON.parse(deleteCall.opts.body), { name: "app" });
  } finally {
    env.restore();
  }
});

test("showAttachmentsModal trata erro HTTP 409 attachments_busy ao tentar excluir anexo", async () => {
  const env = installRichDomStub();
  try {
    globalThis.confirm = () => true;
    const files = [{ name: "log.txt", bytes: 1024, modifiedAt: 1000, protected: false }];
    const { ctx, apiCalls } = makeModalsCtx({
      apiJsonHandler: async (path) => {
        if (path === "/api/attachments") return { attachments: files };
        if (path === "/api/attachments/delete") throw new Error("attachments_busy");
        return { ok: true };
      },
    });

    showAttachmentsModal(ctx);
    await new Promise((r) => setTimeout(r, 0));

    const view = ctx.dom.modalBody.children[0];
    const list = view.querySelector("[data-files]");
    const status = view.querySelector("[role=status]");
    const row = list.children[0];
    const actions = row.children[1];
    const deleteBtn = actions.children.find((b) => b.textContent === "Excluir");
    assert.ok(deleteBtn);

    await deleteBtn.onclick();
    const delCall = apiCalls.find((c) => c.path === "/api/attachments/delete");
    assert.ok(delCall);
    assert.match(status.textContent, /Feche trabalhos e terminais/);
  } finally {
    env.restore();
  }
});

test("showHandoffModal e showModelModal enviam seleção e showHandoffModal limpa modal ao abrir agente destino", async () => {
  const env = installRichDomStub();
  try {
    const { ctx, apiCalls } = makeModalsCtx({
      apiHandler: async (path) => {
        if (path.startsWith("/api/chats/handoff")) {
          return { ok: true, json: async () => ({ ok: true, prompt: "Resumo da tarefa", secretWarning: "Possível segredo" }) };
        }
        if (path === "/api/agents") {
          return { ok: true, json: async () => ({ agents: [{ id: "claude-code", name: "Claude Code" }, { id: "opencode", name: "OpenCode" }] }) };
        }
        if (path === "/api/chats/open") {
          return { ok: true, json: async () => ({ key: "opencode|app" }) };
        }
        return { ok: true, json: async () => ({ ok: true }) };
      },
    });

    showModelModal(ctx, {
      key: "claude-code|app",
      configOptions: [{ id: "effort", name: "Esforço", current: "low", choices: [{ id: "low", label: "Baixo" }, { id: "high", label: "Alto" }] }],
    });
    const sel = ctx.dom.modalBody.children[0].children[1];
    sel.value = "high";
    await sel.listeners.get("change")[0]();
    assert.deepEqual(JSON.parse(apiCalls[0].opts.body), { key: "claude-code|app", optionId: "effort", value: "high" });

    await showHandoffModal(ctx, { key: "claude-code|app", agentId: "claude-code", folder: "app" });
    const warn = ctx.dom.modalBody.children.find((el) => el.className === "auth-error");
    assert.equal(warn.textContent, "Possível segredo");
    const targetBtn = ctx.dom.modalBody.children.find((el) => el.tagName === "BUTTON");
    assert.equal(targetBtn.textContent, "OpenCode");

    await targetBtn.onclick();
    assert.equal(ctx.dom.modalBackdrop.classList.contains("hidden"), true);
    assert.equal(ctx.state.selectedKey, "opencode|app");
    assert.equal(ctx.dom.messageInput.value, "Resumo da tarefa");
    assert.equal(ctx.dom.messageInput.focused, true);
    assert.equal(env.storage.get("jangada_draft_opencode|app"), "Resumo da tarefa");
  } finally {
    env.restore();
  }
});

test("renderSettingsBody salva alteração de select e reverte valor quando API falha", async () => {
  const env = installRichDomStub();
  try {
    let shouldFail = false;
    const { ctx, apiCalls } = makeModalsCtx({
      apiJsonHandler: async () => {
        if (shouldFail) throw new Error("save_failed");
        return { ok: true };
      },
    });

    renderSettingsBody(ctx, { simpleMode: false, chatTextScale: 1, chatModel: "", chatModelOptions: ["", "opus"] });
    const firstSelectGroup = ctx.dom.modalBody.children[1];
    const selectRow = firstSelectGroup.children.find((el) => el.children.some((c) => c.tagName === "SELECT"));
    assert.ok(selectRow);
    const sel = selectRow.children.find((c) => c.tagName === "SELECT");
    const initialVal = sel.value;
    const nextOpt = sel.children.find((o) => o.value !== initialVal);
    assert.ok(nextOpt);

    sel.value = nextOpt.value;
    await sel.listeners.get("change")[0]();
    assert.equal(apiCalls[0].path, "/api/settings");
    assert.equal(ctx.dom.modalBody.children[0].textContent, "Salvo!");

    shouldFail = true;
    sel.value = initialVal;
    await sel.listeners.get("change")[0]();
    assert.equal(sel.value, nextOpt.value);
    assert.equal(ctx.dom.modalBody.children[0].textContent, "Não foi possível salvar.");
  } finally {
    env.restore();
  }
});

test("renderSettingsBody reverte toggle quando API falha", async () => {
  const env = installRichDomStub();
  try {
    let shouldFail = false;
    const { ctx, apiCalls } = makeModalsCtx({
      apiJsonHandler: async () => {
        if (shouldFail) throw new Error("save_failed");
        return { ok: true };
      },
    });

    renderSettingsBody(ctx, { simpleMode: true, enterSends: false });
    const group = ctx.dom.modalBody.children[1];
    const row = group.children[0];
    const input = row.querySelector("input");
    input.checked = true;

    input.checked = false;
    await input.listeners.get("change")[0]({ target: input });
    assert.equal(apiCalls[0].path, "/api/settings");
    assert.deepEqual(JSON.parse(apiCalls[0].opts.body), { simpleMode: false });
    assert.equal(input.checked, false);
    assert.equal(input.disabled, false);

    shouldFail = true;
    input.checked = true;
    await input.listeners.get("change")[0]({ target: input });
    assert.equal(input.checked, false);
    assert.equal(input.disabled, false);
    assert.equal(ctx.dom.modalBody.children[0].textContent, "Não foi possível salvar.");
  } finally {
    env.restore();
  }
});

test("renderSettingsBody oferece os níveis de esforço que o app aceita", () => {
  const env = installRichDomStub();
  try {
    const { ctx } = makeModalsCtx();
    const efforts = (cfg) => {
      renderSettingsBody(ctx, cfg);
      const rows = ctx.dom.modalBody.children[1].children.filter((el) => el.children.some((c) => c.tagName === "SELECT"));
      const sel = rows[1].children.find((c) => c.tagName === "SELECT");
      return sel.children.map((o) => [o.value, o.textContent]);
    };
    // Um nível que a página ainda não conhece aparece com o próprio nome.
    assert.deepEqual(efforts({ chatEffort: "xhigh", chatEffortOptions: ["", "low", "xhigh", "novo"] }), [
      ["", "Padrão"], ["low", "Baixo"], ["xhigh", "Muito alto"], ["novo", "novo"],
    ]);
  } finally {
    env.restore();
  }
});

test("renderSettingsBody oferece os modelos do Claude que o app manda", () => {
  const env = installRichDomStub();
  try {
    const { ctx } = makeModalsCtx();
    renderSettingsBody(ctx, {
      chatModel: "opusplan",
      chatModelOptions: ["", "fable", "opusplan", "claude-haiku-5-5", "novo"],
    });
    const row = ctx.dom.modalBody.children[1].children.find((el) => el.children.some((c) => c.tagName === "SELECT"));
    const sel = row.children.find((c) => c.tagName === "SELECT");
    assert.deepEqual(sel.children.map((o) => [o.value, o.textContent]), [
      ["", "Padrão da conta"], ["fable", "Fable"], ["opusplan", "Opus para planejar, Sonnet para fazer"],
      ["claude-haiku-5-5", "Haiku 5.5"], ["novo", "novo"],
    ]);
    assert.equal(sel.children.find((o) => o.selected).value, "opusplan");
  } finally {
    env.restore();
  }
});

test("renderSettingsBody oferece a compactação por tamanho e por percentual", () => {
  const env = installRichDomStub();
  try {
    const { ctx } = makeModalsCtx();
    renderSettingsBody(ctx, { autoCompact: "200k", autoCompactOptions: ["auto", "default", "off", "200k", "50"] });
    const rows = ctx.dom.modalBody.children[1].children.filter((el) => el.children.some((c) => c.tagName === "SELECT"));
    const sel = rows[2].children.find((c) => c.tagName === "SELECT");
    assert.deepEqual(sel.children.map((o) => [o.value, o.textContent]), [
      ["auto", "Automática"], ["default", "Padrão do agente"], ["off", "Desligada"], ["200k", "200 mil tokens"], ["50", "50%"],
    ]);
  } finally {
    env.restore();
  }
});

test("renderSettingsBody oferece os tres modos da economia do OpenCode", () => {
  const env = installRichDomStub();
  try {
    const { ctx } = makeModalsCtx();
    renderSettingsBody(ctx, { openCodeEconomy: "free" });
    const all = [];
    const walk = (el) => { all.push(el); for (const c of el.children ?? []) walk(c); };
    walk(ctx.dom.modalBody);
    const selects = all.filter((el) => el.tagName === "SELECT");
    const openCodeSel = selects.find((s) => s.children.some((o) => o.value === "free"));
    assert.ok(openCodeSel);
    assert.deepEqual(openCodeSel.children.map((o) => o.value), ["off", "on", "free"]);
    assert.equal(openCodeSel.children.find((o) => o.selected).value, "free");
  } finally {
    env.restore();
  }
});

test("renderSettingsBody oferece os quatro modos da economia do Command Code", () => {
  const env = installRichDomStub();
  try {
    const { ctx } = makeModalsCtx();
    renderSettingsBody(ctx, { commandCodeEconomy: "light" });
    const all = [];
    const walk = (el) => { all.push(el); for (const c of el.children ?? []) walk(c); };
    walk(ctx.dom.modalBody);
    const selects = all.filter((el) => el.tagName === "SELECT");
    const cmdSel = selects.find((s) => s.children.length === 4 && s.children.some((o) => o.value === "free"));
    assert.ok(cmdSel);
    assert.deepEqual(cmdSel.children.map((o) => o.value), ["off", "on", "light", "free"]);
    assert.equal(cmdSel.children.find((o) => o.selected).value, "light");
  } finally {
    env.restore();
  }
});

test("sem HTTPS, a tela não mostra o formulário de chaves e explica como ativar", () => {
  const env = installRichDomStub();
  const before = Object.getOwnPropertyDescriptor(globalThis, "location");
  const page = (protocol) => {
    Object.defineProperty(globalThis, "location", { configurable: true, value: { protocol, hostname: "192.168.0.7" } });
    const { ctx } = makeModalsCtx();
    renderSettingsBody(ctx, {});
    const all = [];
    const walk = (el) => { all.push(el); for (const c of el.children ?? []) walk(c); };
    walk(ctx.dom.modalBody);
    return {
      forms: all.filter((el) => el.tagName === "FORM").length,
      explained: all.some((el) => String(el.textContent).includes("ative o HTTPS")),
    };
  };
  try {
    const open = page("http:");
    const sealed = page("https:");
    assert.equal(open.explained, true);
    assert.equal(sealed.explained, false);
    assert.equal(sealed.forms, open.forms + 1);
  } finally {
    if (before) Object.defineProperty(globalThis, "location", before);
    else delete globalThis.location;
    env.restore();
  }
});

test("renderSettingsBody mostra ecossistema de agentes e envia patches de perfil, papel e modelo", async () => {
  const env = installRichDomStub();
  try {
    const { ctx, apiCalls } = makeModalsCtx();
    renderSettingsBody(ctx, {
      callProfile: "economy",
      callStatsToday: "OpenCode 2 · Codex 1",
      callRoleAgents: { auxiliar: "opencode", revisor: "" },
      callRoles: [{ agentId: "opencode", agentName: "OpenCode", role: "" }],
      callAgents: [
        {
          agentId: "opencode",
          agentName: "OpenCode",
          enabled: true,
          quotaCap: 80,
          lightModel: "opencode/beam-free",
          criticalModel: "",
          suggestedModels: ["opencode-go/deepseek-v4.1-flash", "opencode/beam-free"],
        },
      ],
    });
    const all = [];
    const walk = (el) => { all.push(el); for (const c of el.children ?? []) walk(c); };
    walk(ctx.dom.modalBody);

    assert.ok(all.some((el) => String(el.textContent).includes("OpenCode 2 · Codex 1")));

    const selects = all.filter((el) => el.tagName === "SELECT");
    const profileSel = selects.find((s) => s.children.map((o) => o.value).join() === "balanced,economy,quality");
    assert.ok(profileSel);
    assert.equal(profileSel.children.find((o) => o.selected).value, "economy");
    profileSel.value = "quality";
    await profileSel.listeners.get("change")[0]();

    const capSel = selects.find((s) => s.children.map((o) => o.value).join() === "70,80,90,100");
    assert.ok(capSel);
    assert.equal(capSel.children.find((o) => o.selected).value, "80");
    capSel.value = "70";
    await capSel.listeners.get("change")[0]();

    const lightInput = all.find((el) => el.tagName === "INPUT" && el.value === "opencode/beam-free");
    assert.ok(lightInput);
    lightInput.value = "opencode-go/deepseek-v4.1-flash";
    await lightInput.listeners.get("change")[0]();

    const bodies = apiCalls.map((c) => JSON.parse(c.opts.body));
    assert.deepEqual(bodies[0], { callProfile: "quality" });
    assert.deepEqual(bodies[1], { callAgents: { opencode: { quotaCap: 70 } } });
    assert.deepEqual(bodies[2], { callAgents: { opencode: { lightModel: "opencode-go/deepseek-v4.1-flash" } } });
  } finally {
    env.restore();
  }
});
