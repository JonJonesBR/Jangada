#!/usr/bin/env bash
# Instala o Codex CLI com download retomável.
#
# O instalador oficial baixa um pacote de ~200 MB. Na rede do celular esse
# download para no meio e não volta: pelo CDN oficial ele desiste em 5
# minutos e, pela página de releases do GitHub, fica pendurado sem limite de
# tempo nem retomada. Aqui o instalador oficial continua sendo quem confere o
# SHA-256 e instala o pacote; só o curl dele é trocado por um que guarda o
# pacote em ~/.cache/jangada/codex e retoma de onde parou, repetindo quando a
# conexão cai.
set -u

installer_url=https://chatgpt.com/codex/install.sh

# Instalação anterior que travou (rede caiu no meio) segura o flock do
# instalador oficial e faz toda tentativa nova esperar em silêncio. Encerra os
# instaladores do Codex e os curls do pacote que estejam rodando há mais de
# 10 minutos (o download em andamento deste script não conta: ele ainda não
# começou). O cache parcial fica e o download retoma dele.
for pid in $(pgrep -f 'codex-package-|\.codex/packages/standalone' 2>/dev/null); do
  [ "$pid" = "$$" ] && continue
  idade=$(ps -o etimes= -p "$pid" 2>/dev/null | tr -d ' ')
  [ -n "$idade" ] && [ "$idade" -gt 600 ] && kill "$pid" 2>/dev/null
done

shim=$(mktemp -d) || exit 1
script=$(mktemp) || exit 1
trap 'rm -rf "$shim" "$script"' EXIT

cat > "$shim/curl" <<'SHIM'
#!/usr/bin/env bash
# curl do instalador do Codex: o pacote grande vem do cache, com retomada.
set -u

# Andamento na língua do app (JANGADA_IDIOMA, ver AgentRecipe).
diz() { if [ "${JANGADA_IDIOMA:-}" = pt ]; then echo "$1"; else echo "$2"; fi; }

for p in /usr/bin/curl /bin/curl /usr/local/bin/curl; do
  [ -x "$p" ] && { real=$p; break; }
done
[ -n "${real:-}" ] || { diz "curl não encontrado." "curl not found." >&2; exit 1; }

# Lê o -o e a URL dos argumentos para saber qual arquivo é o pacote.
url=""
out=""
espera_saida=0
for a in "$@"; do
  if [ "$espera_saida" = 1 ]; then out=$a; espera_saida=0; continue; fi
  case "$a" in
    -o|--output) espera_saida=1 ;;
    -o?*) out=${a#-o} ;;
    --output=*) out=${a#--output=} ;;
    http://*|https://*) url=$a ;;
  esac
done

# Qualquer outra URL (versão, soma SHA-256, instalador) segue direto.
case "$url" in
  */codex-package-*.tar.gz|*/codex-package-*.tgz) ;;
  *) exec "$real" "$@" ;;
esac
[ -n "$out" ] || exec "$real" --connect-timeout 20 --max-time 900 --speed-limit 1000 --speed-time 90 "$@"

cache=$HOME/.cache/jangada/codex
nome=${url##*/}
guardado=$cache/$nome
parcial=$cache/$nome.parcial
mkdir -p "$cache" || exit 1

if [ ! -f "$guardado" ]; then
  tentativa=0
  while :; do
    tentativa=$((tentativa + 1))
    if [ "$tentativa" -gt 120 ]; then
      diz "O download do Codex falhou $((tentativa - 1)) vezes." "The Codex download failed $((tentativa - 1)) times." >&2
      exit 1
    fi
    baixado=$(stat -c %s "$parcial" 2>/dev/null || echo 0)
    diz "Pacote do Codex: $((baixado / 1048576)) MB baixados (tentativa $tentativa)." "Codex package: $((baixado / 1048576)) MB downloaded (attempt $tentativa)."
    # Dez minutos por tentativa: o download continua de onde parou e o app
    # mostra o progresso pelo menos a cada dez minutos.
    "$real" -fsSL --connect-timeout 20 --max-time 600 --retry 5 --retry-delay 5 \
      --speed-limit 2000 --speed-time 90 -C - "$url" -o "$parcial"
    codigo=$?
    case "$codigo" in
      0) mv -f "$parcial" "$guardado" || exit 1; break ;;
      33) rm -f "$parcial" ;;   # o servidor não aceitou retomar: recomeça do zero
      22)
        if [ -s "$parcial" ]; then
          rm -f "$parcial"       # HTTP 416 com parcial antigo/maior: limpa e tenta do zero uma vez
        else
          rm -f "$parcial"
          exit 22                # HTTP 4xx sem parcial (ex.: 404): repetir não resolve
        fi
        ;;
      *) sleep 5 ;;
    esac
  done
fi

# Link em vez de cópia: o instalador apaga a pasta temporária dele, não o cache.
ln -f "$guardado" "$out" 2>/dev/null || cp -f "$guardado" "$out" || exit 1
printf '%s\n' "$guardado" > "$JANGADA_CODEX_USED_FILE" || exit 1
SHIM
chmod 755 "$shim/curl" || exit 1

# O instalador em si é pequeno; o "sh" abaixo é que roda com o curl do cache.
curl -fsSL --connect-timeout 20 --retry 3 --speed-limit 1000 --speed-time 60 "$installer_url" -o "$script" || exit 1

usado=$shim/pacote-usado
: > "$usado"
JANGADA_CODEX_USED_FILE="$usado" PATH="$shim:$PATH" sh "$script"
codigo=$?
# O pacote completo já foi usado. Downloads interrompidos ficam no .parcial.
pacote=$(cat "$usado")
[ -z "$pacote" ] || rm -f -- "$pacote"
exit "$codigo"
