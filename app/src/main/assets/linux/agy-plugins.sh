#!/usr/bin/env bash
# Instala os plugins extras do Antigravity em commits fixos. São um complemento: se um deles
# falhar (repositório fora do ar, por exemplo), avisa e segue, e o agente continua instalado.
set -u

# Andamento na língua do app (JANGADA_IDIOMA, ver AgentRecipe).
diz() { if [ "${JANGADA_IDIOMA:-}" = pt ]; then echo "$1"; else echo "$2"; fi; }

PATH="$HOME/.local/bin:$PATH"
base="$HOME/.local/share/jangada/agy-plugins"

# Baixa só o commit pedido; o git confere o conteúdo pelo próprio hash.
fetch() {
  local dir=$1 url=$2 commit=$3
  if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null)" = "$commit" ]; then return 0; fi
  rm -rf "$dir.novo" && mkdir -p "$dir.novo" &&
    git -C "$dir.novo" init -q &&
    GIT_TERMINAL_PROMPT=0 timeout -k 5 120 git -C "$dir.novo" fetch -q --depth 1 "$url" "$commit" &&
    git -C "$dir.novo" -c advice.detachedHead=false checkout -q FETCH_HEAD &&
    rm -rf "$dir" && mv "$dir.novo" "$dir"
}

while read -r name repo commit; do
  [ -n "$name" ] || continue
  if ! { fetch "$base/$name" "https://github.com/$repo" "$commit" && agy plugin install "$base/$name" </dev/null; }; then
    rm -rf "$base/$name.novo"
    diz "Plugin extra não instalado: $name (o Antigravity funciona sem ele)" "Extra plugin not installed: $name (Antigravity works without it)" >&2
  fi
done <<'PLUGINS'
context-mode Domush/antigravity-plugin-context-mode 04c3bf625dd03381cfabbee31121c5f671acb36e
PLUGINS

# Instalações antigas podem ter o mesmo plugin com o nome do repositório: fica só um.
plugins="$HOME/.gemini/config/plugins"
if [ -d "$plugins/context-mode" ] && [ -d "$plugins/antigravity-plugin-context-mode" ]; then
  agy plugin uninstall antigravity-plugin-context-mode </dev/null || true
  rm -rf "$HOME/.gemini/antigravity-cli/mcp/antigravity-plugin-context-mode_context-mode"
fi
# Plugins de painel lateral do app desktop (sem efeito no CLI) instalados por versões antigas:
# remove para não injetar skills inúteis no prompt do agente. Só sai o que o app instalou (a cópia
# dele fica em $base): um plugin da própria pessoa com o mesmo nome continua.
for old in context usage; do
  [ -d "$base/$old" ] && [ ! -L "$base/$old" ] || continue
  if [ -d "$plugins/$old" ] && [ ! -L "$plugins/$old" ]; then
    agy plugin uninstall "$old" </dev/null || true
    rm -rf "$plugins/$old"
  fi
  rm -rf "$base/$old"
done
exit 0
