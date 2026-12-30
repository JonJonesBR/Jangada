#!/usr/bin/env bash
# Roda o CI do GitHub e imprime só o resumo das falhas (o log completo fica num arquivo).
#   ci.sh                  dispara o build.yml no branch atual e espera
#   ci.sh emulador [args]  dispara o ui-tests.yml (ex.: -f classe=ChatTest)
#   ci.sh ver <run>        espera uma execução já em andamento (ex.: a da main)
#   ci.sh falhas [run]     resume as falhas da execução (padrão: última que falhou no branch)
#   ci.sh local            testes web, scripts Linux e receitas, sem compilar
# CI_LINHAS limita as linhas do resumo (padrão 60).
set -uo pipefail
LINHAS=${CI_LINHAS:-60}
TMP=${TMPDIR:-/tmp}
cd "$(dirname "$0")/.." || exit 2

erro() { echo "ERRO: $*" >&2; exit 2; }

# Fica com o que explica a falha: compilação, testes, lint, detekt, node e o passo que quebrou.
filtrar() {
  sed -E $'s/^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z //; s/\x1b\\[[0-9;]*m//g' "$1" | awk '
    # pilha: só a mensagem e as primeiras linhas do próprio app
    / FAILED *$/ && !/^> Task/ { print; ctx=8; q=0; next }
    ctx>0 { ctx--; if ($0=="") ctx=0; else if ($0 !~ /^[ \t]+at / || ($0 ~ /jonjonesbr|\*\*\*/ && q++<3)) print; next }
    /^\* What went wrong/ { w=6 }
    w>0 { w--; if ($0!="") print; next }
    /^e: |^> Task .* FAILED|##\[error\]|tests completed|^not ok|^# fail [1-9]|Lint found|[^ ]+\.(kt|xml|kts):[0-9]+(:[0-9]+)?: (Error|error)|\.kt:[0-9]+:[0-9]+: .*\[[A-Za-z]+\]$|failed: There w|INSTRUMENTATION_FAILED|Process crashed|FAILURES!!!/ { print }
  ' | awk 'length>0 { if (length>240) $0=substr($0,1,240) "…"; if (!v[$0]++ || /^[ \t]+at /) print }'
}

falhas() {
  local run=$1 jobs j log out
  jobs=$(gh run view "$run" --json jobs -q '.jobs[] | select(.conclusion=="failure") | "\(.databaseId) \(.name): \([.steps[] | select(.conclusion=="failure") | .name] | join(", "))"') || erro "não li a execução $run"
  [ -n "$jobs" ] || { echo "run $run: nenhum job com falha"; return 0; }
  while read -r j resto; do
    log="$TMP/ci-$run-$j.log"
    gh api "repos/{owner}/{repo}/actions/jobs/$j/logs" > "$log" 2>/dev/null || erro "log do job $j indisponível"
    echo "== run $run · $resto"
    out=$(filtrar "$log")
    [ -n "$out" ] || out=$(tail -n 25 "$log" | cut -c30-240)
    printf '%s\n' "$out" | awk -v n="$LINHAS" 'NR<=n'
    echo "(log completo: $log; procure com rg, não o imprima)"
  done <<< "$jobs"
}

esperar() {
  # a saída do watch tem dezenas de KB: vale só o resultado
  gh run watch "$1" --exit-status --interval 30 > /dev/null 2>&1
  local c
  c=$(gh run view "$1" --json status,conclusion -q '.status + " " + .conclusion') || erro "não li a execução $1"
  case "$c" in
    "completed success") echo "run $1: verde" ;;
    completed*) falhas "$1"; return 1 ;;
    *) erro "run $1 ainda está '$c' (o acompanhamento caiu); repita: ci.sh ver $1" ;;
  esac
}

disparar() {
  local wf=$1; shift
  local b ant id novo=
  b=$(git branch --show-current)
  [ -n "$b" ] || erro "HEAD solto"
  [ "$(git rev-parse HEAD)" = "$(git ls-remote origin "refs/heads/$b" | cut -f1)" ] || erro "faça push de $b antes (o remoto está diferente)"
  ant=$(gh run list --workflow "$wf" --branch "$b" --limit 1 --json databaseId -q '.[0].databaseId')
  gh workflow run "$wf" --ref "$b" "$@" > /dev/null || erro "não disparou $wf"
  # logo após o disparo o run list ainda devolve a execução anterior (falso verde)
  for _ in $(seq 30); do
    id=$(gh run list --workflow "$wf" --branch "$b" --limit 1 --json databaseId -q '.[0].databaseId')
    [ -n "$id" ] && [ "$id" != "$ant" ] && { novo=$id; break; }
    sleep 2
  done
  [ -n "$novo" ] || erro "nenhuma execução nova em 60 s"
  esperar "$novo"
}

local_() {
  local ruim=0 f out
  if command -v node > /dev/null; then
    out=$(node --test web-test/*.test.mjs 2>&1) || { ruim=1; printf '%s\n' "$out" | grep -E -A8 '^ *(not ok|✖)' | head -n "$LINHAS"; }
    out=$(node --check app/src/main/assets/linux/agy-chop-hook.mjs 2>&1) || { ruim=1; echo "$out"; }
    out=$(node scripts/test-output-limit.mjs 2>&1) || { ruim=1; echo "$out"; }
  else echo "node ausente: testes web e scripts .mjs não rodaram"; fi
  for f in app/src/main/assets/linux/jangada-agent app/src/main/assets/linux/jangada-call app/src/main/assets/linux/tool-env.sh; do
    out=$(sh -n "$f" 2>&1) || { ruim=1; echo "$out"; }
  done
  for f in scripts/*.sh app/src/main/assets/linux/codex-install.sh app/src/main/assets/linux/ensure-chop.sh app/src/main/assets/linux/agy-plugins.sh app/src/main/assets/linux/jangada-pontos; do
    out=$(bash -n "$f" 2>&1) || { ruim=1; echo "$out"; }
  done
  # só valida o JSON: o check-agents.py abre os agentes instalados (pesado no celular)
  for f in app/src/main/assets/agents/*.json; do out=$(python3 -I -m json.tool "$f" 2>&1 >/dev/null) || { ruim=1; echo "$f: $out"; }; done
  [ $ruim = 0 ] && echo "local: verde (web, scripts Linux, sintaxe, receitas)"
  return $ruim
}

case "${1:-build}" in
  build) disparar build.yml ;;
  emulador) shift; disparar ui-tests.yml "$@" ;;
  ver) [ -n "${2:-}" ] || erro "uso: ci.sh ver <run>"; esperar "$2" ;;
  falhas)
    run=${2:-$(gh run list --branch "$(git branch --show-current)" --status failure --limit 1 --json databaseId -q '.[0].databaseId')}
    [ -n "$run" ] || { echo "nenhuma falha neste branch"; exit 0; }
    falhas "$run" ;;
  local) local_ ;;
  *) sed -n '2,9p' "$0"; exit 2 ;;
esac
