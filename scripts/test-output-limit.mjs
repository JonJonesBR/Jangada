import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import { fileURLToPath } from "node:url";

const script = fileURLToPath(new URL("../app/src/main/assets/linux/agy-chop-hook.mjs", import.meta.url));
const temp = fs.mkdtempSync("/tmp/test-output-");
process.on("exit", () => fs.rmSync(temp, { recursive: true, force: true }));
function run(code) {
  return spawnSync(process.execPath, [script, "--limit", process.execPath, "-e", code], { encoding: "utf8", env: { ...process.env, TMPDIR: temp } });
}
const short = run("process.stdout.write('ok'); console.error('aviso')");
assert.equal(short.stdout, "ok");
assert.equal(short.stderr, "aviso\n");
assert.equal(short.status, 0);

const full = "início\n" + "linha\n".repeat(3000) + "ERROR teste\n" + "x".repeat(12000) + "fim\n";
const result = run("process.stdout.write(" + JSON.stringify(full) + "); process.exitCode = 23");
assert.equal(result.status, 23, result.stderr);
assert.ok(result.stdout.length < 8192);
assert.match(result.stdout, /^início.*ERROR teste.*fim/s);
const file = temp + "/jangada-output/" + fs.readdirSync(temp + "/jangada-output")[0];
assert.ok(result.stdout.includes(file));
assert.equal(fs.statSync(file).mode & 0o777, 0o600);
assert.equal(fs.readFileSync(file, "utf8"), full);

const inputFile = temp + "/input";
function query(scope, content, options = {}) {
  fs.writeFileSync(inputFile, content);
  const args = scope ? ["--scope=" + scope.repeat(32)] : [];
  const command = 'process.stdout.write(require("fs").readFileSync(process.argv[1]));' +
    'if (process.env.WARN) console.error("aviso"); process.exitCode = Number(process.env.STATUS)';
  const response = spawnSync(process.execPath, [script, "--limit", ...args, process.execPath, "-e", command, inputFile], {
    encoding: "utf8", cwd: options.cwd || temp,
    env: { ...process.env, TMPDIR: temp, STATUS: String(options.status || 0), WARN: options.warn || "" },
  });
  assert.equal(response.status, options.status || 0, response.stderr);
  if (options.warn) assert.equal(response.stderr, "aviso\n");
  return response.stdout;
}
const original = "prefixo\n".repeat(200) + "antigo\n" + "final\n".repeat(200);
const changed = original.replace("antigo", "novo");
assert.equal(query("a", original), original);
const same = query("a", original);
assert.match(same, /idêntico/);
const snapshot = same.match(/\/bin\/cat (.+)\]/)[1];
assert.equal(fs.statSync(snapshot).mode & 0o777, 0o600);
assert.match(query("a", changed), /-antigo\n\+novo/);
assert.equal(fs.readFileSync(snapshot, "utf8"), original);
assert.equal(query("b", changed), changed);
assert.equal(query("a", changed, { cwd: "/tmp" }), changed);
assert.equal(query(null, changed), changed);
assert.equal(query("a", changed, { status: 2 }), changed);
assert.equal(query("a", changed), changed);
assert.equal(query("a", changed, { warn: "1" }), changed);
assert.equal(query("a", changed), changed);
assert.equal(query("a", "ok"), "ok");
assert.equal(query("a", changed), changed);
assert.match(query("a", full), /ERROR teste/);
assert.match(query("a", full), /ERROR teste/);
const large = original.repeat(5);
assert.match(query("b", large), /bytes no total/);
assert.match(query("b", large), /idêntico/);

// Diffs: até 30 KB passam inteiros, porque quem revisa precisa ver todos os arquivos.
const bin = temp + "/bin";
fs.mkdirSync(bin);
fs.writeFileSync(bin + "/chop", '#!/bin/sh\nexec cat "$SAIDA"\n', { mode: 0o755 });
function chop(args, content) {
  fs.writeFileSync(inputFile, content);
  const response = spawnSync(process.execPath, [script, "--limit", "chop", ...args], {
    encoding: "utf8", env: { ...process.env, TMPDIR: temp, SAIDA: inputFile, PATH: bin + ":" + process.env.PATH },
  });
  assert.equal(response.status, 0, response.stderr);
  return response.stdout;
}
const diffOf = (files, lines) => Array.from({ length: files }, (_, i) =>
  "diff --git a/src/f" + i + ".kt b/src/f" + i + ".kt\n@@ -1 +1 @@\n" + "+linha com error no texto\n".repeat(lines)).join("");
const medium = diffOf(17, 50);
assert.ok(medium.length > 20000 && medium.length < 30000);
assert.equal(chop(["git", "diff"], medium), medium);
assert.equal(chop(["git", "show", "HEAD"], medium), medium);
assert.ok(chop(["git", "log", "-5"], medium).length < 8192);
const huge = diffOf(40, 100);
const cut = chop(["git", "diff"], huge);
assert.ok(cut.length > 20000 && cut.length < 30000, String(cut.length));
assert.ok(cut.startsWith(huge.slice(0, 20000)));
for (let i = 0; i < 40; i++) assert.ok(cut.includes("src/f" + i + ".kt"), "falta o arquivo f" + i);
assert.match(cut, /sed -n '30,60p' \S+\.log/);

// Hook nativo: o Codex só aceita a troca do comando com permissionDecision "allow". Por isso ela
// vale apenas para consultas simples; o resto segue como o agente pediu, com a aprovação de sempre.
fs.writeFileSync(bin + "/chop-hook", "#!" + process.execPath + `
const input = JSON.parse(require("fs").readFileSync(0));
console.log(JSON.stringify({ hookSpecificOutput: { hookEventName: "PreToolUse", updatedInput: { command: "chop " + input.tool_input.command } } }));
`, { mode: 0o755 });
function hook(command, ...flags) {
  const response = spawnSync(process.execPath, [script, "--native", ...flags], {
    encoding: "utf8", env: { ...process.env, JANGADA_CHOP_BIN: bin + "/chop-hook" },
    input: JSON.stringify({ session_id: "s", hook_event_name: "PreToolUse", tool_name: "Bash", tool_input: { command } }),
  });
  assert.equal(response.status, 0, response.stderr);
  return response.stdout.trim() ? JSON.parse(response.stdout).hookSpecificOutput : null;
}
for (const command of ["git diff", "git status", "rg -n alvo src", "ls -la"]) {
  const out = hook(command, "--codex");
  assert.equal(out?.permissionDecision, "allow", command);
  assert.ok(out.updatedInput.command.endsWith("chop " + command), out.updatedInput.command);
}
for (const command of ["npm install", "git push", "git diff; rm -rf x", "ls $(rm x)", "rg --pre ./x alvo", "git diff --ext-diff", "git grep -O alvo", "git status\nrm x"]) {
  assert.equal(hook(command, "--codex"), null, command);
}
const claude = hook("npm install");
assert.equal(claude.updatedInput.command, "chop npm install");
assert.equal(claude.permissionDecision, undefined);

// Fallback de filtros customizados no hook nativo (Claude Code): reescreve só quando a chave está em filters.yml.
fs.writeFileSync(bin + "/chop-empty", "#!/bin/sh\ncat > /dev/null\n", { mode: 0o755 });
const filtersFile = temp + "/filters.yml";
fs.writeFileSync(filtersFile, 'filters:\n  "adb logcat":\n    tail: 80\n  "vitest":\n    tail: 120\n  "jest":\n    tail: 120\n');
function hookFallback(command, flags = [], filters = filtersFile) {
  const response = spawnSync(process.execPath, [script, "--native", ...flags], {
    encoding: "utf8",
    env: { ...process.env, JANGADA_CHOP_BIN: bin + "/chop-empty", JANGADA_CHOP_FILTERS: filters },
    input: JSON.stringify({ session_id: "s", hook_event_name: "PreToolUse", tool_name: "Bash", tool_input: { command } }),
  });
  assert.equal(response.status, 0, response.stderr);
  return response.stdout.trim() ? JSON.parse(response.stdout).hookSpecificOutput : null;
}
assert.equal(hookFallback("vitest run")?.updatedInput?.command, "chop vitest run");
assert.equal(hookFallback("jest --runInBand")?.updatedInput?.command, "chop jest --runInBand");
assert.equal(hookFallback("adb logcat -d")?.updatedInput?.command, "chop adb logcat -d");
assert.equal(hookFallback("vitest --watch"), null);
assert.equal(hookFallback("jest --json"), null);
assert.equal(hookFallback("jest --outputFile=out.json"), null);
assert.equal(hookFallback("vitest run", ["--codex"]), null);
const onlyLogcat = temp + "/filters-logcat.yml";
fs.writeFileSync(onlyLogcat, 'filters:\n  "adb logcat":\n    tail: 80\n');
assert.equal(hookFallback("vitest run", [], onlyLogcat), null);
assert.equal(hookFallback("adb logcat -d", [], onlyLogcat)?.updatedInput?.command, "chop adb logcat -d");
