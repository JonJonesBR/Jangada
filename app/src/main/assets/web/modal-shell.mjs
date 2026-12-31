// Base compartilhada pelos modais da Web UI (abertura, fechamento e aviso HTTPS).

export function openModal(ctx, title, renderFn) {
  const { modalTitle, modalBody, modalBackdrop } = ctx.dom;
  if (ctx.state) ctx.state.modalSeq = (ctx.state.modalSeq || 0) + 1;
  modalTitle.textContent = title;
  modalBody.innerHTML = "";
  renderFn(modalBody);
  modalBackdrop.classList.remove("hidden");
}

export function closeModal(ctx) {
  const { state, dom } = ctx;
  if (state) state.modalSeq = (state.modalSeq || 0) + 1;
  if (state.catalogTimer) {
    clearTimeout(state.catalogTimer);
    state.catalogTimer = null;
  }
  state.catalogHadRunning = false;
  dom.modalBackdrop.classList.add("hidden");
  dom.modalBody.replaceChildren();
}

export const httpsNeeded = (tr) => tr(
  "Para enviar senhas e chaves daqui, ative o HTTPS no celular: no Jangada, em Acesso pelo computador, toque em Ativar HTTPS (TLS). Sem ele, outra pessoa na mesma rede poderia ler.",
  "To send passwords and keys from here, turn on HTTPS on the phone: in Jangada, under Computer access, tap Enable HTTPS (TLS). Without it, someone else on the same network could read them.",
);
