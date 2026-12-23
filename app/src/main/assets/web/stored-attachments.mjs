import { formatBytes } from "./logic.mjs";
import { escapeHtml } from "./markdown.mjs";

export function renderStoredAttachments({ client, i18n: { tr } }, body) {
  const view = document.createElement("div");
  view.className = "stored-attachments";
  view.innerHTML = `
    <div class="stored-attachments-toolbar">
      <div class="stored-attachments-actions">
        <input type="search" aria-label="${escapeHtml(tr("Buscar pelo nome", "Search by name"))}"
          placeholder="${escapeHtml(tr("Buscar pelo nome", "Search by name"))}">
        <button type="button" class="btn small" data-refresh>${tr("Atualizar", "Refresh")}</button>
      </div>
      <div class="stored-attachments-actions">
        <label><input type="checkbox" data-all> <span></span></label>
        <button type="button" class="btn ghost small" data-clear>${tr("Limpar seleção", "Clear selection")}</button>
        <button type="button" class="btn danger small" data-delete>${tr("Excluir selecionados", "Delete selected")}</button>
      </div>
      <div class="small-text muted" data-summary></div>
      <div class="small-text" role="status"></div>
    </div>
    <div class="list-stack" data-files></div>
  `;
  body.appendChild(view);

  const search = view.querySelector("[type=search]");
  const refresh = view.querySelector("[data-refresh]");
  const selectAll = view.querySelector("[data-all]");
  const selectLabel = selectAll.nextElementSibling;
  const clearSelection = view.querySelector("[data-clear]");
  const deleteSelected = view.querySelector("[data-delete]");
  const summary = view.querySelector("[data-summary]");
  const message = view.querySelector("[role=status]");
  const list = view.querySelector("[data-files]");
  const selected = new Set();
  let files = [];
  let busy = false;
  let preview;
  const checks = new Map();
  const identify = ({ name, bytes, modifiedAt }) => ({ name, bytes, modifiedAt });
  const keyOf = (file) => JSON.stringify(identify(file));

  function updateControls() {
    const chosen = files.filter((file) => selected.has(keyOf(file)));
    let checked = 0;
    for (const [key, checkbox] of checks) {
      checkbox.checked = selected.has(key);
      checkbox.disabled = busy;
      if (checkbox.checked) checked++;
    }
    selectAll.checked = checked > 0 && checked === checks.size;
    selectAll.indeterminate = checked > 0 && checked < checks.size;
    selectAll.disabled = busy || checks.size === 0;
    refresh.disabled = search.disabled = busy;
    clearSelection.disabled = deleteSelected.disabled = busy || chosen.length === 0;
    list.querySelectorAll("[data-delete-file]").forEach((button) => { button.disabled = busy; });
    const bytes = formatBytes(chosen.reduce((total, file) => total + file.bytes, 0));
    summary.textContent = chosen.length
      ? tr(`${chosen.length} de ${files.length} selecionados · ${bytes}`, `${chosen.length} of ${files.length} selected · ${bytes}`)
      : tr(`${files.length} anexos`, `${files.length} attachments`);
  }

  function closePreview() {
    if (!preview) return;
    preview.panel.remove();
    preview.button.setAttribute("aria-expanded", "false");
    preview = null;
  }

  function togglePreview(file, button, row, url) {
    const isOpen = preview?.button === button;
    closePreview();
    if (isOpen) return;
    const panel = document.createElement("div");
    panel.className = "stored-attachment-preview";
    const media = document.createElement(file.previewType.startsWith("image/") ? "img" : "iframe");
    const label = tr(`Prévia de ${file.name}`, `Preview of ${file.name}`);
    if (media.tagName === "IMG") {
      media.alt = label;
      media.onerror = () => {
        panel.textContent = tr("Erro ao carregar a prévia. Tente baixar o arquivo.", "Could not load the preview. Try downloading the file.");
      };
    } else {
      media.title = label;
    }
    media.src = url;
    panel.appendChild(media);
    row.after(panel);
    button.setAttribute("aria-expanded", "true");
    preview = { panel, button };
    panel.scrollIntoView({ block: "nearest" });
  }

  function renderFiles() {
    closePreview();
    checks.clear();
    list.replaceChildren();
    const query = search.value.trim().toLocaleLowerCase();
    const visible = files.filter((file) => file.name.toLocaleLowerCase().includes(query));
    selectLabel.textContent = query ? tr("Selecionar resultados", "Select results") : tr("Selecionar todos", "Select all");
    if (!visible.length) {
      list.textContent = files.length
        ? tr("Nenhum anexo encontrado.", "No matching attachments.")
        : tr("Nenhum anexo armazenado.", "No stored attachments.");
    }
    for (const file of visible) {
      const key = keyOf(file);
      const row = document.createElement("div");
      row.className = "catalog-card stored-attachment";
      const label = document.createElement("label");
      const checkbox = document.createElement("input");
      checkbox.type = "checkbox";
      if (!file.protected) {
        label.appendChild(checkbox);
        checks.set(key, checkbox);
        checkbox.onchange = () => {
          if (checkbox.checked) selected.add(key);
          else selected.delete(key);
          updateControls();
        };
      }
      const details = document.createElement("span");
      const name = document.createElement("strong");
      const size = document.createElement("span");
      name.textContent = file.name;
      size.className = "small-text muted";
      size.textContent = file.protected
        ? `${formatBytes(file.bytes)} · ${tr("Em um rascunho", "In a draft")}`
        : formatBytes(file.bytes);
      details.append(name, size);
      label.appendChild(details);
      row.appendChild(label);

      const actions = document.createElement("div");
      actions.className = "stored-attachments-actions";
      const url = `/api/attachments/file?${new URLSearchParams(identify(file))}`;
      if (file.previewType) {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "btn small";
        button.textContent = tr("Visualizar", "Preview");
        button.setAttribute("aria-label", tr(`Visualizar ${file.name}`, `Preview ${file.name}`));
        button.setAttribute("aria-expanded", "false");
        button.onclick = () => togglePreview(file, button, row, url);
        actions.appendChild(button);
      }
      const download = document.createElement("a");
      download.className = "btn small";
      download.href = `${url}&download=1`;
      download.download = file.name;
      download.textContent = tr("Baixar", "Download");
      download.setAttribute("aria-label", tr(`Baixar ${file.name}`, `Download ${file.name}`));
      actions.appendChild(download);

      if (!file.protected) {
        const remove = document.createElement("button");
        remove.type = "button";
        remove.className = "btn danger small";
        remove.dataset.deleteFile = "";
        remove.textContent = tr("Excluir", "Delete");
        remove.setAttribute("aria-label", tr(`Excluir ${file.name}`, `Delete ${file.name}`));
        remove.onclick = () => removeFiles([file]);
        actions.appendChild(remove);
      }
      row.appendChild(actions);
      list.appendChild(row);
    }
    updateControls();
  }

  async function loadFiles() {
    const data = await client.apiJson("/api/attachments");
    if (!view.isConnected) return;
    files = data.attachments;
    const available = new Set(files.filter((file) => !file.protected).map(keyOf));
    for (const key of selected) {
      if (!available.has(key)) selected.delete(key);
    }
    renderFiles();
  }

  async function refreshFiles() {
    busy = true;
    updateControls();
    message.textContent = tr("Carregando anexos…", "Loading attachments…");
    try {
      await loadFiles();
      message.textContent = "";
    } catch {
      message.textContent = tr("Erro ao carregar anexos.", "Could not load attachments.");
    } finally {
      busy = false;
      updateControls();
    }
  }

  async function removeFiles(items) {
    if (busy || !items.length) return;
    const name = items.length === 1 ? items[0].name : null;
    const bytes = formatBytes(items.reduce((total, file) => total + file.bytes, 0));
    const question = name
      ? tr(`Excluir “${name}” do celular?`, `Delete “${name}” from the phone?`)
      : tr(`Excluir ${items.length} anexos (${bytes}) do celular?`, `Delete ${items.length} attachments (${bytes}) from the phone?`);
    if (!confirm(question)) return;

    busy = true;
    updateControls();
    message.textContent = tr("Excluindo anexos…", "Deleting attachments…");
    try {
      const { deleted } = await client.apiJson("/api/attachments/delete", {
        method: "POST",
        body: JSON.stringify({ attachments: items.map(identify) }),
      });
      const result = tr(`${deleted} de ${items.length} excluídos.`, `Deleted ${deleted} of ${items.length}.`);
      message.textContent = deleted === items.length ? result : `${result} ${tr(
        "Anexos em rascunhos, alterados ou já removidos podem ter sido ignorados.",
        "Attachments in drafts, changed or already removed may have been skipped.",
      )}`;
      if (deleted === items.length) {
        const removed = new Set(items.map(keyOf));
        files = files.filter((file) => !removed.has(keyOf(file)));
        for (const key of removed) selected.delete(key);
        renderFiles();
      }
    } catch (err) {
      message.textContent = err.message === "attachments_busy"
        ? tr("Feche trabalhos e terminais e aguarde operações em andamento antes de tentar novamente.",
          "Close jobs and terminals and wait for ongoing operations before trying again.")
        : tr("Não foi possível confirmar a exclusão.", "Could not confirm deletion.");
    } finally {
      try {
        if (view.isConnected) await loadFiles();
      } catch {
        message.textContent += ` ${tr("Falha ao atualizar a lista.", "Could not refresh the list.")}`;
      }
      busy = false;
      updateControls();
    }
  }

  search.oninput = renderFiles;
  refresh.onclick = refreshFiles;
  selectAll.onchange = () => {
    for (const key of checks.keys()) {
      if (selectAll.checked) selected.add(key);
      else selected.delete(key);
    }
    updateControls();
  };
  clearSelection.onclick = () => {
    selected.clear();
    updateControls();
  };
  deleteSelected.onclick = () => removeFiles(files.filter((file) => selected.has(keyOf(file))));
  renderFiles();
  void refreshFiles();
}
