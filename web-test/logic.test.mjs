import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  APP_COMMANDS,
  APP_COMMAND_NAMES,
  appCommandsFor,
  arrangeVisibleItems,
  currentChat,
  escapeHtml,
  filterSlashCommands,
  formatBytes,
  formatClock,
  formatDuration,
  formatReset,
  isContextWarning,
  latestUnseenNotice,
  limitKindLabel,
  renderDiff,
  renderMarkdown,
  scalesMatch,
  sleepLabel,
  totalPendingPermissions,
} from "../app/src/main/assets/web/logic.mjs";

test("logic.mjs não referencia globais do navegador", () => {
  const src = readFileSync(new URL("../app/src/main/assets/web/logic.mjs", import.meta.url), "utf8")
    .replace(/\/\/.*$/gm, "")
    .replace(/\/\*[\s\S]*?\*\//g, "");
  for (const forbidden of ["window", "document", "localStorage", "navigator"]) {
    assert.equal(new RegExp(`\\b${forbidden}\\b`).test(src), false, `Não esperava ${forbidden} em logic.mjs`);
  }
});

test("escapeHtml escapa caracteres perigosos", () => {
  assert.equal(
    escapeHtml(`<script>alert("xss" & '1')</script>`),
    "&lt;script&gt;alert(&quot;xss&quot; &amp; &#39;1&#39;)&lt;/script&gt;",
  );
});

test("renderMarkdown preserva múltiplos blocos de código, links e escapa XSS", () => {
  const md = [
    "# Título",
    "## Subtítulo",
    "### Seção",
    "",
    "Texto **negrito**, *itálico*, `inline` e <img src=x onerror=alert(1)>.",
    "",
    "- item 1",
    "* item 2",
    "",
    "[site](https://example.com) e [local](file:///tmp/a.txt)",
    "",
    "```js",
    "const a = 1 < 2;",
    "```",
    "",
    "```python",
    "print('ok')",
    "```",
  ].join("\n");

  const html = renderMarkdown(md, (pt) => pt);
  assert.match(html, /<h1>Título<\/h1>/);
  assert.match(html, /<h2>Subtítulo<\/h2>/);
  assert.match(html, /<h3>Seção<\/h3>/);
  assert.match(html, /<strong>negrito<\/strong>/);
  assert.match(html, /<em>itálico<\/em>/);
  assert.match(html, /<code>inline<\/code>/);
  assert.match(html, /<ul>\n<li>item 1<\/li>\n<li>item 2<\/li>\n<\/ul>/);
  assert.match(html, /<a href="https:\/\/example\.com" target="_blank" rel="noopener noreferrer">site<\/a>/);
  assert.equal(html.includes("file://"), false);
  assert.equal(html.includes("local"), true);
  assert.equal(html.includes("<img"), false);
  assert.match(html, /&lt;img src=x onerror=alert\(1\)&gt;/);
  assert.match(html, /<span>js<\/span>[\s\S]*const a = 1 &lt; 2;/);
  assert.match(html, /<span>python<\/span>[\s\S]*print\(&#39;ok&#39;\)/);
  assert.equal(html.includes("JANGADA_CB_"), false);
});

test("renderMarkdown não mexe no que está dentro do código", () => {
  assert.equal(renderMarkdown("use `a*b*c` e `**x**`"), "<p>use <code>a*b*c</code> e <code>**x**</code></p>");
  assert.equal(renderMarkdown("`[a](https://x.y)`"), "<p><code>[a](https://x.y)</code></p>");
  assert.equal(renderMarkdown("`` com ` crase ``"), "<p><code>com ` crase</code></p>");
  assert.equal(renderMarkdown("**`npm test`** ok"), "<p><strong><code>npm test</code></strong> ok</p>");
  const block = renderMarkdown("```js\n# não é título\nconst x = `a*b*c`;\n- não é lista\n```");
  assert.match(block, /<code># não é título\nconst x = `a\*b\*c`;\n- não é lista\n<\/code>/);
  assert.equal(block.includes("<h1>"), false);
});

test("renderMarkdown reconhece qualquer linguagem e não engole o bloco seguinte", () => {
  const html = renderMarkdown("```c++\nint a;\n```\n\nTexto\n\n```ts title=\"x.ts\"\nlet b;\n```\n\n~~~\nc\n~~~", (pt) => pt);
  assert.deepEqual([...html.matchAll(/<span>(.*?)<\/span>/g)].map((m) => m[1]), ["c++", "ts", "código"]);
  assert.deepEqual([...html.matchAll(/<pre><code>([\s\S]*?)<\/code>/g)].map((m) => m[1]), ["int a;\n", "let b;\n", "c\n"]);
  assert.match(html, /<p>Texto<\/p>/);
  assert.equal(html.includes("<p><div"), false);
});

test("renderMarkdown mostra como código o bloco que ainda está chegando e o recuado", () => {
  const live = renderMarkdown("Veja:\n```sh\nls *.kt *.xml", (pt) => pt);
  assert.match(live, /<pre><code>ls \*\.kt \*\.xml<\/code>/);
  const nested = renderMarkdown("- passo\n  ```sh\n  cd app\n    ls\n  ```\n- outro", (pt) => pt);
  assert.match(nested, /<pre><code>cd app\n  ls\n<\/code>/);
  assert.match(nested, /<li>outro<\/li>/);
  // Quatro crases guardam um bloco de três dentro.
  assert.match(renderMarkdown("````md\n```js\na\n```\n````"), /<code>```js\na\n```\n<\/code>/);
});

test("renderDiff aplica classes de adição, remoção e hunk com escape", () => {
  const html = renderDiff("@@ -1,2 +1,2 @@\n-old <tag>\n+new <tag>\n ctx");
  assert.match(html, /class="diff-hunk">@@ -1,2 \+1,2 @@/);
  assert.match(html, /class="diff-del">-old &lt;tag&gt;/);
  assert.match(html, /class="diff-add">\+new &lt;tag&gt;/);
  assert.match(html, /class=""> ctx/);
});

test("arrangeVisibleItems filtra auto-user, thinking e agrupa tools no modo summary", () => {
  const items = [
    { type: "user", text: "auto", auto: true },
    { type: "user", text: "oi" },
    { type: "thinking", text: "pensando" },
    { type: "tool", name: "read", state: "OK" },
    { type: "tool", name: "grep", state: "OK" },
    { type: "assistant", text: "pronto" },
    { type: "tool", name: "bash", state: "OK" },
    { type: "tool", name: "hidden", state: "OK", hiddenByChild: true },
  ];

  const detailed = arrangeVisibleItems(items, "detailed");
  assert.equal(detailed.length, 7);
  assert.equal(detailed.some((it) => it.auto), false);
  assert.equal(detailed.some((it) => it.type === "thinking"), true);

  const normal = arrangeVisibleItems(items, "normal");
  assert.equal(normal.length, 6);
  assert.equal(normal.some((it) => it.type === "thinking"), false);

  const summary = arrangeVisibleItems(items, "summary");
  assert.equal(summary.length, 5);
  assert.equal(summary[0].type, "user");
  assert.equal(summary[1].type, "tool_group");
  assert.equal(summary[1].tools.length, 2);
  assert.equal(summary[2].type, "assistant");
  assert.equal(summary[3].type, "tool");
  assert.equal(summary[3].name, "bash");
  assert.equal(summary[4].type, "tool");
  assert.equal(summary[4].hiddenByChild, true);
});

test("latestUnseenNotice escolhe o mais novo acima da hora dispensada", () => {
  const notices = [
    { at: 1000, text: "antigo" },
    { at: 3000, text: "novo" },
    { at: 2000, text: "meio" },
  ];
  assert.equal(latestUnseenNotice(notices, 0).text, "novo");
  assert.equal(latestUnseenNotice(notices, 2500).text, "novo");
  assert.equal(latestUnseenNotice(notices, 3000), null);
  assert.equal(latestUnseenNotice(notices, 4000), null);
  assert.equal(latestUnseenNotice(null, 0), null);
  assert.equal(latestUnseenNotice([{ at: 0, text: "sem hora" }], 0), null);
});

test("appCommandsFor e filterSlashCommands respeitam suporte, prioridade, deduplicação e limite", () => {
  assert.equal(APP_COMMANDS.length, 5);
  assert.deepEqual(APP_COMMAND_NAMES, ["new", "clear", "reset", "resume", "compact"]);

  const basicChat = { supportsHistory: false, commands: [] };
  assert.deepEqual(appCommandsFor(basicChat).map((c) => c.name), ["new", "clear", "reset"]);

  const fullChat = {
    supportsHistory: true,
    commands: [
      { name: "/compact", description: "agent compact" },
      { name: "new", description: "agent new duplicate" },
      ...Array.from({ length: 15 }, (_, i) => ({ name: `cmd${i}`, description: `d${i}` })),
    ],
  };
  assert.deepEqual(appCommandsFor(fullChat).map((c) => c.name), ["new", "clear", "reset", "resume", "compact"]);

  const all = filterSlashCommands(fullChat, "/");
  assert.equal(all.length, 12);
  assert.equal(all[0].name, "new");
  assert.equal(all[0].isApp, true);
  assert.equal(all.filter((c) => c.name === "new").length, 1);
  assert.equal(all[4].name, "compact");
  assert.equal(all[4].isApp, true);
  assert.equal(all[5].isApp, false);

  assert.deepEqual(filterSlashCommands(fullChat, "/new arg"), []);
  assert.deepEqual(filterSlashCommands(fullChat, "/new\n"), []);
  assert.deepEqual(filterSlashCommands(fullChat, "new"), []);
  assert.deepEqual(filterSlashCommands(null, "/"), []);
});

test("currentChat e helpers de formatação/limites", () => {
  const snap = {
    chats: [
      { key: "a", pendingPermissions: 1 },
      { key: "b", pendingPermissions: 2 },
    ],
  };
  assert.equal(currentChat(snap, "b").key, "b");
  assert.equal(currentChat(snap, "inexistente").key, "a");
  assert.equal(currentChat({ chats: [] }, "a"), null);
  assert.equal(totalPendingPermissions(snap), 3);

  assert.equal(formatDuration(45), "45s");
  assert.equal(formatDuration(125), "2m 5s");
  const localNoon = new Date(2026, 11, 14, 12, 34);
  assert.equal(formatClock(localNoon.getTime(), "pt-BR"), "12:34");
  assert.equal(formatClock(localNoon.getTime(), "en-US"), "12:34");

  assert.equal(formatBytes(0), "0 B");
  assert.equal(formatBytes(512), "512 B");
  assert.equal(formatBytes(2048), "2 KB");
  assert.equal(formatBytes(1572864), "1.5 MB");

  assert.equal(limitKindLabel({ label: "Custom" }), "Custom");
  assert.equal(limitKindLabel({ kind: "FIVE_HOUR" }, (pt, en) => en), "5 hours");
  assert.equal(limitKindLabel({ kind: "WEEKLY" }, (pt) => pt), "Semanal");
  assert.equal(limitKindLabel({ kind: "MONTHLY" }, (pt, en) => en), "Monthly");
  assert.equal(limitKindLabel({ kind: "OTHER" }, (pt) => pt), "Limite");

  assert.equal(formatReset(0), "");
  assert.match(formatReset(1700000000000, "pt-BR", (pt) => pt), /^Renova /);

  assert.equal(sleepLabel(0, (pt, en) => en), "Never");
  assert.equal(sleepLabel(15), "15 min");
  assert.equal(sleepLabel(120), "2 h");

  assert.equal(isContextWarning(null), false);
  assert.equal(isContextWarning({ percent: 79, used: 1000 }), false);
  assert.equal(isContextWarning({ percent: 80, used: 1000 }), true);
  assert.equal(isContextWarning({ percent: 50, used: 180000 }), true);

  assert.equal(scalesMatch("1.15", 1.1499999), true);
  assert.equal(scalesMatch("1.3", 1.15), false);
});
