import test from "node:test";
import assert from "node:assert/strict";
import { readdirSync, readFileSync, existsSync } from "node:fs";
import path from "node:path";

const WEB_DIR = path.resolve(new URL("../app/src/main/assets/web", import.meta.url).pathname);
const ASSETS_DIR = path.resolve(WEB_DIR, "..");
const LAN_SERVER_KT = path.resolve(
  new URL("../app/src/main/java/io/github/jonjonesbr/jangada/lan/LanServer.kt", import.meta.url).pathname,
);

test("index.html carrega /app.js como ES module e imports relativos existem", () => {
  const html = readFileSync(path.join(WEB_DIR, "index.html"), "utf8");
  assert.match(html, /<script\s+type="module"\s+src="\/app\.js"\s*><\/script>/);

  const webFiles = readdirSync(WEB_DIR).filter((f) => f.endsWith(".js") || f.endsWith(".mjs"));
  assert.equal(webFiles.includes("app.js"), true);

  const importRe = /(?:import|export)\s+(?:[\s\S]*?\s+from\s+)?["'](\.[^"']+)["']/g;
  for (const file of webFiles) {
    const src = readFileSync(path.join(WEB_DIR, file), "utf8");
    for (const match of src.matchAll(importRe)) {
      const rel = match[1];
      const resolved = path.resolve(WEB_DIR, rel);
      assert.equal(existsSync(resolved), true, `Import ${rel} em ${file} não existe em assets/web/`);
    }
  }
});

test("todos os assets .js/.mjs/.css de assets/web/ estão na whitelist STATIC_ASSETS de LanServer.kt", () => {
  const kt = readFileSync(LAN_SERVER_KT, "utf8");
  const entryRe = /"(\/[^"]+)"\s+to\s+\("(web\/[^"]+)"\s+to\s+"([^"]+)"\)/g;
  const whitelist = new Map();
  for (const m of kt.matchAll(entryRe)) {
    whitelist.set(m[1], { assetPath: m[2], contentType: m[3] });
  }

  assert.equal(whitelist.size >= 8, true, "Esperava whitelist STATIC_ASSETS em LanServer.kt");

  const webAssets = readdirSync(WEB_DIR).filter((f) => /\.(js|mjs|css)$/.test(f));
  for (const file of webAssets) {
    const route = `/${file}`;
    const spec = whitelist.get(route);
    assert.ok(spec, `Arquivo ${file} em assets/web/ não está registrado em LanServer.STATIC_ASSETS`);
    assert.equal(spec.assetPath, `web/${file}`);
    if (file.endsWith(".css")) {
      assert.equal(spec.contentType, "text/css; charset=utf-8");
    } else {
      assert.equal(spec.contentType, "application/javascript; charset=utf-8");
    }
  }

  for (const [route, spec] of whitelist.entries()) {
    const fullPath = path.join(ASSETS_DIR, spec.assetPath);
    assert.equal(existsSync(fullPath), true, `Rota ${route} aponta para asset inexistente: ${spec.assetPath}`);
  }
});
