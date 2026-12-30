// Fluxo de entrada da Web UI: link com #pin, carregamento do estado e mensagens de falha.

export function authErrorMessage(result, tr = (pt) => pt) {
  if (result.status === 429) {
    return tr(
      `Muitas tentativas. Aguarde ${result.retryAfter || 30}s.`,
      `Too many attempts. Wait ${result.retryAfter || 30}s.`,
    );
  }
  if (result.status === 0 || result.error === "network_error") {
    return tr(
      "Não foi possível falar com o celular. Confira a conexão e tente de novo.",
      "Could not reach the phone. Check the connection and try again.",
    );
  }
  if (result.status === 401) {
    return tr("PIN inválido. Confira o código no celular.", "Invalid PIN. Check the code on your phone.");
  }
  return tr("Não foi possível entrar. Tente de novo.", "Could not sign in. Try again.");
}

export function loadErrorMessage(tr = (pt) => pt) {
  return tr(
    "Não foi possível carregar o estado do celular. Confira a conexão e tente de novo.",
    "Could not load the state from the phone. Check the connection and try again.",
  );
}

/**
 * Bootstrap e login com a sessão do painel. O estado 401 abre a tela do PIN; falha de rede
 * ou HTTP abre a tela de erro com "Tentar de novo", sem pedir o PIN de novo.
 */
export function createSession({
  client,
  fetchImpl = (...args) => globalThis.fetch(...args),
  tr = (pt) => pt,
  location = globalThis.location,
  history = globalThis.history,
  localStorage = globalThis.localStorage,
  state,
  showAuth,
  showApp,
  showLoadError,
  onReady = () => {},
}) {
  async function bootstrap() {
    const params = new URLSearchParams(location.search);
    const hash = new URLSearchParams(location.hash.replace(/^#/, ""));
    const chatParam = params.get("chat");
    // O link compartilhado traz o PIN no fragmento (#pin=), que o servidor nunca vê: ele é trocado
    // por uma sessão aqui e some da barra de endereços antes de qualquer pedido.
    const linkPin = hash.get("pin");
    if (chatParam || linkPin) history.replaceState({}, "", "/");
    if (chatParam) {
      state.selectedKey = chatParam;
      localStorage.setItem("jangada_selected_key", state.selectedKey);
    }
    if (linkPin) {
      const result = await client.authenticate(linkPin.trim());
      if (!result.ok) {
        showAuth(authErrorMessage(result, tr));
        return;
      }
    }
    let res;
    try {
      res = await fetchImpl("/api/state", { credentials: "same-origin" });
    } catch {
      showLoadError(loadErrorMessage(tr));
      return;
    }
    if (res.status === 401) {
      showAuth();
      return;
    }
    if (!res.ok) {
      showLoadError(loadErrorMessage(tr));
      return;
    }
    let snapshot;
    try {
      snapshot = await res.json();
    } catch {
      showLoadError(loadErrorMessage(tr));
      return;
    }
    const csrf = res.headers?.get?.("X-Jangada-CSRF");
    if (csrf) client.setCsrfToken(csrf);
    state.snapshot = snapshot;
    state.lastSnapshotAt = Date.now();
    try {
      showApp();
      onReady();
    } catch {
      showLoadError(loadErrorMessage(tr));
    }
  }

  async function login(pin) {
    const result = await client.authenticate(pin);
    if (!result.ok) {
      showAuth(authErrorMessage(result, tr));
      return false;
    }
    await bootstrap();
    return true;
  }

  return { bootstrap, login };
}
