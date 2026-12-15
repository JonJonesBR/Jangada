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
