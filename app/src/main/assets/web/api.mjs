// Camada de rede e SSE da Web UI, com dependências injetáveis para testes em Node.

export function createClient({
  fetchImpl = (...args) => globalThis.fetch(...args),
  EventSourceImpl = globalThis.EventSource,
  onUnauthorized = () => {},
  onState = () => {},
  onConnectionChange = () => {},
  onTermChunk = () => {},
  onTermClosed = () => {},
} = {}) {
  let csrfToken = "";

  function setCsrfToken(token) {
    csrfToken = typeof token === "string" ? token : "";
  }

  function withCsrf(method, headers) {
    if (!csrfToken || String(method || "GET").toUpperCase() !== "POST") return headers;
    return { ...(headers || {}), "X-Jangada-CSRF": csrfToken };
  }

  function syncCsrfFromResponse(res) {
    const hdr = res?.headers?.get?.("X-Jangada-CSRF");
    if (hdr) csrfToken = hdr;
  }

  async function refreshCsrfToken() {
    try {
      const res = await fetchImpl("/api/csrf", { credentials: "same-origin", cache: "no-store" });
      if (res.status === 401) {
        csrfToken = "";
        onUnauthorized();
        return "";
      }
      syncCsrfFromResponse(res);
      const data = await res.json().catch(() => ({}));
      if (data?.csrfToken) csrfToken = data.csrfToken;
      return csrfToken;
    } catch {
      return "";
    }
  }

  async function api(path, opts = {}, retriedCsrf = false) {
    const method = String(opts.method || "GET").toUpperCase();
    const isFormData = typeof FormData !== "undefined" && opts.body instanceof FormData;
    const baseHeaders = isFormData
      ? (opts.headers ? { ...opts.headers } : undefined)
      : { "Content-Type": "application/json", ...(opts.headers || {}) };
    const headers = withCsrf(method, baseHeaders);
    const fetchOpts = {
      credentials: "same-origin",
      ...opts,
    };
    if (headers !== undefined) {
      fetchOpts.headers = headers;
    } else {
      delete fetchOpts.headers;
    }
    const res = await fetchImpl(path, fetchOpts);
    syncCsrfFromResponse(res);
    if (res.status === 401) {
      csrfToken = "";
      onUnauthorized();
      throw new Error("unauthorized");
    }
    if (res.status === 403 && method === "POST" && !retriedCsrf && path !== "/api/auth" && path !== "/api/logout") {
      const errData = await (typeof res.clone === "function" ? res.clone() : res).json().catch(() => null);
      if (errData?.error === "invalid_csrf") {
        const refreshed = await refreshCsrfToken();
        if (refreshed) return api(path, opts, true);
      }
    }
    return res;
  }

  async function apiJson(path, opts = {}) {
    const res = await api(path, opts);
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data?.error || data?.message || `HTTP ${res.status}`);
    }
    return data;
  }

  async function uploadAttachment(file, defaultName = "attachment", retriedCsrf = false) {
    if (!file) return { ok: false, status: 400, error: "missing_file" };
    const isFormData = typeof FormData !== "undefined" && file instanceof FormData;
    if (isFormData) {
      try {
        const res = await api("/api/attachments", { method: "POST", body: file });
        const data = await res.json().catch(() => ({}));
        if (!res.ok || !data.ok) {
          return { ok: false, status: res.status, error: data.error || `erro ${res.status}`, data };
        }
        return { ok: true, status: res.status, data };
      } catch (err) {
        if (err && err.message === "unauthorized") {
          return { ok: false, status: 401, error: "unauthorized" };
        }
        return { ok: false, status: 0, error: "network_error" };
      }
    }

    const name = file.name || (file.type && file.type.startsWith("image/") ? "print.png" : defaultName);
    const qs = new URLSearchParams({ name });
    let res;
    try {
      res = await fetchImpl(`/api/attachments?${qs.toString()}`, {
        method: "POST",
        credentials: "same-origin",
        headers: withCsrf("POST", { "Content-Type": file.type || "application/octet-stream" }),
        body: file,
      });
    } catch {
      return { ok: false, status: 0, error: "network_error", name };
    }
    syncCsrfFromResponse(res);
    if (res.status === 401) {
      csrfToken = "";
      onUnauthorized();
      return { ok: false, status: 401, error: "unauthorized", name };
    }
    const data = await res.json().catch(() => ({}));
    if (res.status === 403 && !retriedCsrf && data.error === "invalid_csrf") {
      const refreshed = await refreshCsrfToken();
      if (refreshed) return uploadAttachment(file, defaultName, true);
    }
    if (!res.ok || !data.ok) {
      return { ok: false, status: res.status, error: data.error || `erro ${res.status}`, name, data };
    }
    return { ok: true, status: res.status, name, data };
  }

  async function authenticate(pin) {
    let res;
    try {
      res = await fetchImpl("/api/auth", {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ pin }),
      });
    } catch {
      return { ok: false, status: 0, error: "network_error" };
    }
    if (res.ok) {
      const data = await res.json().catch(() => ({}));
      if (data?.csrfToken) csrfToken = data.csrfToken;
      return { ok: true, status: res.status };
    }
    const data = await res.json().catch(() => ({}));
    if (res.status === 429) {
      return { ok: false, status: 429, error: data.error || "locked", retryAfter: data.retryAfter || 30 };
    }
    return { ok: false, status: res.status, error: data.error || "invalid_pin" };
  }

  async function logout() {
    try {
      await fetchImpl("/api/logout", {
        method: "POST",
        credentials: "same-origin",
        headers: withCsrf("POST", undefined),
      });
    } catch {
      // Sem rede o servidor não recebeu o pedido, mas a tela volta ao PIN e o token local sai de qualquer forma.
    } finally {
      csrfToken = "";
    }
  }

  function connectEvents({
    onState: onStateArg,
    onConnectionChange: onConnectionChangeArg,
  } = {}) {
    const stateCb = onStateArg || onState;
    const connCb = onConnectionChangeArg || onConnectionChange;
    let source;
    let timer;
    let recovery;

    async function refreshState(signal) {
      try {
        const res = await api("/api/state", { signal, cache: "no-store" });
        if (!res.ok) return;
        const snapshot = await res.json();
        if (!signal.aborted) stateCb(snapshot);
      } catch {
        // A conexão será refeita mesmo se a consulta falhar. Um 401 aciona onUnauthorized.
      }
    }

    function connect() {
      const es = new EventSourceImpl("/api/events");
      source = es;
      let receivedSnapshot = false;

      function recover() {
        if (source !== es) return;
        source = null;
        es.close();
        clearTimeout(timer);
        connCb(false);
        recovery = new AbortController();
        refreshState(recovery.signal);
        timer = setTimeout(() => {
          recovery.abort();
          recovery = null;
          connect();
        }, 3000);
      }

      function watchStream() {
        clearTimeout(timer);
        // O servidor envia ping a cada 15 s, inclusive quando não há mudanças.
        timer = setTimeout(recover, 35_000);
      }

      es.addEventListener("snapshot", (ev) => {
        if (source !== es) return;
        const snapshot = JSON.parse(ev.data);
        watchStream();
        if (!receivedSnapshot) connCb(true);
        receivedSnapshot = true;
        stateCb(snapshot);
      });
      es.addEventListener("ping", () => {
        if (source === es && receivedSnapshot) watchStream();
      });
      es.onerror = recover;
      watchStream();
    }

    connect();
    return {
      close() {
        clearTimeout(timer);
        source?.close();
        source = null;
        recovery?.abort();
      },
    };
  }

  function connectTerminalStream(handle, {
    onChunk: onChunkArg,
    onClosed: onClosedArg,
    isActive,
    staleMs = 45000,
  } = {}) {
    const chunkCb = onChunkArg || onTermChunk;
    const closedCb = onClosedArg || onTermClosed;
    const es = new EventSourceImpl(`/api/terminals/stream?handle=${encodeURIComponent(handle)}`);
    let timer = null;
    let closed = false;

    const pollScreen = () => {
      if (closed || (isActive && !isActive())) return;
      api(`/api/terminals/screen?handle=${encodeURIComponent(handle)}`)
        .then(async (r) => {
          if (r.status === 404) {
            closedCb();
            return null;
          }
          return r.ok ? r.json() : null;
        })
        .then((d) => {
          if (d && !closed) chunkCb(d);
        })
        .catch(() => {});
    };

    const watch = () => {
      clearTimeout(timer);
      if (closed || staleMs <= 0) return;
      timer = setTimeout(() => {
        pollScreen();
        watch();
      }, staleMs);
      if (timer && typeof timer.unref === "function") timer.unref();
    };

    es.addEventListener("screen", (ev) => {
      watch();
      chunkCb(JSON.parse(ev.data));
    });
    es.addEventListener("ping", () => watch());
    es.onerror = () => {
      watch();
      pollScreen();
    };
    const origClose = es.close.bind(es);
    es.close = () => {
      closed = true;
      clearTimeout(timer);
      origClose();
    };
    watch();
    return es;
  }

  return {
    api,
    apiJson,
    uploadAttachment,
    authenticate,
    logout,
    setCsrfToken,
    connectEvents,
    connectTerminalStream,
  };
}

/** A página veio por HTTPS (ou do próprio celular): só assim senha e chave de API não passam abertas pela rede. */
export function isPrivatePage(loc = globalThis.location) {
  return !loc || loc.protocol === "https:" || ["localhost", "127.0.0.1", "[::1]"].includes(loc.hostname);
}
