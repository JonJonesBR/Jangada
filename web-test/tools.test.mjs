import test from "node:test";
import assert from "node:assert/strict";
import {
  clock,
  daysLabel,
  discardChange,
  minuteOf,
  pointSummary,
  showExtrasModal,
  showPointsModal,
  showReviewModal,
  showSchedulesModal,
  toolError,
} from "../app/src/main/assets/web/tools.mjs";
import { createI18n } from "../app/src/main/assets/web/i18n.mjs";
import { FakeElement, installDomStub } from "./dom-stub.mjs";

const pt = (text) => text;

function all(node, found = []) {
  found.push(node);
  for (const child of node.children) all(child, found);
  return found;
}
const texts = (node) => all(node).map((e) => e.textContent).filter(Boolean).join("\n");
const buttonNamed = (node, name) => all(node).find((e) => e.tagName === "BUTTON" && e.textContent === name);
const field = (node, label) => all(node).find((e) => e.getAttribute("aria-label") === label);
/** Toca e espera também a janela que o toque recarrega. */
async function click(button) {
  await button.onclick({ currentTarget: button });
  await new Promise((resolve) => { setImmediate(resolve); });
}

/** [answers]: ação -> resposta (ou função do corpo enviado). */
function setup(answers) {
  const env = installDomStub();
  const before = { confirm: globalThis.confirm, Event: globalThis.Event };
  const asked = [];
  globalThis.confirm = (text) => { asked.push(text); return setupState.yes; };
  const setupState = { yes: true };
  const sent = [];
  const select = (...options) => {
    const node = new FakeElement("select");
    for (const [value, textContent] of options) node.appendChild(Object.assign(new FakeElement("option"), { value, textContent }));
    node.value = options[0][0];
    return node;
  };
  const input = new FakeElement("textarea");
  input.dispatchEvent = () => {};
  const ctx = {
    dom: {
      modalTitle: new FakeElement("h2"), modalBody: new FakeElement(), modalBackdrop: new FakeElement(), messageInput: input,
      agentSelect: select(["claude-code", "Claude Code"], ["codex", "Codex"]), projectSelect: select(["", "Raiz"], ["app", "app"]),
    },
    state: { modalSeq: 0 },
    i18n: createI18n("pt"),
    client: {
      api: async (path, { body }) => {
        const action = path.replace("/api/tools/", "");
        const request = JSON.parse(body);
        sent.push([action, request]);
        const answer = answers[action];
        if (!answer) throw new Error("sem resposta");
        const data = typeof answer === "function" ? answer(request) : answer;
        return { ok: true, json: async () => data };
      },
    },
  };
  return {
    ctx, sent, asked, body: ctx.dom.modalBody, answer: (yes) => { setupState.yes = yes; },
    restore() {
      globalThis.confirm = before.confirm;
      env.restore();
    },
  };
}

test("hora e dias da tarefa vão e voltam", () => {
  assert.equal(clock(9 * 60 + 5), "09:05");
  assert.equal(minuteOf("09:05"), 545);
  assert.equal(minuteOf("24:00"), -1);
  assert.equal(minuteOf(""), -1);
  assert.equal(daysLabel(pt, []), "uma vez");
  assert.equal(daysLabel(pt, [1, 2, 3, 4, 5, 6, 7]), "todo dia");
  assert.equal(daysLabel(pt, [1, 7]), "dom, seg");
});

test("a lista de tarefas mostra o que cada uma faz e apaga só depois do sim", async () => {
  const task = { id: "t1", agentName: "Claude Code", folder: "app", text: "<b>Rodar testes</b>", minute: 480, days: [1], enabled: true, next: 0, last: 0, result: "", approveAll: true };
  const page = setup({ schedules: { ok: true, tasks: [task] }, "schedule-delete": { ok: true } });
  try {
    await showSchedulesModal(page.ctx);
    const shown = texts(page.body);
    assert.match(shown, /08:00 · seg/);
    assert.match(shown, /<b>Rodar testes<\/b>/, "o pedido entra como texto, e não como HTML");
    assert.match(shown, /Aprova tudo sem perguntar/);
    page.answer(false);
    await click(buttonNamed(page.body, "Apagar"));
    assert.equal(page.sent.some(([action]) => action === "schedule-delete"), false);
    page.answer(true);
    await click(buttonNamed(page.body, "Apagar"));
    assert.deepEqual(page.sent.find(([action]) => action === "schedule-delete"), ["schedule-delete", { id: "t1" }]);
  } finally {
    page.restore();
  }
});

test("a tarefa nova leva agente, pasta, hora e dias; a recusa aparece no formulário", async () => {
  const page = setup({ schedules: { ok: true, tasks: [] }, "schedule-save": { ok: false, error: "agent_missing" } });
  try {
    await showSchedulesModal(page.ctx);
    await click(buttonNamed(page.body, "+ Nova tarefa"));
    field(page.body, "Agente").value = "codex";
    field(page.body, "Projeto").value = "app";
    field(page.body, "Pedido ao agente").value = " Atualize as dependências ";
    field(page.body, "Hora").value = "07:30";
    const days = all(page.body).filter((e) => e.type === "checkbox");
    days[1].checked = true;
    await click(buttonNamed(page.body, "Salvar"));
    assert.deepEqual(page.sent.at(-1), ["schedule-save", {
      id: "", agentId: "codex", folder: "app", text: "Atualize as dependências", minute: 450, days: [1], approveAll: false,
    }]);
    assert.match(texts(page.body), /Este agente não está instalado/);
  } finally {
    page.restore();
  }
});

test("aprovar tudo numa tarefa pede confirmação", async () => {
  const page = setup({ schedules: { ok: true, tasks: [] } });
  try {
    await showSchedulesModal(page.ctx);
    await click(buttonNamed(page.body, "+ Nova tarefa"));
    const approve = all(page.body).filter((e) => e.type === "checkbox").at(-1);
    approve.checked = true;
    page.answer(false);
    approve.onchange();
    assert.equal(approve.checked, false);
    assert.match(page.asked[0], /alto risco/);
  } finally {
    page.restore();
  }
});

test("voltar a um ponto mostra o que muda antes, e o aviso não apaga o rascunho", async () => {
  const point = { time: 1000, tree: "a".repeat(40), label: "Refaça a tela" };
  const page = setup({
    points: { ok: true, points: [point] },
    "point-preview": { ok: true, now: "b".repeat(40), changed: ["a.kt"], restored: [], removed: ["novo.kt"] },
    "point-restore": { ok: true, suggest: "Voltei os arquivos." },
  });
  try {
    page.ctx.dom.messageInput.value = "rascunho";
    await showPointsModal(page.ctx, "app");
    await click(buttonNamed(page.body, "Refaça a tela"));
    assert.match(texts(page.body), /Voltam ao que eram: 1\n• a\.kt\nSão apagados: 1\n• novo\.kt/);
    assert.equal(page.sent.some(([action]) => action === "point-restore"), false);
    await click(buttonNamed(page.body, "Voltar os arquivos"));
    assert.deepEqual(page.sent.at(-1), ["point-restore", { folder: "app", time: 1000, tree: point.tree, now: "b".repeat(40) }]);
    assert.equal(page.ctx.dom.messageInput.value, "rascunho\n\nVoltei os arquivos.");
  } finally {
    page.restore();
  }
});

test("ponto igual ao de agora não abre confirmação, e a raiz não tem pontos", async () => {
  const page = setup({
    points: { ok: true, points: [{ time: 1, tree: "a", label: "oi" }] },
    "point-preview": { ok: true, now: "b", changed: [], restored: [], removed: [] },
  });
  try {
    await showPointsModal(page.ctx, "app");
    await click(buttonNamed(page.body, "oi"));
    assert.match(texts(page.body), /já estão como eram/);
    const before = page.sent.length;
    await showPointsModal(page.ctx, "");
    assert.equal(page.sent.length, before);
  } finally {
    page.restore();
  }
});

test("lista longa de caminhos é cortada", () => {
  const removed = Array.from({ length: 12 }, (_, i) => `f${i}`);
  const lines = pointSummary(pt, { changed: [], restored: [], removed }).split("\n");
  assert.equal(lines[0], "São apagados: 12");
  assert.equal(lines.length, 10);
  assert.equal(lines.at(-1), "…");
});

test("MCP e skills: lista, adiciona e explica a recusa", async () => {
  const page = setup({
    mcp: { ok: true, folder: "app", servers: [{ name: "github", target: "https://exemplo.dev/mcp", enabled: true, override: true, values: ["TOKEN"], missing: ["GITHUB_TOKEN"] }] },
    "mcp-add": { ok: false, error: "mcp_exists" },
    "mcp-reset": { ok: true },
    skills: { ok: true, skills: [{ name: "revisar", description: "Revisa", project: "", path: "/root/.claude/skills/revisar" }] },
    "skill-delete": { ok: true },
  });
  try {
    await showExtrasModal(page.ctx, "app");
    assert.deepEqual(page.sent.find(([action]) => action === "mcp"), ["mcp", { folder: "app" }]);
    const shown = texts(page.body);
    assert.match(shown, /Falta salvar a chave: GITHUB_TOKEN/);
    assert.match(shown, /Diferente do padrão geral/);
    assert.match(shown, /revisar/);
    field(page.body, "Nome").value = "github";
    await click(buttonNamed(page.body, "Adicionar servidor"));
    assert.match(texts(page.body), /Este nome já está em uso/);
    await click(buttonNamed(page.body, "Usar padrão geral neste projeto"));
    assert.deepEqual(page.sent.find(([action]) => action === "mcp-reset"), ["mcp-reset", { folder: "app" }]);
    const remove = all(page.body).filter((e) => e.tagName === "BUTTON" && e.textContent === "Apagar").at(-1);
    await click(remove);
    assert.deepEqual(page.sent.find(([action]) => action === "skill-delete"), ["skill-delete", { folder: "app", path: "/root/.claude/skills/revisar" }]);
  } finally {
    page.restore();
  }
});

test("descartar pergunta antes e diz quando o arquivo nunca teve commit", async () => {
  const page = setup({ discard: { ok: true } });
  try {
    page.answer(false);
    assert.equal(await discardChange(page.ctx, "app", { path: "novo.txt", code: "??" }), null);
    assert.match(page.asked[0], /nunca teve commit/);
    assert.equal(page.sent.length, 0);
    page.answer(true);
    assert.equal(await discardChange(page.ctx, "app", { path: "a.txt", code: " M" }), "Mudanças descartadas.");
    assert.deepEqual(page.sent, [["discard", { folder: "app", path: "a.txt", code: " M" }]]);
  } finally {
    page.restore();
  }
});

test("o PR só abre depois da confirmação, e o link precisa ser https", async () => {
  const page = setup({
    "review-prepare": { ok: true, branch: "melhoria", base: "main", title: "Melhoria", repository: "github.com/eu/app" },
    "review-create": { ok: true, url: "javascript:alert(1)" },
  });
  try {
    await showReviewModal(page.ctx, "app");
    assert.equal(page.sent.length, 1);
    await click(buttonNamed(page.body, "Enviar e abrir"));
    assert.deepEqual(page.sent.at(-1), ["review-create", { folder: "app", branch: "melhoria", base: "main", title: "Melhoria", body: "" }]);
    assert.match(texts(page.body), /Solicitação de revisão aberta/);
    assert.equal(all(page.body).some((e) => e.tagName === "A"), false);
  } finally {
    page.restore();
  }
});

test("todo erro vira uma frase, com a saída do git quando há", async () => {
  assert.equal(toolError(pt, { error: "inventado" }), "Não deu certo.");
  assert.equal(toolError(pt, { error: "review_pushed", output: "HTTP 422" }).split("\n\n")[1], "HTTP 422");
  assert.match(toolError(pt, { error: "https_required" }), /HTTPS/);
  const page = setup({});
  try {
    await showSchedulesModal(page.ctx);
    assert.match(texts(page.body), /O celular não respondeu/);
  } finally {
    page.restore();
  }
});
