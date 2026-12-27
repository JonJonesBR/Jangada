// Adaptador PreToolUse do Antigravity (agy) para o chop e registrador em hooks.json.
// Reescreve comandos elegíveis de run_command preservando guardas do context-mode e saídas de máquina.

import { execFileSync, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const CHOP_BIN = process.env.JANGADA_CHOP_BIN || "/root/.local/bin/chop";
const HOOK_NAME = "jangada-chop";
const HOOK_COMMAND = "node /usr/local/lib/jangada/agy-chop-hook.mjs";
const FAILURE = /error|erro\b|fail|exception|fatal|panic|caused by|assertion/i;
const ALLOW_JSON = '{"decision":"allow"}\n';

const BLOCKED_CMDS_RE = /^(?:cat|tail|less|more|curl|wget|type|gc)(?:\.exe)?\b/i;
const ENV_ASSIGN_RE = /^(?:[A-Za-z_][A-Za-z0-9_]*=(?:"[^"]*"|'[^']*'|\S*)\s+)+/;
const GIT_LOG_RE = /^git\s+log\b/;
const GIT_LOG_LIMIT_RE = /(?:^|\s)(?:-n\s*\d+|-\d+|--max-count(?:=\d+|\s+\d+))(?:\s|$)/;
const GIT_STATUS_RE = /^git\s+status\b/;
const GIT_STATUS_MACHINE_RE = /(?:^|\s)(?:--porcelain(?:=\S+)?|-z)(?:\s|$)/;
const ADB_LOGCAT_RE = /^adb\s+logcat\b/;
const VITEST_RE = /^vitest\b/;
const JEST_RE = /^jest\b/;
const TEST_SKIP_FLAGS_RE = /(?:^|\s)(?:--watch(?:All)?|-w|--ui|--json|--outputFile(?:=\S+)?|--reporters?(?:=|\s+)(?:json|junit|tap))(?:\s|$)/;
const SHELL_SYNTAX_RE = /[;&|<>$`\n\r(){}]/;

// Até [max] bytes a saída passa inteira. Diff vai até 30 KB (o limite do próprio Claude Code), porque
// quem revisa precisa ver todos os arquivos; acima disso, o começo é maior e os arquivos são listados.
const LIMIT = { max: 8192, head: 2400 };
const DIFF_LIMIT = { max: 30000, head: 20000 };
const DIFF_FILE_RE = /^diff --git a\/.+ b\/(.+)$/;

function allow() {
  process.stdout.write(ALLOW_JSON);
  process.exit(0);
}

/** Detecta pipes, heredocs ou redirecionamentos de arquivo (exceto duplicações como 2>&1) fora de aspas. */
function hasUnsafeShellSyntax(cmd) {
  let inSingle = false;
  let inDouble = false;
  const n = cmd.length;
  for (let i = 0; i < n; i++) {
    const ch = cmd[i];
    if (inSingle) {
      if (ch === "'") inSingle = false;
      continue;
    }
    if (ch === "\\" && i + 1 < n) {
      i++;
      continue;
    }
    if (inDouble) {
      if (ch === '"') inDouble = false;
      continue;
    }
    if (ch === "'") {
      inSingle = true;
    } else if (ch === '"') {
      inDouble = true;
    } else if (ch === "\n") {
      return true;
    } else if (ch === "|") {
      if (i + 1 < n && cmd[i + 1] === "|") {
        i++;
        continue;
      }
      return true;
    } else if (ch === "<") {
      if (i + 1 < n && cmd[i + 1] === "<") return true;
      if (i + 1 < n && cmd[i + 1] === "&") {
        const next = cmd[i + 2];
        if (next && (/\d/.test(next) || next === "-")) {
          i += 2;
          continue;
        }
      }
      return true;
    } else if (ch === ">") {
      if (i + 1 < n && cmd[i + 1] === "&") {
        const next = cmd[i + 2];
        if (next && (/\d/.test(next) || next === "-")) {
          i += 2;
          continue;
        }
      }
      return true;
    }
  }
  return false;
}

/** Separa o comando em partes { seg, sep } preservando &&, || e ; fora de aspas. */
function splitLogicalParts(cmd) {
  const parts = [];
  let buf = "";
  let inSingle = false;
  let inDouble = false;
  const n = cmd.length;
  for (let i = 0; i < n; i++) {
    const ch = cmd[i];
    if (inSingle) {
      buf += ch;
      if (ch === "'") inSingle = false;
      continue;
    }
    if (ch === "\\" && i + 1 < n) {
      buf += ch + cmd[i + 1];
      i++;
      continue;
    }
    if (inDouble) {
      buf += ch;
      if (ch === '"') inDouble = false;
      continue;
    }
    if (ch === "'") {
      inSingle = true;
      buf += ch;
    } else if (ch === '"') {
      inDouble = true;
      buf += ch;
    } else if (cmd.startsWith("&&", i) || cmd.startsWith("||", i)) {
      parts.push({ seg: buf, sep: cmd.slice(i, i + 2) });
      buf = "";
      i++;
    } else if (ch === ";") {
      parts.push({ seg: buf, sep: ";" });
      buf = "";
    } else {
      buf += ch;
    }
  }
  parts.push({ seg: buf, sep: "" });
  return parts;
}

function shouldSkipCommand(cmd) {
  const stripped = cmd.trim();
  if (!stripped) return true;
  if (stripped.startsWith("chop ") || stripped.startsWith(`${CHOP_BIN} `)) return true;
  if (hasUnsafeShellSyntax(stripped)) return true;

  for (const { seg: rawSeg } of splitLogicalParts(stripped)) {
    let seg = rawSeg.trim();
    if (!seg) continue;
    seg = seg.replace(ENV_ASSIGN_RE, "").trim();
    if (seg.startsWith("chop ") || seg.startsWith(`${CHOP_BIN} `)) return true;
    if (BLOCKED_CMDS_RE.test(seg)) return true;
    if (GIT_LOG_RE.test(seg) && !GIT_LOG_LIMIT_RE.test(seg)) return true;
    if (GIT_STATUS_RE.test(seg) && GIT_STATUS_MACHINE_RE.test(seg)) return true;
  }
  return false;
}

function chopFiltersPath() {
  if (process.env.JANGADA_CHOP_FILTERS) return process.env.JANGADA_CHOP_FILTERS;
  const home = process.env.HOME || "/root";
  return path.join(home, ".config", "chop", "filters.yml");
}

function readCustomFilterKeys() {
  const file = chopFiltersPath();
  try {
    const st = fs.lstatSync(file);
    if (!st.isFile() || st.size > 65536) return new Set();
    const raw = fs.readFileSync(file, "utf8");
    const keys = new Set();
    let inFilters = false;
    let keyIndent = -1;
    for (const line of raw.split(/\r?\n/)) {
      if (/^\s*(?:#.*)?$/.test(line)) continue;
      if (/^filters\s*:\s*(?:#.*)?$/.test(line)) {
        inFilters = true;
        keyIndent = -1;
        continue;
      }
      if (inFilters && /^\S/.test(line)) {
        inFilters = false;
        continue;
      }
      if (!inFilters) continue;
      const indent = line.match(/^(\s+)/)?.[1].length ?? 0;
      if (keyIndent < 0) keyIndent = indent;
      if (indent !== keyIndent) continue;
      const m = line.match(/^\s+(?:"([^"]+)"|'([^']+)'|([^:\s#][^:]*?))\s*:\s*(?:#.*)?$/);
      if (m) keys.add((m[1] ?? m[2] ?? m[3]).trim());
    }
    return keys;
  } catch {
    return new Set();
  }
}

function matchesCustomFallback(rest, keys) {
  if (keys.has("adb logcat") && ADB_LOGCAT_RE.test(rest)) return true;
  if (keys.has("vitest") && VITEST_RE.test(rest) && !TEST_SKIP_FLAGS_RE.test(rest)) return true;
  if (keys.has("jest") && JEST_RE.test(rest) && !TEST_SKIP_FLAGS_RE.test(rest)) return true;
  return false;
}

function rewriteCustomFallback(cmd) {
  const keys = readCustomFilterKeys();
  if (keys.size === 0) return "";
  let changed = false;
  let out = "";
  for (const { seg, sep } of splitLogicalParts(cmd)) {
    const trimmed = seg.trim();
    const envMatch = trimmed.match(ENV_ASSIGN_RE);
    const prefix = envMatch ? envMatch[0] : "";
    const rest = trimmed.slice(prefix.length).trim();
    let nextSeg = seg;
    if (matchesCustomFallback(rest, keys)) {
      const lead = seg.match(/^\s*/)[0];
      const trail = seg.match(/\s*$/)[0];
      nextSeg = `${lead}${prefix}chop ${rest}${trail}`;
      changed = true;
    }
    out += nextSeg + sep;
  }
  return changed ? out : "";
}

function isRegularExecutable(filePath) {
  try {
    const st = fs.lstatSync(filePath);
    if (!st.isFile()) return false;
    fs.accessSync(filePath, fs.constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

function isRealDir(dirPath) {
  try {
    return fs.lstatSync(dirPath).isDirectory();
  } catch {
    return false;
  }
}

function expectedHookEntry() {
  return {
    PreToolUse: [
      {
        matcher: "run_command",
        hooks: [{ type: "command", command: HOOK_COMMAND, timeout: 10 }],
      },
    ],
  };
}

/** Registra jangada-chop em ~/.gemini/config/hooks.json sem seguir links e preservando escolhas do usuário. */
function registerHook() {
  const home = process.env.HOME || "/root";
  const geminiDir = path.join(home, ".gemini");
  const configDir = path.join(geminiDir, "config");
  const hooksFile = path.join(configDir, "hooks.json");

  if (!isRealDir(home) || !isRealDir(geminiDir) || !isRealDir(configDir)) {
    return;
  }

  let data = {};
  if (fs.existsSync(hooksFile)) {
    let st;
    try {
      st = fs.lstatSync(hooksFile);
    } catch {
      return;
    }
    if (!st.isFile()) return;
    let raw = "";
    try {
      raw = fs.readFileSync(hooksFile, "utf8");
    } catch {
      return;
    }
    if (raw.trim()) {
      try {
        const parsed = JSON.parse(raw);
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return;
        data = parsed;
      } catch {
        return;
      }
    }
  }

  const current = data[HOOK_NAME];
  if (current && typeof current === "object" && !Array.isArray(current) && current.enabled === false) {
    return;
  }

  const expected = expectedHookEntry();
  if (JSON.stringify(current) === JSON.stringify(expected)) {
    return;
  }

  data[HOOK_NAME] = expected;
  const tmpFile = path.join(configDir, `.jangada-hooks-${process.pid}.tmp`);
  try {
    fs.writeFileSync(tmpFile, JSON.stringify(data, null, 2) + "\n", { mode: 0o600 });
    fs.renameSync(tmpFile, hooksFile);
  } catch {
    try {
      fs.unlinkSync(tmpFile);
    } catch {
      // ignora limpeza se falhou
    }
  }
}

function runAdapter() {
  let payload;
  try {
    const raw = fs.readFileSync(0, "utf8");
    if (!raw) allow();
    payload = JSON.parse(raw);
  } catch {
    allow();
  }

  const toolCall = payload && typeof payload === "object" ? payload.toolCall : null;
  if (!toolCall || typeof toolCall !== "object" || toolCall.name !== "run_command") {
    allow();
  }

  const args = toolCall.args;
  if (!args || typeof args !== "object") allow();

  let argKey = null;
  let cmd = "";
  for (const candidate of ["CommandLine", "commandLine", "command"]) {
    const val = args[candidate];
    if (typeof val === "string" && val.trim()) {
      argKey = candidate;
      cmd = val;
      break;
    }
  }

  if (!argKey || shouldSkipCommand(cmd) || !isRegularExecutable(CHOP_BIN)) {
    allow();
  }

  let stdout = "";
  try {
    stdout = execFileSync(CHOP_BIN, ["hook"], {
      input: JSON.stringify({ tool_name: "Bash", tool_input: { command: cmd } }),
      encoding: "utf8",
      timeout: 3000,
      stdio: ["pipe", "pipe", "ignore"],
    });
  } catch {
    allow();
  }

  let rewritten = "";
  if (stdout && stdout.trim()) {
    try {
      const hookOut = JSON.parse(stdout);
      rewritten = hookOut?.hookSpecificOutput?.updatedInput?.command || "";
    } catch {
      allow();
    }
  }

  if (!rewritten || !rewritten.trim()) {
    rewritten = rewriteCustomFallback(cmd);
  }

  if (typeof rewritten === "string" && rewritten.trim() && rewritten !== cmd) {
    process.stdout.write(
      JSON.stringify({ decision: "allow", overwrite: { [argKey]: limited(rewritten, payload, "agy") } }) + "\n",
    );
    process.exit(0);
  }

  allow();
}

if (process.argv[2] === "--limit") {
  runLimited();
} else if (process.argv[2] === "--native") {
  nativeHook();
} else if (process.argv.includes("--register")) {
  registerHook();
} else {
  runAdapter();
}

// Consulta sem efeito: um comando só, sem opção que rode outro programa.
function isPlainQuery(command) {
  return /^chop (?:ls|cat|rg|grep|git (?:status|diff|show|log|grep)|gh run view)(?:\s|$)/.test(command) &&
    !SHELL_SYNTAX_RE.test(command) &&
    !/\s(?:--pre|--hostname-bin|--ext-diff|--textconv|--output|--open-files|-\w*O)/.test(command);
}

// Só envolve consultas simples. Nunca inserir o resumo em um fluxo consumido por outro comando.
function limited(command, payload, agent) {
  if (!/^chop (?:cat|rg|grep|git (?:diff|show|log|grep)|gh run view)(?:\s|$)/.test(command) ||
      SHELL_SYNTAX_RE.test(command) ||
      /--(?:json|format|pretty|raw|binary|null|output|numstat|name-|porcelain)|\s-\w*[zZ0]/.test(command)) {
    return command;
  }
  // Não criar cópias de arquivos de credenciais ou da própria saída recuperada.
  if (/jangada-context\/|(?:^|[\s/])(?:\.env(?:\.|$)|\.ssh\/|\.aws\/|\.netrc|id_rsa|id_ed25519)|credentials|secrets?|\.pem\b/i.test(command)) {
    return command;
  }
  const session = payload.session_id || payload.sessionId ||
    (agent === "codex" && process.env.CODEX_THREAD_ID) || process.env.JANGADA_CHAT;
  const runner = "node /usr/local/lib/jangada/agy-chop-hook.mjs --limit ";
  if (typeof session !== "string" || !session.trim()) {
    return command.startsWith("chop cat ") ? command : runner + command;
  }
  // Apenas o hash hexadecimal entra no shell, nunca o identificador recebido do agente.
  const scope = digest([agent, session, payload.agent_id, process.env.JANGADA_CHAT]);
  return runner + "--scope=" + scope + " " + command;
}

function nativeHook() {
  const input = fs.readFileSync(0);
  const args = ["hook", ...process.argv.slice(3)];
  const codex = args.includes("--codex");
  let raw;
  try {
    raw = execFileSync(CHOP_BIN, args, { input, encoding: "utf8", timeout: 10000 });
  } catch {
    return;
  }
  let output = raw;
  try {
    const payload = JSON.parse(input);
    if (!raw || !raw.trim()) {
      if (!codex && payload?.tool_name === "Bash" && typeof payload.tool_input?.command === "string") {
        const cmd = payload.tool_input.command;
        if (!shouldSkipCommand(cmd)) {
          const rewritten = rewriteCustomFallback(cmd);
          if (rewritten && rewritten !== cmd) {
            process.stdout.write(
              JSON.stringify({
                hookSpecificOutput: {
                  hookEventName: "PreToolUse",
                  updatedInput: { command: limited(rewritten, payload, "claude") },
                },
              }) + "\n",
            );
          }
        }
      }
      return;
    }
    const result = JSON.parse(raw);
    const update = result.hookSpecificOutput?.updatedInput;
    if (typeof update?.command === "string") {
      // O Codex só troca o comando com "allow", e a documentação não diz se isso dispensa a aprovação
      // da pessoa. Na dúvida, só consultas sem efeito são trocadas; o resto segue como o agente pediu.
      if (codex) {
        if (!isPlainQuery(update.command)) return;
        result.hookSpecificOutput.permissionDecision = "allow";
      }
      update.command = limited(update.command, payload, codex ? "codex" : "claude");
      output = JSON.stringify(result);
    }
  } catch {
    // Algumas versões do chop não retornam JSON.
  }
  process.stdout.write(output);
}

function cacheDir(name) {
  const base = process.env.TMPDIR || "/tmp";
  if (!/^\/[a-zA-Z0-9_./-]+$/.test(base)) return;
  const dir = path.join(base, name);
  fs.mkdirSync(dir, { mode: 0o700, recursive: true });
  const stat = fs.lstatSync(dir);
  if (!stat.isDirectory() || stat.uid !== process.getuid() || (stat.mode & 0o077)) return;
  return dir;
}

function openLog() {
  const dir = cacheDir("jangada-output");
  if (!dir) return;
  const logs = fs.readdirSync(dir).filter(name => /^\d+-\d+\.log$/.test(name)).sort();
  for (const [index, name] of logs.entries()) {
    if (logs.length - index <= 7 && Date.now() - Number(name.split("-")[0]) < 3600000) break;
    fs.rmSync(path.join(dir, name), { force: true });
  }
  const file = path.join(dir, Date.now() + "-" + process.pid + ".log");
  return { file, fd: fs.openSync(file, "wx", 0o600) };
}

function digest(parts) {
  return createHash("sha256").update(JSON.stringify(parts)).digest("hex").slice(0, 32);
}

// Uma faixa alterada com uma linha de contexto. Se a mudança for extensa, usar a saída habitual.
function changes(before, after) {
  if (before === after) return "Resultado idêntico ao anterior.";
  const old = before.split("\n"), now = after.split("\n");
  let start = 0, end = 0;
  while (start < old.length && start < now.length && old[start] === now[start]) start++;
  while (end < Math.min(old.length, now.length) - start &&
         old[old.length - end - 1] === now[now.length - end - 1]) end++;
  const removed = old.length - start - end, added = now.length - start - end;
  if (removed + added > 80) return;
  return [
    "@@ -" + (start + 1) + "," + removed + " +" + (start + 1) + "," + added + " @@",
    ...(start ? [" " + now[start - 1]] : []),
    ...old.slice(start, start + removed).map(line => "-" + line),
    ...now.slice(start, start + added).map(line => "+" + line),
    ...(end ? [" " + now[now.length - end]] : []),
  ].join("\n");
}

// Máximo de 24 versões privadas de até 64 KiB. O caminho de recuperação é imutável.
function summarize(key, data) {
  const dir = cacheDir("jangada-context");
  if (!dir) return;
  const entries = fs.readdirSync(dir).filter(name => /^[a-f0-9]{32}-\d+-\d+\.txt$/.test(name))
    .map(name => ({ name, time: Number(name.split("-")[1]) })).sort((a, b) => b.time - a.time);
  let previous;
  const now = Date.now();
  for (const [index, entry] of entries.entries()) {
    const file = path.join(dir, entry.name);
    if (index >= 23 || now - entry.time > 600000 || entry.time > now) fs.rmSync(file, { force: true });
    else if (!previous && entry.name.startsWith(key + "-")) previous = file;
  }
  if (!data || data.includes(0) || !Buffer.from(data.toString()).equals(data)) {
    for (const entry of entries) {
      if (entry.name.startsWith(key + "-")) fs.rmSync(path.join(dir, entry.name), { force: true });
    }
    return;
  }
  const current = path.join(dir, key + "-" + now + "-" + process.pid + ".txt");
  const temp = current + ".tmp";
  try {
    fs.writeFileSync(temp, data, { flag: "wx", mode: 0o600 });
    fs.renameSync(temp, current);
  } finally {
    fs.rmSync(temp, { force: true });
  }
  if (!previous || !fs.lstatSync(previous).isFile()) return;
  const delta = changes(fs.readFileSync(previous, "utf8"), data.toString());
  if (!delta) return;
  const summary = delta + "\n[Saída atual completa: /bin/cat " + current + "]";
  if (Buffer.byteLength(summary) >= Math.min(data.length / 2, 4096)) return;
  // Mesmo com status zero, não esconder diagnósticos emitidos por ferramentas de CI.
  if (data.toString().split("\n").some(line => FAILURE.test(line) && !delta.includes(line))) return;
  return summary;
}

function runLimited() {
  const scoped = /^--scope=[a-f0-9]{32}$/.test(process.argv[3]);
  const argv = process.argv.slice(scoped ? 4 : 3);
  const isDiff = argv[1] === "git" && /^(?:diff|show)$/.test(argv[2]);
  const { max, head: headSize } = isDiff ? DIFF_LIMIT : LIMIT;
  const files = [];
  const key = scoped && digest([process.argv[3], process.cwd(), argv]);
  const child = spawn(argv[0], argv.slice(1), { stdio: ["inherit", "pipe", "pipe"] });
  let size = 0, head = Buffer.alloc(0), tail = Buffer.alloc(0), errors = "";
  let hasStderr = false;
  let log, incomplete = false, saved = 0;
  const carry = new Map();
  const pending = [];
  function save(data) {
    if (!log || incomplete) return;
    try {
      const part = data.subarray(0, Math.max(0, 8388608 - saved));
      fs.writeFileSync(log.fd, part);
      saved += part.length;
      incomplete = part.length !== data.length;
    } catch {
      incomplete = true;
    }
  }
  function collect(data, stream) {
    if (stream === process.stderr) hasStderr = true;
    size += data.length;
    if (size <= max) {
      pending.push({ data, stream });
      return;
    }
    if (size - data.length <= max) {
      try { log = openLog(); } catch { /* cache indisponível */ }
      data = Buffer.concat([...pending.map(item => item.data), data]);
      head = data.subarray(0, headSize);
    }
    save(data);
    tail = Buffer.concat([tail, data]).subarray(-3200);
    if (isDiff || errors.length < 1600) {
      const lines = ((carry.get(stream) || "") + data.toString()).split("\n");
      carry.set(stream, lines.pop().slice(-512));
      for (const line of lines) {
        // Num diff, a palavra "error" costuma ser só parte do código: o útil é saber quais arquivos mudaram.
        if (isDiff) {
          const name = DIFF_FILE_RE.exec(line);
          if (name) files.push(name[1]);
          continue;
        }
        const match = line.search(FAILURE);
        if (match >= 0) {
          errors += line.slice(Math.max(0, match - 60)).slice(0, 320) + "\n";
          if (errors.length >= 1600) break;
        }
      }
    }
  }
  child.stdout.on("data", data => collect(data, process.stdout));
  child.stderr.on("data", data => collect(data, process.stderr));
  child.on("error", err => { console.error(err.message); process.exitCode = 127; });
  child.on("close", (code, signal) => {
    if (log) fs.closeSync(log.fd);
    let summary;
    if (key) {
      try {
        let data;
        if (code === 0 && !signal && !hasStderr && size >= 1024 && size <= 65536) {
          if (size <= max) data = Buffer.concat(pending.map(item => item.data));
          else if (log && !incomplete) data = fs.readFileSync(log.file);
        }
        summary = summarize(key, data);
      } catch { /* Falha de cache nunca deve ocultar o resultado. */ }
    }
    if (summary) {
      console.log(summary);
    } else if (size <= max) {
      for (const item of pending) item.stream.write(item.data);
    } else {
      if (isDiff) {
        errors = "Arquivos neste diff: " + files.join(", ");
        if (errors.length > 3000) errors = errors.slice(0, 3000) + "…";
      } else {
        for (const line of carry.values()) {
          if (FAILURE.test(line)) errors += line + "\n";
        }
        errors = errors.slice(0, 1600);
      }
      const hint = log ? "sed -n '30,60p' " + log.file + (incomplete ? " (parcial)" : "") : "sem cache";
      console.log(head.toString(), "\n[… " + size + " bytes no total. Ex.: " + hint + "]\n" +
        errors + "\n[…]\n" + tail.toString());
    }
    if (signal) process.kill(process.pid, signal);
    else if (!process.exitCode) process.exitCode = code;
  });
}
