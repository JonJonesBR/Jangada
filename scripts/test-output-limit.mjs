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
