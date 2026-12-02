import test from "node:test";
import assert from "node:assert/strict";
import { applyStaticI18n, createI18n, detectLocale } from "../app/src/main/assets/web/i18n.mjs";

test("detectLocale reconhece pt-BR, en e fallback padrão", () => {
  assert.deepEqual(detectLocale("pt-BR"), { isEn: false, locale: "pt-BR", htmlLang: "pt-BR" });
  assert.deepEqual(detectLocale("pt"), { isEn: false, locale: "pt-BR", htmlLang: "pt-BR" });
  assert.deepEqual(detectLocale("en-US"), { isEn: true, locale: "en-US", htmlLang: "en" });
  assert.deepEqual(detectLocale("es-ES"), { isEn: true, locale: "en-US", htmlLang: "en" });
  assert.deepEqual(detectLocale(undefined), { isEn: false, locale: "pt-BR", htmlLang: "pt-BR" });
  assert.deepEqual(detectLocale(""), { isEn: false, locale: "pt-BR", htmlLang: "pt-BR" });
});

test("createI18n traduz corretamente entre PT e EN", () => {
  const pt = createI18n("pt-BR");
  assert.equal(pt.isEn, false);
  assert.equal(pt.locale, "pt-BR");
  assert.equal(pt.tr("Enviar", "Send"), "Enviar");

  const en = createI18n("en-GB");
  assert.equal(en.isEn, true);
  assert.equal(en.locale, "en-US");
  assert.equal(en.tr("Enviar", "Send"), "Send");
});

test("applyStaticI18n atualiza textContent, placeholder, title, aria-label e lang", () => {
  const textEl = { dataset: { i18n: "send" }, textContent: "Enviar" };
  const placeholderEl = { dataset: { i18nPlaceholder: "commit_msg_placeholder" }, placeholder: "" };
  const titleEl = { dataset: { i18nTitle: "attach_title" }, title: "" };
  const ariaAttrs = {};
  const ariaEl = {
    dataset: { i18nAriaLabel: "logout" },
    setAttribute(k, v) { ariaAttrs[k] = v; },
  };

  const selectors = {
    "[data-i18n]": [textEl],
    "[data-i18n-placeholder]": [placeholderEl],
    "[data-i18n-title]": [titleEl],
    "[data-i18n-aria-label]": [ariaEl],
  };

  const mockRoot = {
    documentElement: { lang: "pt-BR" },
    querySelectorAll(sel) {
      return selectors[sel] || [];
    },
  };

  const { tr, htmlLang } = createI18n("en-US");
  applyStaticI18n(mockRoot, tr, htmlLang);

  assert.equal(mockRoot.documentElement.lang, "en");
  assert.equal(textEl.textContent, "Send");
  assert.equal(placeholderEl.placeholder, "Commit message…");
  assert.equal(titleEl.title, "Attach file or image");
  assert.equal(ariaAttrs["aria-label"], "Sign out");
});
