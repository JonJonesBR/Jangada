// Navegação e editor do projeto no celular.
export function renderProjectFiles(ctx, view, project, goBack) {
  const { client, i18n, dom } = ctx;
  const { tr } = i18n;
  const controls = document.createElement("fieldset");
  controls.className = "project-files";
  const message = document.createElement("div");
  message.className = "muted";
  message.setAttribute("role", "status");
  view.replaceChildren(controls, message);

  let folder = [];
  let page = 0;
  const isOpen = () => view.contains(controls) && dom.modalBody.contains(view)
    && !dom.modalBackdrop.classList.contains("hidden");
  const fallback = tr("Não foi possível concluir a operação.", "Could not complete the operation.");
  const textOnly = tr("O editor aceita arquivos UTF-8 de até 256 KiB.", "The editor supports UTF-8 files up to 256 KiB.");
  const errors = {
    bad_request: tr("Informe um nome de arquivo ou pasta válido.", "Enter a valid file or folder name."),
    file_exists: tr("Já existe um item com esse nome.", "An item with that name already exists."),
    file_changed: tr("O arquivo mudou desde que você o abriu. Reabra para editar a versão atual.", "The file changed since you opened it. Reopen it to edit the current version."),
    folder_busy: tr("O projeto está ocupado. Tente novamente quando a operação terminar.", "The project is busy. Try again when the operation finishes."),
    backup_busy: tr("Há um backup ou uma restauração em andamento.", "A backup or restore is in progress."),
    text_only: textOnly,
    payload_too_large: textOnly,
  };

  const request = (action, fields) => client.apiJson("/api/projects/files", {
    method: "POST",
    body: JSON.stringify({ action, project, path: folder, ...fields }),
  });

  async function run(work) {
    if (!isOpen() || controls.disabled) return;
    controls.disabled = true;
    message.textContent = tr("Carregando…", "Loading…");
    try {
      await work();
      message.textContent = "";
    } catch (error) {
      message.textContent = Object.hasOwn(errors, error.message) ? errors[error.message] : fallback;
    } finally {
      controls.disabled = false;
    }
  }

  function button(parent, text, click, style = "") {
    const item = document.createElement("button");
    item.type = "button";
    item.className = `btn small ${style}`;
    item.textContent = text;
    item.onclick = click;
    parent.appendChild(item);
    return item;
  }

  function actions(parent) {
    const row = document.createElement("div");
    row.className = "catalog-actions";
    parent.appendChild(row);
    return row;
  }

  function showPath(parts) {
    const heading = document.createElement("strong");
    heading.className = "project-entry";
    heading.textContent = [project, ...parts].join("/");
    controls.replaceChildren(heading);
    return actions(controls);
  }

  async function list(path, nextPage = 0) {
    const data = await client.apiJson("/api/projects/files", {
      method: "POST",
      body: JSON.stringify({ action: "list", project, path, page: nextPage }),
    });
    if (!isOpen()) return;
    folder = path;
    page = data.page;
    const toolbar = showPath(folder);
    button(toolbar, tr("Projetos", "Projects"), goBack);
    if (folder.length) {
      button(toolbar, tr("Pasta acima", "Parent folder"), () => run(() => list(folder.slice(0, -1))));
    }
    button(toolbar, tr("Criar arquivo", "Create file"), () => askName(false));
    button(toolbar, tr("Criar pasta", "Create folder"), () => askName(true));

    if (!data.entries.length) {
      const empty = document.createElement("div");
      empty.className = "muted";
      empty.textContent = tr("Pasta vazia.", "Empty folder.");
      controls.appendChild(empty);
    }
    for (const entry of data.entries) {
      const row = document.createElement("div");
      row.className = "setting-row project-file-row";
      button(row, entry.directory ? `📁 ${entry.name}` : entry.name, () => {
        run(() => entry.directory ? list([...folder, entry.name]) : openEditor(entry.name));
      }, "ghost project-file-name");
      const commands = actions(row);
      if (!entry.directory) {
        const download = document.createElement("a");
        download.className = "btn small";
        download.textContent = tr("Baixar", "Download");
        download.href = `/api/projects/files/download?${new URLSearchParams({
          project, path: JSON.stringify(folder), name: entry.name,
        })}`;
        download.download = entry.name;
        commands.appendChild(download);
      }
      button(commands, tr("Renomear", "Rename"), () => askName(entry.directory, entry.name));
      button(commands, tr("Excluir", "Delete"), () => {
        const confirmation = entry.directory
          ? tr(`Excluir “${entry.name}” e todo o conteúdo da pasta?`, `Delete “${entry.name}” and all its contents?`)
          : tr(`Excluir “${entry.name}” permanentemente?`, `Permanently delete “${entry.name}”?`);
        if (confirm(confirmation)) run(() => mutate("delete", { name: entry.name }));
      }, "danger");
      controls.appendChild(row);
    }
    if (page > 0 || data.hasNext) {
      const pagination = actions(controls);
      if (page > 0) button(pagination, tr("Página anterior", "Previous page"), () => run(() => list(folder, page - 1)));
      if (data.hasNext) button(pagination, tr("Próxima página", "Next page"), () => run(() => list(folder, page + 1)));
    }
  }

  async function mutate(action, fields) {
    await request(action, fields);
    if (!isOpen()) return;
    await list(folder, page);
  }

  function askName(directory, original) {
    const label = original
      ? tr("Novo nome", "New name")
      : directory ? tr("Nome da pasta", "Folder name") : tr("Nome do arquivo", "File name");
    const name = prompt(label, original ?? "");
    if (name == null || name === original) return;
    if (!name.trim() || name === "." || name === ".." || name.includes("/") || name.includes("\0")) {
      message.textContent = errors.bad_request;
      return;
    }
    run(() => original ? mutate("rename", { name: original, newName: name }) : mutate("create", { name, directory }));
  }

  async function openEditor(name) {
    const { text: original } = await request("read", { name });
    if (!isOpen()) return;
    const toolbar = showPath([...folder, name]);
    const editor = document.createElement("textarea");
    editor.className = "compact-input project-file-editor";
    editor.setAttribute("aria-label", name);
    editor.spellcheck = false;
    editor.value = original;
    const initialValue = editor.value;
    button(toolbar, tr("Voltar à pasta", "Back to folder"), () => run(() => list(folder, page)));
    button(toolbar, tr("Salvar", "Save"), () => {
      if (editor.value === initialValue) {
        run(() => list(folder, page));
        return;
      }
      // Textarea normaliza quebras de linha. Preserve CRLF em arquivos que usam esse formato.
      const crlf = original.includes("\r\n") && !/[\r\n]/.test(original.replaceAll("\r\n", ""));
      const text = crlf ? editor.value.replaceAll("\n", "\r\n") : editor.value;
      run(() => new TextEncoder().encode(text).length > 256 * 1024
        ? Promise.reject(new Error("text_only"))
        : mutate("save", { name, original, text }));
    }, "primary");
    controls.appendChild(editor);
  }

  const toolbar = showPath(folder);
  button(toolbar, tr("Projetos", "Projects"), goBack);
  button(toolbar, tr("Tentar novamente", "Retry"), () => run(() => list(folder)));
  run(() => list(folder));
}
