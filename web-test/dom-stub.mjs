// Stub mínimo de DOM/browser para testar módulos ESM da Web UI em Node sem dependências externas.

export class FakeClassList {
  constructor() {
    this.set = new Set();
  }
  add(...names) {
    for (const n of names) if (n) this.set.add(n);
  }
  remove(...names) {
    for (const n of names) this.set.delete(n);
  }
  toggle(name, force) {
    if (force === undefined) {
      if (this.set.has(name)) { this.set.delete(name); return false; }
      this.set.add(name); return true;
    }
    if (force) this.set.add(name); else this.set.delete(name);
    return !!force;
  }
  contains(name) {
    return this.set.has(name);
  }
}

export class FakeElement {
  constructor(tag = "div") {
    this.tagName = tag.toUpperCase();
    this.children = [];
    // Tudo que já passou por aqui, mesmo o que saiu depois (um formulário enviado e removido).
    this.appended = [];
    this.classList = new FakeClassList();
    this.style = {};
    this.dataset = {};
    this.attributes = new Map();
    this._innerHTML = "";
    this.textContent = "";
    this.value = "";
    this.disabled = false;
    this.selected = false;
    this.className = "";
    this.scrollHeight = 200;
    this.scrollTop = 150;
    this.clientHeight = 100;
    this.focused = false;
    this.submitted = false;
    this.removed = false;
    this.listeners = new Map();
  }
  get innerHTML() {
    return this._innerHTML;
  }
  set innerHTML(val) {
    this._innerHTML = String(val);
    if (val === "") this.children = [];
  }
  appendChild(child) {
    return this.insertBefore(child, null);
  }
  insertBefore(child, next) {
    child.parentNode?.detach(child);
    this.appended.push(child);
    const at = next ? this.children.indexOf(next) : -1;
    this.children.splice(at < 0 ? this.children.length : at, 0, child);
    child.parentNode = this;
    return child;
  }
  detach(child) {
    this.children = this.children.filter((node) => node !== child);
  }
  replaceChildren(...nodes) {
    this.children = [];
    for (const node of nodes) this.appendChild(node);
  }
  remove() {
    this.parentNode?.detach(this);
    this.parentNode = null;
    this.removed = true;
  }
  setAttribute(k, v) {
    this.attributes.set(k, String(v));
  }
  getAttribute(k) {
    return this.attributes.get(k) ?? null;
  }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  focus() {
    this.focused = true;
  }
  scrollIntoView() {}
  submit() {
    this.submitted = true;
  }
  querySelector(selector) {
    if (!this._queried) this._queried = new Map();
    if (!this._queried.has(selector)) this._queried.set(selector, new FakeElement("div"));
    return this._queried.get(selector);
  }
  querySelectorAll() {
    return [];
  }
}

export function installDomStub() {
  const prevDocument = globalThis.document;
  const prevLocalStorage = globalThis.localStorage;
  const prevAlert = globalThis.alert;

  const body = new FakeElement("body");
  const alerts = [];
  const storage = new Map();

  globalThis.document = {
    body,
    createElement: (tag) => new FakeElement(tag),
  };
  globalThis.localStorage = {
    getItem: (k) => (storage.has(k) ? storage.get(k) : null),
    setItem: (k, v) => storage.set(k, String(v)),
    removeItem: (k) => storage.delete(k),
  };
  globalThis.alert = (msg) => alerts.push(String(msg));

  return {
    body,
    alerts,
    storage,
    restore() {
      globalThis.document = prevDocument;
      globalThis.localStorage = prevLocalStorage;
      globalThis.alert = prevAlert;
    },
  };
}
