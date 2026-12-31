// Modais de sistema, armazenamento, projetos e anexos da Web UI.

import { formatBytes } from "./logic.mjs";
import { escapeHtml } from "./markdown.mjs";
import { renderProjectFiles } from "./project-files.mjs";
import { renderStoredAttachments } from "./stored-attachments.mjs";
import { openModal } from "./modal-shell.mjs";

export function renderSystemBody(ctx, info) {
  const { dom, i18n, client } = ctx;
  const { tr } = i18n;
  const body = dom.modalBody;
  body.innerHTML = "";

  const gEnv = document.createElement("div");
  gEnv.className = "settings-group";
  gEnv.innerHTML = `
    <div class="section-title">${tr("Ambiente", "Environment")}</div>
    <div class="setting-row"><span>Linux Debian</span><strong>${info.linuxReady ? tr("Pronto", "Ready") : tr("Não instalado", "Not installed")}</strong></div>
    <div class="setting-row"><span>${tr("Acesso a arquivos do celular", "Phone file access")}</span><strong>${info.hasStorageAccess ? tr("Liberado", "Granted") : tr("Sem permissão", "Not granted")}</strong></div>
    <div class="setting-row"><span>${tr("Versão do app", "App version")}</span><strong>${escapeHtml(info.appVersion || "?")}</strong></div>
  `;
  body.appendChild(gEnv);

  const mem = info.memory || {};
  if (mem.totalBytes > 0) {
    const total = mem.totalBytes;
    const pAgents = Math.round((mem.agentsBytes || 0) * 100 / total);
    const pOther = Math.round((mem.otherBytes || 0) * 100 / total);
    const pFree = Math.max(0, 100 - pAgents - pOther);
    const gMem = document.createElement("div");
    gMem.className = "settings-group";
    gMem.innerHTML = `
      <div class="section-title">${tr("Memória RAM", "RAM Memory")}</div>
      <div class="mem-bar">
        <div class="mem-seg-agents" style="width:${pAgents}%"></div>
        <div class="mem-seg-other" style="width:${pOther}%"></div>
        <div class="mem-seg-free" style="width:${pFree}%"></div>
      </div>
      <div class="muted small-text">
        Total: ${formatBytes(total)} · ${tr("Utilizável", "Usable")}: ${formatBytes(mem.usableBytes)} · ${tr("Outros", "Other")}: ${formatBytes(mem.otherBytes)}
      </div>
    `;
    body.appendChild(gMem);
  }

  const gDisk = document.createElement("div");
  gDisk.className = "settings-group";
  const diskText = info.disk ? tr(`${formatBytes(info.disk.freeBytes)} livres de ${formatBytes(info.disk.totalBytes)}`, `${formatBytes(info.disk.freeBytes)} free of ${formatBytes(info.disk.totalBytes)}`) : tr("Indisponível", "Unavailable");
  gDisk.innerHTML = `
    <div class="section-title">${tr("Armazenamento & Caches", "Storage & Caches")}</div>
    <div class="setting-row"><span>${tr("Espaço no celular", "Phone storage")}</span><strong>${diskText}</strong></div>
    <div class="catalog-actions">
      <button id="sys-measure-btn" type="button" class="btn small">${tr("Analisar espaço do Linux", "Analyze Linux space")}</button>
      <button id="sys-attachments-btn" type="button" class="btn small">${tr("Gerenciar anexos", "Manage attachments")}</button>
      <button id="sys-clean-btn" type="button" class="btn primary small">${tr("Limpar caches", "Clear caches")}</button>
    </div>
    <div id="sys-storage-out" class="muted small-text"></div>
  `;
  body.appendChild(gDisk);

  gDisk.querySelector("#sys-attachments-btn").onclick = () => showAttachmentsModal(ctx);
  const storageOut = gDisk.querySelector("#sys-storage-out");
  gDisk.querySelector("#sys-measure-btn").onclick = async () => {
    storageOut.textContent = tr("Calculando espaço do Linux…", "Measuring Linux space…");
    const r = await client.api("/api/system/storage");
    const d = await r.json();
    if (!d.ok) {
      storageOut.textContent = tr("Não foi possível medir.", "Could not measure space.");
      return;
    }
    storageOut.innerHTML = `
      Total Linux: <strong>${formatBytes(d.linuxBytes)}</strong><br>
      ${tr("Projetos", "Projects")}: ${formatBytes(d.projectsBytes)} · ${tr("Conversas", "Conversations")}: ${formatBytes(d.conversationsBytes)} · Caches: ${formatBytes(d.cachesBytes)} · ${tr("Sistema", "System")}: ${formatBytes(d.systemBytes)}
    `;
  };
  gDisk.querySelector("#sys-clean-btn").onclick = async () => {
    storageOut.textContent = tr("Limpando caches no celular…", "Clearing caches on phone…");
    const r = await client.api("/api/system/clean-caches", { method: "POST", body: "{}" });
    const d = await r.json();
    storageOut.textContent = d.ok
      ? tr(`Limpeza concluída: ${formatBytes((d.freedKb || 0) * 1024)} liberados.`, `Cleanup finished: ${formatBytes((d.freedKb || 0) * 1024)} freed.`)
      : tr(`Não foi possível limpar agora (${d.error || "ocupado"}).`, `Could not clean right now (${d.error || "busy"}).`);
  };

  const projects = document.createElement("button");
  projects.type = "button";
  projects.className = "btn small";
  projects.textContent = tr("Projetos", "Projects");
  projects.onclick = () => showProjectsModal(ctx);
  body.appendChild(projects);
}

export function showProjectsModal(ctx) {
  const { client, dom, i18n } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Projetos", "Projects"), (body) => {
    const view = document.createElement("div");
    body.appendChild(view);
    const isOpen = () => body.contains(view) && !dom.modalBackdrop.classList.contains("hidden");
    async function load() {
      if (!isOpen()) return;
      view.textContent = tr("Carregando projetos…", "Loading projects…");
      try {
        const { projects } = await client.apiJson("/api/projects");
        if (isOpen()) renderProjects(ctx, projects, view, load);
      } catch {
        view.textContent = tr("Não foi possível carregar os projetos.", "Could not load projects.");
      }
    }
    // openModal torna o modal visível depois de montar seu conteúdo.
    queueMicrotask(load);
  });
}

function renderProjects(ctx, projects, view, refresh) {
  const { i18n, client } = ctx;
  const { tr } = i18n;
  view.replaceChildren();
  const gProj = document.createElement("div");
  gProj.className = "settings-group";
  const refreshList = () => {
    if (view.contains(gProj)) refresh();
  };
  gProj.innerHTML = `<div class="section-title">${tr("Projetos (~/projetos)", "Projects (~/projetos)")}</div>`;
  if (projects.length === 0) {
    gProj.insertAdjacentHTML("beforeend", `<div class="muted small-text">${tr("Nenhum projeto criado.", "No projects created.")}</div>`);
  } else {
    for (const p of projects) {
      const row = document.createElement("div");
      row.className = "catalog-card project-entry";
      row.innerHTML = `<div><strong>${escapeHtml(p.name)}</strong>${p.branch ? ` <span class="muted small-text">(${escapeHtml(p.branch)})</span>` : ""}</div>`;
      const btns = document.createElement("div");
      btns.className = "catalog-actions";
      const filesBtn = document.createElement("button");
      filesBtn.type = "button";
      filesBtn.className = "btn primary small";
      filesBtn.textContent = tr("Arquivos", "Files");
      filesBtn.onclick = () => renderProjectFiles(ctx, view, p.name, refresh);
      btns.appendChild(filesBtn);
      if (p.branch && !p.worktreeOf) {
        const wtBtn = document.createElement("button");
        wtBtn.type = "button";
        wtBtn.className = "btn small";
        wtBtn.textContent = "Worktree";
        wtBtn.onclick = async () => {
          const wtName = prompt(tr(`Nome do trabalho isolado para ${p.name}:`, `Isolated copy name for ${p.name}:`));
          if (!wtName || !wtName.trim()) return;
          const r = await client.api("/api/projects/worktree", {
            method: "POST",
            body: JSON.stringify({ repo: p.name, name: wtName.trim() }),
          });
          const d = await r.json();
          if (d.ok) {
            await ctx.loadMetadata();
            refreshList();
          } else {
            alert(`${tr("Não foi possível criar worktree", "Could not create worktree")}: ${d.output || d.error || tr("erro", "error")}`);
          }
        };
        btns.appendChild(wtBtn);
      }
      const copyBtn = document.createElement("button");
      copyBtn.type = "button";
      copyBtn.className = "btn small";
      copyBtn.textContent = tr("Duplicar", "Duplicate");
      copyBtn.onclick = async () => {
        const dst = prompt(tr(`Nome da cópia de ${p.name}:`, `Copy name for ${p.name}:`), `${p.name}-${tr("copia", "copy")}`);
        if (!dst || !dst.trim()) return;
        const r = await client.api("/api/projects/copy", {
          method: "POST",
          body: JSON.stringify({ source: p.name, target: dst.trim() }),
        });
        const d = await r.json();
        if (d.ok) {
          setTimeout(() => { ctx.loadMetadata(); refreshList(); }, 2500);
        } else {
          alert(tr("Não foi possível duplicar agora.", "Could not duplicate right now."));
        }
      };
      btns.appendChild(copyBtn);
      const renBtn = document.createElement("button");
      renBtn.type = "button";
      renBtn.className = "btn small";
      renBtn.textContent = tr("Renomear", "Rename");
      renBtn.onclick = async () => {
        const next = prompt(tr(`Novo nome para ${p.name}:`, `New name for ${p.name}:`), p.name);
        if (!next || next.trim() === p.name) return;
        const r = await client.api("/api/projects/rename", {
          method: "POST",
          body: JSON.stringify({ oldName: p.name, newName: next.trim() }),
        });
        const d = await r.json();
        if (d.ok) {
          await ctx.loadMetadata();
          refreshList();
        } else {
          alert(tr(`Não foi possível renomear (${d.status || d.error || "erro"}).`, `Could not rename (${d.status || d.error || "error"}).`));
        }
      };
      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "btn danger small";
      delBtn.textContent = tr("Excluir", "Delete");
      delBtn.onclick = async () => {
        if (!confirm(tr(`Excluir o projeto "${p.name}" e todos os arquivos dele?`, `Delete project "${p.name}" and all its files?`))) return;
        const r = await client.api("/api/projects/delete", {
          method: "POST",
          body: JSON.stringify({ name: p.name }),
        });
        const d = await r.json();
        if (d.ok) {
          await ctx.loadMetadata();
          refreshList();
        } else {
          alert(`${tr("Erro ao excluir", "Error deleting")}: ${d.output || d.error || tr("falha", "failed")}`);
        }
      };
      btns.appendChild(renBtn);
      btns.appendChild(delBtn);
      row.appendChild(btns);
      gProj.appendChild(row);
    }
  }
  view.appendChild(gProj);
}

export function showAttachmentsModal(ctx) {
  const { tr } = ctx.i18n;
  openModal(ctx, tr("Anexos armazenados", "Stored attachments"), (body) => renderStoredAttachments(ctx, body));
}

export async function showSystemModal(ctx) {
  const { dom, state, i18n, client } = ctx;
  const { tr } = i18n;
  openModal(ctx, tr("Sistema & Armazenamento", "System & Storage"), (body) => {
    body.innerHTML = `<div class="muted">${tr("Carregando informações do sistema…", "Loading system information…")}</div>`;
  });
  const seq = state?.modalSeq;
  try {
    const res = await client.api("/api/system/info");
    const info = await res.json();
    if (state && state.modalSeq !== seq) return;
    renderSystemBody(ctx, info);
  } catch {
    if (state && state.modalSeq !== seq) return;
    dom.modalBody.innerHTML = `<div class="muted">${tr("Erro ao carregar informações do sistema.", "Error loading system information.")}</div>`;
  }
}
