// Lógica pura da Web UI: sem acesso a window, document, localStorage ou navigator.

import { escapeHtml } from "./markdown.mjs";

export const APP_COMMANDS = [
  { name: "new", pt: "Nova conversa", en: "New conversation", description: "Nova conversa" },
  { name: "clear", pt: "Limpar a conversa e começar uma nova", en: "Clear the conversation and start a new one", description: "Limpar a conversa e começar uma nova" },
  { name: "reset", pt: "Igual a /new", en: "Same as /new", description: "Igual a /new" },
  { name: "resume", pt: "Retomar uma conversa anterior", en: "Resume an earlier conversation", description: "Retomar uma conversa anterior" },
  { name: "compact", pt: "Resumir a conversa para liberar espaço", en: "Summarize the conversation to free up room", description: "Resumir a conversa para liberar espaço" },
];

export const APP_COMMAND_NAMES = APP_COMMANDS.map((c) => c.name);

export function renderDiff(diff) {
  const lines = String(diff).split("\n").map((line) => {
    const cls = line.startsWith("+") ? "diff-add" : line.startsWith("-") ? "diff-del" : line.startsWith("@@") ? "diff-hunk" : "";
    return `<div class="${cls}">${escapeHtml(line)}</div>`;
  });
  return `<div class="diff-box">${lines.join("")}</div>`;
}

export function formatDuration(sec) {
  if (sec < 60) return `${sec}s`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}m ${s}s`;
}

export function formatClock(ms, locale = "pt-BR") {
  return new Intl.DateTimeFormat(locale, { hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).format(new Date(ms));
}

export function formatBytes(bytes) {
  if (!bytes || bytes <= 0) return "0 B";
  const units = ["B", "KB", "MB", "GB"];
  let i = 0;
  let v = Number(bytes);
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v.toFixed(i >= 2 ? 1 : 0)} ${units[i]}`;
}

export function limitKindLabel(w, tr = (pt) => pt) {
  if (w.label) return w.label;
  if (w.kind === "FIVE_HOUR") return tr("5 horas", "5 hours");
  if (w.kind === "WEEKLY") return tr("Semanal", "Weekly");
  if (w.kind === "MONTHLY") return tr("Mensal", "Monthly");
  return tr("Limite", "Limit");
}

export function formatReset(ms, locale = "pt-BR", tr = (pt) => pt) {
  if (!ms) return "";
  const d = new Date(ms);
  return `${tr("Renova", "Resets")} ${d.toLocaleString(locale, { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" })}`;
}

// Rótulo das opções de dormir: 0 = nunca; múltiplos de 60 viram horas.
export function sleepLabel(raw, tr = (pt) => pt) {
  const minutes = Number(raw);
  if (!minutes) return tr("Nunca", "Never");
  return minutes % 60 === 0 ? `${minutes / 60} h` : `${minutes} min`;
}

export function arrangeVisibleItems(items, viewMode = "normal") {
  // Cutucada que o app mandou sozinho (item.auto) não é mensagem da pessoa: não aparece.
  const filtered = (items || []).filter((it) => !(it.type === "user" && it.auto));
  if (viewMode === "detailed") return filtered;
  if (viewMode === "normal") return filtered.filter((it) => it.type !== "thinking");
  const out = [];
  let toolRun = [];
  const flushTools = () => {
    if (toolRun.length > 1) {
      out.push({ type: "tool_group", tools: toolRun });
    } else if (toolRun.length === 1) {
      out.push(toolRun[0]);
    }
    toolRun = [];
  };
  for (const it of filtered) {
    if (it.type === "thinking") continue;
    if (it.type === "tool" && !it.hiddenByChild) {
      toolRun.push(it);
    } else {
      flushTools();
      out.push(it);
    }
  }
  flushTools();
  return out;
}

export function currentChat(snapshotOrChats, selectedKey) {
  const chats = Array.isArray(snapshotOrChats) ? snapshotOrChats : (snapshotOrChats?.chats || []);
  if (selectedKey) {
    const found = chats.find((c) => c.key === selectedKey);
    if (found) return found;
  }
  return chats[0] || null;
}

/** Comandos do app que este chat oferece (mesmas regras da tela do Android). */
export function appCommandsFor(chat, tr = (pt) => pt) {
  return APP_COMMANDS
    .filter((c) => {
      if (c.name === "resume") return !!chat?.supportsHistory;
      if (c.name === "compact") {
        return (chat?.commands || []).some((ac) => String(ac.name).replace(/^\//, "").toLowerCase() === "compact");
      }
      return true;
    })
    .map((c) => ({ name: c.name, description: tr(c.pt, c.en) }));
}

export function filterSlashCommands(chat, val, tr = (pt) => pt) {
  if (!chat || typeof val !== "string" || !val.startsWith("/") || val.includes("\n") || val.includes(" ")) {
    return [];
  }
  const q = val.slice(1).toLowerCase();
  // Primeiro os comandos do app; depois os do agente, sem repetir os nomes que o app atende.
  const appMatches = appCommandsFor(chat, tr)
    .filter((c) => c.name.toLowerCase().startsWith(q))
    .map((c) => ({ ...c, isApp: true }));
  const agentMatches = (chat.commands || [])
    .filter((c) => {
      const name = String(c.name).replace(/^\//, "");
      return name.toLowerCase().startsWith(q) && !APP_COMMAND_NAMES.includes(name.toLowerCase());
    })
    .map((c) => ({ ...c, isApp: false }));
  return [...appMatches, ...agentMatches].slice(0, 12);
}

/**
 * Aviso mais novo do celular que o painel ainda não dispensou (os anteriores a `seenAt`).
 * O painel os reexibe quando o serviço reiniciou ou o chat saiu da memória (ver ChatNotices).
 */
export function latestUnseenNotice(notices, seenAt = 0) {
  let best = null;
  for (const notice of notices || []) {
    const at = Number(notice?.at) || 0;
    if (at > seenAt && (!best || at > Number(best.at))) best = notice;
  }
  return best;
}

export function totalPendingPermissions(snapshotOrChats) {
  const chats = Array.isArray(snapshotOrChats) ? snapshotOrChats : (snapshotOrChats?.chats || []);
  return chats.reduce((acc, c) => acc + (c.pendingPermissions || 0), 0);
}

export function isContextWarning(cu) {
  return !!cu && (cu.percent >= 80 || cu.used >= 180000);
}

// A escala chega do celular como float (1.15 pode vir 1.1499999…): compara com tolerância.
export function scalesMatch(a, b) {
  return Math.abs(parseFloat(a) - Number(b)) < 0.001;
}
