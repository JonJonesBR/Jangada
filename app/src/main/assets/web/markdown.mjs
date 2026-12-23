// Markdown das respostas em HTML, sem dependências. Puro: não usa nada do navegador.

export function escapeHtml(str) {
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

const LIST_ITEM = /^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$/;
const TABLE_RULE = /^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$/;
let codeTokenCounter = 0;

export function renderMarkdown(raw, tr = (pt) => pt) {
  const text = String(raw || "");
  // Blocos e trechos de código saem do texto antes do resto: nada neles é Markdown.
  const codes = [];
  let token = `\u0000JANGADA_CB_${++codeTokenCounter}_`;
  while (text.includes(token)) {
    token = `\u0000JANGADA_CB_${++codeTokenCounter}_`;
  }
  const hold = (entry) => `${token}${codes.push(entry) - 1}\u0000`;
  // A linha de abertura aceita qualquer linguagem ("c++", "ts title=x"). Sem o fechamento (resposta
  // ainda chegando), o bloco vai até o fim.
  const withPlaceholders = text
    .replace(/^([ \t]*)(`{3,}|~{3,})([^\n`]*)\n([\s\S]*?)(?:^[ \t]*\2[`~]*[ \t]*$|(?![\s\S]))/gm, (_, indent, fence, info, code) => {
      const lang = info.trim().split(/\s+/)[0];
      const body = indent ? code.replace(new RegExp(`^[ \\t]{1,${indent.length}}`, "gm"), "") : code;
      // O recuo fica: é ele que mantém o bloco dentro do item da lista.
      return indent + hold({ block: true, lang, code: body });
    })
    .replace(/``([^\n]+?)``|`([^`\n]+)`/g, (_, double, single) => hold({ code: single ?? double.trim() }));

  const tokenSrc = token.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const blockLine = new RegExp(`^\\s*${tokenSrc}(\\d+)\u0000\\s*$`);
  const isCodeBlock = (line) => !!codes[line.match(blockLine)?.[1]]?.block;
  const html = renderBlocks(escapeHtml(withPlaceholders).split("\n"), isCodeBlock);

  return html.replace(new RegExp(`${tokenSrc}(\\d+)\u0000`, "g"), (_, idxStr) => {
    const entry = codes[Number(idxStr)];
    if (!entry) return _;
    const safeCode = escapeHtml(entry.code);
    if (!entry.block) return `<code>${safeCode}</code>`;
    const safeLang = escapeHtml(entry.lang || tr("código", "code"));
    return `<div class="code-wrap"><div class="code-bar"><span>${safeLang}</span><button type="button" class="btn ghost tiny copy-code-btn">${tr("Copiar", "Copy")}</button></div><pre><code>${safeCode}</code></pre></div>`;
  });
}

/** Negrito, itálico, riscado e links de um texto já com o HTML escapado. */
function inline(text) {
  return text
    .replace(/\*\*(\S(?:[^\n]*?\S)?)\*\*/g, "<strong>$1</strong>")
    .replace(/\*([^\s*](?:[^*\n]*[^\s*])?)\*/g, "<em>$1</em>")
    .replace(/~~(\S(?:[^\n]*?\S)?)~~/g, "<del>$1</del>")
    .replace(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g, '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>')
    .replace(/\[([^\]]+)\]\(file:\/\/[^\s)]+\)/gi, "$1");
}

function renderBlocks(lines, isCodeBlock) {
  const out = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    const heading = line.match(/^(#{1,6}) (.+)$/);
    if (line.trim() === "") {
      out.push("");
      i++;
    } else if (heading) {
      const level = heading[1].length;
      out.push(`<h${level}>${inline(heading[2])}</h${level}>`);
      i++;
    } else if (/^\s{0,3}([-*_])(\s*\1){2,}\s*$/.test(line)) {
      out.push("<hr>");
      i++;
    } else if (LIST_ITEM.test(line)) {
      const end = listEnd(lines, i);
      out.push(renderList(lines.slice(i, end), isCodeBlock));
      i = end;
    } else if (/^\s{0,3}&gt;/.test(line)) {
      const quoted = [];
      while (i < lines.length && /^\s{0,3}&gt;/.test(lines[i])) quoted.push(lines[i++].replace(/^\s{0,3}&gt;\s?/, ""));
      out.push(`<blockquote>${renderBlocks(quoted, isCodeBlock)}</blockquote>`);
    } else if (line.includes("|") && TABLE_RULE.test(lines[i + 1] || "") && (lines[i + 1] || "").includes("-") && cells(line).length === cells(lines[i + 1]).length) {
      const rows = [];
      const aligns = cells(lines[i + 1]);
      const head = cells(line);
      i += 2;
      while (i < lines.length && lines[i].includes("|") && lines[i].trim() !== "") rows.push(cells(lines[i++]));
      out.push(renderTable(head, aligns, rows));
    } else {
      out.push(isCodeBlock(line) ? line : `<p>${inline(line)}</p>`);
      i++;
    }
  }
  return out.join("\n");
}

const indentOf = (line) => line.match(/^\s*/)[0].replace(/\t/g, "    ").length;

/** Até onde vai a lista que começa em [start]: itens, linhas recuadas e linhas em branco entre eles. */
function listEnd(lines, start) {
  let end = start + 1;
  for (let i = start + 1; i < lines.length; i++) {
    if (lines[i].trim() === "") continue;
    if (!LIST_ITEM.test(lines[i]) && indentOf(lines[i]) < 2) break;
    end = i + 1;
  }
  return end;
}

/** Uma lista e as que estão dentro dela. Lista numerada começa no número escrito. */
function renderList(lines, isCodeBlock) {
  const base = indentOf(lines[0]);
  const items = [];
  for (const line of lines) {
    const match = line.match(LIST_ITEM);
    // Recuo de até um espaço ainda é o mesmo nível.
    if (match && indentOf(line) <= base + 1) items.push({ marker: match[2], text: match[3], inner: [] });
    else items.at(-1).inner.push(line);
  }
  const groups = [];
  for (const item of items) {
    const tag = /\d/.test(item.marker) ? "ol" : "ul";
    if (groups.at(-1)?.tag !== tag) groups.push({ tag, start: parseInt(item.marker, 10), items: [] });
    groups.at(-1).items.push(item);
  }
  return groups.map(({ tag, start, items: own }) => {
    const open = tag === "ol" && start !== 1 ? `<ol start="${start}">` : `<${tag}>`;
    const rows = own.map(({ text, inner }) => {
      const task = text.match(/^\[([ xX])\]\s+(.*)$/);
      const label = task ? `${task[1] === " " ? "☐" : "☑"} ${inline(task[2])}` : inline(text);
      while (inner.length > 0 && inner.at(-1).trim() === "") inner.pop();
      return `<li>${label}${inner.length > 0 ? `\n${renderBlocks(dedent(inner), isCodeBlock)}` : ""}</li>`;
    });
    return [open, ...rows, `</${tag}>`].join("\n");
  }).join("\n");
}

function dedent(lines) {
  const smallest = Math.min(...lines.filter((line) => line.trim() !== "").map(indentOf));
  return lines.map((line) => line.replace(/^\s*/, (spaces) => " ".repeat(Math.max(0, indentOf(spaces) - smallest))));
}

/** Células de uma linha de tabela; "\|" é uma barra dentro da célula. */
function cells(line) {
  const parts = line.trim().replace(/^\|/, "").replace(/\\\|/g, "\u0001").replace(/\|$/, "").split("|");
  return parts.map((cell) => cell.replace(/\u0001/g, "|").trim());
}

function renderTable(head, aligns, rows) {
  const classOf = (i) => {
    const rule = aligns[i] || "";
    if (/:$/.test(rule)) return /^:/.test(rule) ? ' class="al-center"' : ' class="al-right"';
    return "";
  };
  const row = (tag, values) => `<tr>${head.map((_, i) => `<${tag}${classOf(i)}>${inline(values[i] ?? "")}</${tag}>`).join("")}</tr>`;
  const body = rows.map((values) => row("td", values)).join("");
  return `<div class="table-wrap"><table><thead>${row("th", head)}</thead><tbody>${body}</tbody></table></div>`;
}
