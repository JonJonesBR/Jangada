// Tradução estática e detecção de idioma da Web UI (PT-BR e EN-US).

export function detectLocale(lang) {
  const raw = lang == null || String(lang).trim() === "" ? "pt-BR" : String(lang);
  const isEn = !/^pt\b/i.test(raw);
  return {
    isEn,
    locale: isEn ? "en-US" : "pt-BR",
    htmlLang: isEn ? "en" : "pt-BR",
  };
}

export function createI18n(lang = typeof navigator !== "undefined" ? navigator.language : "pt-BR") {
  const { isEn, locale, htmlLang } = detectLocale(lang);
  const tr = (pt, en) => (isEn ? en : pt);
  return { isEn, locale, htmlLang, tr };
}

export const STATIC_I18N = {
  auth_subtitle: ["Seus agentes de IA, no computador", "Your AI agents, on your computer"],
  auth_prompt: ["Digite o PIN de 6 dígitos exibido no celular para conectar pela rede local.", "Enter the 6-digit PIN shown on your phone to connect over the local network."],
  auth_insecure: ["A conexão não é criptografada. Use só numa rede em que você confia.", "The connection is not encrypted. Use only on a network you trust."],
  auth_connect: ["Conectar", "Connect"],
  try_again: ["Tentar de novo", "Try again"],
  connected: ["Conectado", "Connected"],
  logout: ["Sair", "Sign out"],
  nav_agents: ["Agentes", "Agents"],
  nav_projects: ["Projetos", "Projects"],
  nav_system: ["Sistema", "System"],
  nav_settings: ["Configurações", "Settings"],
  nav_stored_attachments: ["Anexos armazenados", "Stored attachments"],
  nav_schedules: ["Agendadas", "Scheduled"],
  nav_schedules_title: ["Tarefas agendadas", "Scheduled tasks"],
  nav_extras: ["MCP e skills", "MCP and skills"],
  points_short: ["Pontos", "Points"],
  points_title: ["Voltar os arquivos a antes de uma mensagem", "Take the files back to before a message"],
  open_review: ["Abrir PR", "Open PR"],
  active_jobs: ["Trabalhos ativos", "Active jobs"],
  new_job: ["Novo trabalho", "New job"],
  add_project: ["+ Projeto", "+ Project"],
  new_project_placeholder: ["Nome do novo projeto", "New project name"],
  create_folder: ["Criar pasta", "Create folder"],
  clone_url_placeholder: ["URL do repositório (https://...)", "Repository URL (https://...)"],
  clone_folder_placeholder: ["Nome da pasta (opcional)", "Folder name (optional)"],
  clone_repo: ["Clonar repositório", "Clone repository"],
  agent_label: ["Agente", "Agent"],
  project_label: ["Projeto", "Project"],
  open_conversation: ["Abrir conversa", "Open conversation"],
  history_select_all: ["Selecionar todas da lista", "Select all in list"],
  history_title: ["Histórico", "History"],
  refresh: ["Atualizar", "Refresh"],
  history_search_placeholder: ["Buscar conversas…", "Search conversations…"],
  terminals_title: ["Terminais", "Terminals"],
  add_terminal: ["+ Terminal", "+ Terminal"],
  reconnecting: ["Reconectando ao celular…", "Reconnecting to phone…"],
  retry_now: ["Tentar agora", "Retry now"],
  conn_hint: ["Se o celular mudou de rede, abra o novo link/QR no celular.", "If the phone changed networks, open the new link/QR on the phone."],
  dismiss: ["Dispensar", "Dismiss"],
  menu_open: ["Abrir menu", "Open menu"],
  close: ["Fechar", "Close"],
  no_job_selected: ["Nenhum trabalho selecionado", "No job selected"],
  new_conv_short: ["+ Nova", "+ New"],
  new_conv_title: ["Iniciar nova conversa nesta pasta", "Start a new conversation in this folder"],
  open_term_short: [">_ Terminal", ">_ Terminal"],
  open_term_title: ["Abrir terminal nesta pasta", "Open terminal in this folder"],
  changes: ["Mudanças", "Changes"],
  export_short: ["Exportar", "Export"],
  export_title: ["Exportar conversa em Markdown", "Export conversation as Markdown"],
  handoff_short: ["Passar", "Hand off"],
  handoff_title: ["Continuar esta conversa com outro agente", "Continue this conversation with another agent"],
  stop: ["Parar", "Stop"],
  chip_model_title: ["Modelo e nível de raciocínio", "Model and reasoning level"],
  mode_select_title: ["Modo de permissão", "Permission mode"],
  auto_approve_title: ["Aprovar automaticamente pedidos de permissão nesta conversa", "Automatically approve permission requests in this conversation"],
  auto_approve: ["Aprovar tudo", "Approve all"],
  view_select_title: ["Modo de visualização", "View mode"],
  view_detailed: ["Detalhado", "Detailed"],
  view_normal: ["Normal", "Normal"],
  view_summary: ["Resumo", "Summary"],
  chip_context_title: ["Uso da janela de contexto", "Context window usage"],
  chip_limits_title: ["Limites e quota do plano", "Plan limits and quota"],
  empty_state: ["Selecione um trabalho ativo na barra lateral ou abra uma nova conversa.", "Select an active job in the sidebar or open a new conversation."],
  attach_title: ["Anexar arquivo ou imagem", "Attach file or image"],
  composer_placeholder: ["Escreva uma mensagem, digite / para comandos ou cole um print (Ctrl+V)…", "Type a message, type / for commands or paste a screenshot (Ctrl+V)…"],
  send: ["Enviar", "Send"],
  git_changes_title: ["Mudanças (Git)", "Changes (Git)"],
  back_to_chat: ["Voltar ao chat", "Back to chat"],
  commit_msg_placeholder: ["Mensagem do commit…", "Commit message…"],
  commit_all: ["Commitar tudo", "Commit all"],
  term_close: ["Encerrar", "Close"],
  term_cmd_placeholder: ["Digite um comando e pressione Enter (ou clique na tela acima para digitar direto)…", "Type a command and press Enter (or click the screen above to type directly)…"],
};

function readAttrKey(el, datasetProp, attrName) {
  if (el.dataset && el.dataset[datasetProp] !== undefined) return el.dataset[datasetProp];
  if (typeof el.getAttribute === "function") return el.getAttribute(attrName);
  return undefined;
}

export function applyStaticI18n(root, tr, htmlLang = null) {
  if (!root) return;
  const docEl = root.documentElement || (root.ownerDocument && root.ownerDocument.documentElement);
  if (docEl) {
    docEl.lang = htmlLang || tr("pt-BR", "en");
  }
  root.querySelectorAll("[data-i18n]").forEach((el) => {
    const key = readAttrKey(el, "i18n", "data-i18n");
    const pair = key && STATIC_I18N[key];
    if (pair) el.textContent = tr(pair[0], pair[1]);
  });
  root.querySelectorAll("[data-i18n-placeholder]").forEach((el) => {
    const key = readAttrKey(el, "i18nPlaceholder", "data-i18n-placeholder");
    const pair = key && STATIC_I18N[key];
    if (pair) el.placeholder = tr(pair[0], pair[1]);
  });
  root.querySelectorAll("[data-i18n-title]").forEach((el) => {
    const key = readAttrKey(el, "i18nTitle", "data-i18n-title");
    const pair = key && STATIC_I18N[key];
    if (pair) el.title = tr(pair[0], pair[1]);
  });
  root.querySelectorAll("[data-i18n-aria-label]").forEach((el) => {
    const key = readAttrKey(el, "i18nAriaLabel", "data-i18n-aria-label");
    const pair = key && STATIC_I18N[key];
    if (pair) {
      if (typeof el.setAttribute === "function") {
        el.setAttribute("aria-label", tr(pair[0], pair[1]));
      } else {
        el.ariaLabel = tr(pair[0], pair[1]);
      }
    }
  });
}
