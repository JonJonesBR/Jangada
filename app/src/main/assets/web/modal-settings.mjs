// Modal de configurações do app na Web UI.

import { scalesMatch, sleepLabel } from "./logic.mjs";
import { escapeHtml } from "./markdown.mjs";
import { openModal } from "./modal-shell.mjs";
import { appendBackupAndSecretsGroups } from "./modal-backup.mjs";

export function renderSettingsBody(ctx, cfg) {
  const { dom, i18n, client } = ctx;
  const { tr } = i18n;
  const body = dom.modalBody;
  body.innerHTML = "";
  const statusLine = document.createElement("div");
  statusLine.className = "small-text";
  statusLine.style.color = "var(--teal)";
  statusLine.textContent = tr("Alterações sincronizadas diretamente com o celular.", "Changes synced directly with your phone.");
  body.appendChild(statusLine);

  const savePatch = async (patch) => {
    statusLine.textContent = tr("Salvando…", "Saving…");
    try {
      const updated = await client.apiJson("/api/settings", { method: "POST", body: JSON.stringify(patch) });
      statusLine.textContent = tr("Salvo!", "Saved!");
      return updated;
    } catch {
      statusLine.textContent = tr("Não foi possível salvar.", "Could not save.");
      return null;
    }
  };

  const addGroup = (title) => {
    const g = document.createElement("div");
    g.className = "settings-group";
    g.innerHTML = `<div class="section-title">${escapeHtml(title)}</div>`;
    body.appendChild(g);
    return g;
  };

  const addToggle = (group, label, key, value) => {
    const row = document.createElement("label");
    row.className = "setting-row";
    row.innerHTML = `<span>${escapeHtml(label)}</span><input type="checkbox" ${value ? "checked" : ""} />`;
    const input = row.querySelector("input");
    let saved = !!value;
    input.addEventListener("change", async (e) => {
      const next = e.target.checked;
      input.disabled = true;
      const updated = await savePatch({ [key]: next });
      if (updated) saved = next;
      else e.target.checked = saved;
      input.disabled = false;
    });
    group.appendChild(row);
  };

  const addSelect = (group, label, key, value, options) => {
    const row = document.createElement("div");
    row.className = "setting-row";
    const sel = document.createElement("select");
    for (const [val, text] of options) {
      const o = document.createElement("option");
      o.value = String(val);
      o.textContent = text;
      const selected = key === "chatTextScale"
        ? scalesMatch(val, value)
        : String(val) === String(value);
      if (selected) o.selected = true;
      sel.appendChild(o);
    }
    let savedValue = sel.value;
    sel.addEventListener("change", async () => {
      const selected = options.find(([value]) => String(value) === sel.value);
      if (!selected) return;
      sel.disabled = true;
      const updated = await savePatch({ [key]: selected[0] });
      if (updated) savedValue = sel.value;
      else sel.value = savedValue;
      sel.disabled = false;
    });
    sel.setAttribute("aria-label", label);
    row.innerHTML = `<span>${escapeHtml(label)}</span>`;
    row.appendChild(sel);
    group.appendChild(row);
  };

  // Linha com select que salva num mapa (usada nos papéis dos agentes chamados).
  const addRoleSelect = (group, label, agentId, value, options) => {
    const row = document.createElement("div");
    row.className = "setting-row";
    const sel = document.createElement("select");
    for (const [val, text] of options) {
      const o = document.createElement("option");
      o.value = val;
      o.textContent = text;
      if (val === value) o.selected = true;
      sel.appendChild(o);
    }
    sel.addEventListener("change", () => savePatch({ callRoles: { [agentId]: sel.value } }));
    row.innerHTML = `<span>${escapeHtml(label)}</span>`;
    row.appendChild(sel);
    group.appendChild(row);
  };

  const gChat = addGroup(tr("Chat & Agentes", "Chat & Agents"));
  addToggle(gChat, tr("Modo Simples (chat primeiro)", "Simple Mode (chat first)"), "simpleMode", cfg.simpleMode);
  addToggle(gChat, tr("Enter envia no celular", "Enter sends on phone"), "enterSends", cfg.enterSends);
  addToggle(gChat, tr("Perguntar antes de agir (permissões)", "Ask before acting (permissions)"), "askPermissions", cfg.askPermissions);
  addToggle(gChat, tr("Lembrar 'Aprovar tudo' entre chats", "Remember 'Approve all' across chats"), "rememberApproveAll", cfg.rememberApproveAll);
  const modelNames = {
    "": tr("Padrão da conta", "Account default"), fable: "Fable", opus: "Opus",
    opusplan: tr("Opus para planejar, Sonnet para fazer", "Opus to plan, Sonnet to do the work"), sonnet: "Sonnet", haiku: "Haiku",
    "claude-opus-5-6": "Opus 5.6", "claude-opus-5-5": "Opus 5.5",
    "claude-sonnet-5-6": "Sonnet 5.6", "claude-sonnet-5-5": "Sonnet 5.5",
    "claude-haiku-5-5": "Haiku 5.5", "claude-fable-5-2": "Fable 5.2",
  };
  addSelect(gChat, tr("Modelo padrão (Claude)", "Default model (Claude)"), "chatModel", cfg.chatModel,
    (cfg.chatModelOptions || [""]).map((m) => [m, modelNames[m] || m]));
  // Os modelos e os níveis vêm do app: um que ele não aceita não pode aparecer aqui.
  const effortLabels = {
    "": tr("Padrão", "Default"), low: tr("Baixo", "Low"), medium: tr("Médio", "Medium"), high: tr("Alto", "High"), xhigh: tr("Muito alto", "Extra high"), max: tr("Máximo", "Maximum"),
  };
  addSelect(gChat, tr("Esforço padrão (Claude)", "Default effort (Claude)"), "chatEffort", cfg.chatEffort,
    (cfg.chatEffortOptions || Object.keys(effortLabels)).map((level) => [level, effortLabels[level] ?? level]));
  const compactLabel = (value) => {
    if (value === "default") return tr("Padrão do agente", "Agent default");
    if (value === "off") return tr("Desligada", "Off");
    if (value === "auto") return tr("Automática", "Automatic");
    const size = /^(\d+)k$/.exec(value);
    return size ? tr(`${size[1]} mil tokens`, `${size[1]}K tokens`) : `${value}%`;
  };
  addSelect(gChat, tr("Compactação automática", "Auto-compaction"), "autoCompact", cfg.autoCompact,
    (cfg.autoCompactOptions || ["default", "off"]).map((value) => [value, compactLabel(value)]));
  addSelect(gChat, "Code Mode (Claude, experimental)", "codeMode", cfg.codeMode, [
    ["off", tr("Desligado", "Off")], ["on", tr("Ligado", "On")],
  ]);
  addSelect(gChat, tr("Concisão das respostas", "Response conciseness"), "conciseness", cfg.conciseness, [
    ["normal", "Normal"], ["short", tr("Conciso", "Concise")], ["tiny", tr("Muito conciso", "Very concise")],
  ]);
  const maxOpts = [[0, `${tr("Automático", "Automatic")} (${cfg.autoAgents || 2})`]];
  for (let i = 1; i <= (cfg.maxAgentsLimit || 4); i++) maxOpts.push([i, String(i)]);
  addSelect(gChat, tr("Agentes simultâneos", "Simultaneous agents"), "maxAgents", cfg.maxAgents, maxOpts);
  const sleepOptions = (cfg.sleepAfterOptions && cfg.sleepAfterOptions.length
    ? cfg.sleepAfterOptions
    : [0, 15, 30, 60, 120]
  ).map((minutes) => [minutes, sleepLabel(minutes, tr)]);
  addSelect(gChat, tr("Dormir após inatividade", "Sleep after inactivity"), "sleepAfterMinutes", cfg.sleepAfterMinutes, sleepOptions);
  addSelect(gChat, tr("Aviso de agente sem sinal", "Stalled agent warning"), "chatStallSeconds", cfg.chatStallSeconds, [
    [60, "1 min"], [120, "2 min"], [300, "5 min"], [600, "10 min"],
  ]);
  addToggle(gChat, tr("Dicas de memória para agentes", "Memory tips for agents"), "agentMemoryTips", cfg.agentMemoryTips);
  addToggle(gChat, tr("Limpeza automática de caches", "Automatic cache cleanup"), "autoClean", cfg.autoClean);

  if (cfg.retentionDaysOptions?.length) {
    const retention = addGroup(tr("Retenção de dados", "Data retention"));
    const periods = cfg.retentionDaysOptions.map((days) => [
      days,
      days === 0 ? tr("Desligada", "Off") : tr(`${days} dias`, `${days} days`),
    ]);
    addSelect(retention, tr("Anexos", "Attachments"), "attachmentRetentionDays", cfg.attachmentRetentionDays, periods);
    addSelect(retention, tr("Conversas do Claude Code", "Claude Code conversations"), "claudeRetentionDays", cfg.claudeRetentionDays, periods);
    const hint = document.createElement("div");
    hint.className = "muted small-text";
    hint.textContent = tr(
      "O celular exclui permanentemente os itens que ultrapassam o prazo quando estiver ocioso e preserva os anexos de rascunhos.",
      "The phone permanently deletes items older than the selected period when idle and keeps attachments saved in drafts.",
    );
    retention.appendChild(hint);
  }

  const gEconomy = addGroup(tr("Economia & Agentes", "Economy & Agents"));
  addSelect(gEconomy, tr("Economia do Claude Code", "Claude Code Economy"), "claudeEconomy", cfg.claudeEconomy, [
    ["off", tr("Desligada", "Off")], ["on", tr("Ligada", "On")],
  ]);
  addSelect(gEconomy, tr("Economia do OpenCode", "OpenCode Economy"), "openCodeEconomy", cfg.openCodeEconomy, [
    ["off", tr("Desligada", "Off")],
    ["on", tr("Ligada", "On")],
    ["free", tr("Ligada (catálogo grátis completo)", "On (full free catalog)")],
  ]);
  addSelect(gEconomy, tr("Economia do agy", "agy Economy"), "agyEconomy", cfg.agyEconomy, [
    ["off", tr("Desligada", "Off")], ["on", tr("Ligada", "On")], ["light", tr("Ligada, com modelo leve", "On, with a light model")],
  ]);
  addSelect(gEconomy, tr("Economia do Codex", "Codex Economy"), "codexEconomy", cfg.codexEconomy, [
    ["off", tr("Desligada", "Off")], ["on", tr("Ligada", "On")], ["light", tr("Ligada, com modelo leve", "On, with a light model")],
  ]);
  addSelect(gEconomy, tr("Economia do Command Code", "Command Code Economy"), "commandCodeEconomy", cfg.commandCodeEconomy, [
    ["off", tr("Desligada", "Off")],
    ["on", tr("Ligada", "On")],
    ["light", tr("Ligada, com modelo leve", "On, with a light model")],
    ["free", tr("Ligada (modelos :free)", "On (:free models)")],
  ]);
  addToggle(gEconomy, tr("Agentes podem chamar outros agentes", "Agents can call other agents"), "agentCalls", cfg.agentCalls);
  if (cfg.callStatsToday) {
    const stats = document.createElement("div");
    stats.className = "muted small-text";
    stats.textContent = tr(`Chamadas hoje: ${cfg.callStatsToday}`, `Delegated today: ${cfg.callStatsToday}`);
    gEconomy.appendChild(stats);
  }
  if (cfg.callProfile !== undefined) {
    addSelect(gEconomy, tr("Perfil de equilíbrio", "Balance profile"), "callProfile", cfg.callProfile || "balanced", [
      ["balanced", tr("Equilibrado", "Balanced")],
      ["economy", tr("Máxima economia", "Maximum economy")],
      ["quality", tr("Qualidade máxima", "Maximum quality")],
    ]);
  }
  const roleOptions = [
    ["", tr("O chamador decide", "Caller decides")],
    ["auxiliar", tr("Auxiliar (só leitura, rápido)", "Helper (read-only, fast)")],
    ["revisor", tr("Revisor (só leitura)", "Reviewer (read-only)")],
    ["planejador", tr("Planejador (só leitura)", "Planner (read-only)")],
    ["implementador", tr("Implementador (escreve)", "Implementer (writes)")],
    ["orquestrador", tr("Orquestrador (escreve)", "Orchestrator (writes)")],
  ];
  const agentList = cfg.callAgents || cfg.callRoles || [];
  if (cfg.callRoleAgents && agentList.length > 0) {
    const roleAgentOptions = [
      ["", tr("Automático (por cota)", "Auto (by quota)")],
      ...agentList.map((a) => [a.agentId, a.agentName]),
    ];
    const roleLabels = [
      ["auxiliar", tr("Agente para Auxiliar", "Agent for Helper")],
      ["planejador", tr("Agente para Planejador", "Agent for Planner")],
      ["revisor", tr("Agente para Revisor", "Agent for Reviewer")],
      ["implementador", tr("Agente para Implementador", "Agent for Implementer")],
      ["orquestrador", tr("Agente para Orquestrador", "Agent for Orchestrator")],
    ];
    for (const [roleId, label] of roleLabels) {
      const row = document.createElement("div");
      row.className = "setting-row";
      const sel = document.createElement("select");
      const current = cfg.callRoleAgents[roleId] || "";
      for (const [val, text] of roleAgentOptions) {
        const o = document.createElement("option");
        o.value = val;
        o.textContent = text;
        if (val === current) o.selected = true;
        sel.appendChild(o);
      }
      sel.addEventListener("change", () => savePatch({ callRoleAgents: { [roleId]: sel.value } }));
      row.innerHTML = `<span>${escapeHtml(label)}</span>`;
      row.appendChild(sel);
      gEconomy.appendChild(row);
    }
  }
  for (const ag of (cfg.callAgents || [])) {
    const capOpts = [
      [70, tr("Até 70%", "Up to 70%")],
      [80, tr("Até 80%", "Up to 80%")],
      [90, tr("Até 90%", "Up to 90%")],
      [100, tr("Sem reserva", "No reserve")],
    ];
    const rowEnabled = document.createElement("label");
    rowEnabled.className = "setting-row";
    const cb = document.createElement("input");
    cb.type = "checkbox";
    cb.checked = ag.enabled !== false;
    cb.addEventListener("change", () => savePatch({ callAgents: { [ag.agentId]: { enabled: cb.checked } } }));
    rowEnabled.innerHTML = `<span>${escapeHtml(tr(`${ag.agentName}: pode ser chamado`, `${ag.agentName}: can be called`))}</span>`;
    rowEnabled.appendChild(cb);
    gEconomy.appendChild(rowEnabled);

    const rowCap = document.createElement("div");
    rowCap.className = "setting-row";
    const selCap = document.createElement("select");
    const curCap = Number(ag.quotaCap ?? 90);
    for (const [val, text] of capOpts) {
      const o = document.createElement("option");
      o.value = String(val);
      o.textContent = text;
      if (val === curCap) o.selected = true;
      selCap.appendChild(o);
    }
    selCap.addEventListener("change", () => savePatch({ callAgents: { [ag.agentId]: { quotaCap: Number(selCap.value) } } }));
    rowCap.innerHTML = `<span>${escapeHtml(tr(`${ag.agentName}: teto de cota`, `${ag.agentName}: quota cap`))}</span>`;
    rowCap.appendChild(selCap);
    gEconomy.appendChild(rowCap);

    const listId = `call-models-${ag.agentId}`;
    const datalist = document.createElement("datalist");
    datalist.id = listId;
    for (const m of (ag.suggestedModels || [])) {
      const o = document.createElement("option");
      o.value = m;
      datalist.appendChild(o);
    }
    gEconomy.appendChild(datalist);

    const addModelInput = (field, label, val) => {
      const r = document.createElement("div");
      r.className = "setting-row";
      const inp = document.createElement("input");
      inp.type = "text";
      inp.className = "compact-input";
      inp.setAttribute("list", listId);
      inp.placeholder = tr("Padrão do Jangada", "Jangada default");
      inp.value = val || "";
      inp.addEventListener("change", () => savePatch({ callAgents: { [ag.agentId]: { [field]: inp.value.trim() } } }));
      r.innerHTML = `<span>${escapeHtml(label)}</span>`;
      r.appendChild(inp);
      gEconomy.appendChild(r);
    };
    addModelInput("lightModel", tr(`${ag.agentName}: modelo leve`, `${ag.agentName}: light model`), ag.lightModel);
    addModelInput("criticalModel", tr(`${ag.agentName}: modelo crítico`, `${ag.agentName}: critical model`), ag.criticalModel);
  }
  for (const cr of (cfg.callRoles || [])) {
    addRoleSelect(gEconomy, tr(`Papel de ${cr.agentName} (quando chamado)`, `Role of ${cr.agentName} (when called)`), cr.agentId, cr.role || "", roleOptions);
  }

  if (cfg.acpDefaults && cfg.acpDefaults.length > 0) {
    const gAcp = addGroup(tr("Padrões lembrados (ACP)", "Remembered defaults (ACP)"));
    for (const d of cfg.acpDefaults) {
      const row = document.createElement("div");
      row.className = "setting-row";
      row.innerHTML = `<div><strong>${escapeHtml(d.agentName)}</strong><div class="muted small-text">${escapeHtml(d.summary)}</div></div>`;
      const clr = document.createElement("button");
      clr.type = "button";
      clr.className = "btn small";
      clr.textContent = tr("Limpar", "Clear");
      clr.onclick = async () => {
        await client.api("/api/settings/clear-acp-defaults", { method: "POST", body: JSON.stringify({ agentId: d.agentId }) });
        showSettingsModal(ctx);
      };
      row.appendChild(clr);
      gAcp.appendChild(row);
    }
  }

  const gDevice = addGroup(tr("Celular & Aparência", "Phone & Appearance"));
  addToggle(gDevice, tr("Manter CPU acordada em sessões", "Keep CPU awake during sessions"), "keepCpuAwake", cfg.keepCpuAwake);
  addToggle(gDevice, tr("Manter tela do terminal acesa", "Keep terminal screen on"), "keepScreenOn", cfg.keepScreenOn);
  addToggle(gDevice, tr("Barra de teclas extras no terminal", "Extra keys bar in terminal"), "showExtraKeys", cfg.showExtraKeys);
  addToggle(gDevice, tr("Vibrar ao concluir resposta", "Vibrate when reply finishes"), "hapticOnFinish", cfg.hapticOnFinish);
  addSelect(gDevice, tr("Tema do app Android", "Android app theme"), "appTheme", cfg.appTheme, [
    ["system", tr("Sistema", "System")], ["light", tr("Claro", "Light")], ["dark", tr("Escuro", "Dark")],
  ]);
  addSelect(gDevice, tr("Tema do terminal", "Terminal theme"), "terminalTheme", cfg.terminalTheme, [
    ["default", tr("Padrão", "Default")], ["sea", tr("Mar à noite", "Night sea")], ["dracula", "Dracula"], ["solarized_dark", "Solarized Dark"], ["solarized_light", "Solarized Light"],
  ]);
  addSelect(gDevice, tr("Tamanho do texto do chat", "Chat text size"), "chatTextScale", cfg.chatTextScale, [
    [0.85, tr("Pequeno", "Small")], [1, "Normal"], [1.15, tr("Grande", "Large")], [1.3, tr("Maior", "Larger")], [1.5, tr("Enorme", "Huge")],
  ]);


  appendBackupAndSecretsGroups(ctx, cfg, {
    addGroup,
    statusLine,
    reloadSettings: () => showSettingsModal(ctx),
  });
}

export async function showSettingsModal(ctx) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Configurações do App", "App Settings"), (body) => {
    body.innerHTML = `<div class="muted">${tr("Carregando configurações…", "Loading settings…")}</div>`;
  });
  const seq = state?.modalSeq;
  try {
    const res = await client.api("/api/settings");
    const cfg = await res.json();
    if (state && state.modalSeq !== seq) return;
    renderSettingsBody(ctx, cfg);
  } catch {
    if (state && state.modalSeq !== seq) return;
    dom.modalBody.innerHTML = `<div class="muted">${tr("Erro ao carregar configurações.", "Error loading settings.")}</div>`;
  }
}
