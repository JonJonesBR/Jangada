#!/usr/bin/env bash
# Roda os testes do emulador (chamado pelo ui-tests.yml, já dentro do emulador).
# Uso: ui-tests-emulador.sh <debug|minificado|ambos> <capturas:true|false> [classe]
set -u
VARIANTE="${1:-debug}"; CAPTURAS="${2:-false}"; CLASSE="${3:-}"
OUT=app/build/reports/androidTests
mkdir -p "$OUT"

if [ "$CAPTURAS" = "true" ]; then
  ./gradlew --no-daemon :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=io.github.jonjonesbr.jangada.ui.ReadmeShotsTest \
    -Pandroid.testInstrumentationRunnerArguments.capturas=true || exit 1
  adb pull /data/local/tmp/jangada-capturas "$OUT/capturas"
  exit 0
fi

# O aviso "não está respondendo" do lançador do emulador (lento no Android 15) cobria a tela testada.
# Sem o aviso, um app travado é encerrado: se for o Jangada, a suíte falha do mesmo jeito.
adb shell settings put global hide_error_dialogs 1
# O sistema só relê esse ajuste quando a configuração da tela muda: mexe na fonte e volta.
adb shell settings put system font_scale 1.05; sleep 2
adb shell settings put system font_scale 1.0; sleep 2

ARGS=()
[ -n "$CLASSE" ] && ARGS+=("-Pandroid.testInstrumentationRunnerArguments.class=$CLASSE")

rodar() { # $1 = nome (debug|minificado), resto = argumentos do gradle
  local nome="$1"; shift
  echo "=== Testes no APK $nome ==="
  # Cada variante começa com o emulador limpo do app: desinstala o que a anterior deixou.
  adb uninstall io.github.jonjonesbr.jangada >/dev/null 2>&1
  adb uninstall io.github.jonjonesbr.jangada.test >/dev/null 2>&1
  if ! timeout "$LIMITE" ./gradlew --no-daemon "$@" "${ARGS[@]}"; then
    mkdir -p "$OUT/$nome"
    adb logcat -d > "$OUT/$nome/logcat.txt"
    adb pull /data/local/tmp/jangada-falhas "$OUT/$nome/telas" || true
    return 1
  fi
}

# Limite por variante: um teste preso não pode gastar a hora inteira do job sem deixar o logcat.
LIMITE=40m; [ -n "$CLASSE" ] && LIMITE=15m

falhou=0
case "$VARIANTE" in
  debug|ambos) rodar debug :app:connectedDebugAndroidTest || falhou=1 ;;
esac
case "$VARIANTE" in
  minificado|ambos) rodar minificado -PtestarMinificado :app:connectedMinifiedAndroidTest || falhou=1 ;;
esac

# Na tag, o APK publicado (R8 + chave de release) tem de instalar e abrir: a suíte roda no build
# minificado com a chave de debug, então só este passo vê a assinatura e o R8 da release.
if [ -n "${APK_ASSINADO:-}" ] && [ -f "$APK_ASSINADO" ]; then
  echo "=== APK assinado: instala e abre ==="
  adb uninstall io.github.jonjonesbr.jangada >/dev/null 2>&1
  adb uninstall io.github.jonjonesbr.jangada.test >/dev/null 2>&1
  if ! adb install -r "$APK_ASSINADO"; then
    echo "o APK assinado não instalou"
    falhou=1
  else
    adb logcat -c
    if ! adb shell am start -W -n io.github.jonjonesbr.jangada/.HomeActivity 2>&1 | tee "$OUT/assinado-start.txt" | grep -q "Status: ok"; then
      adb logcat -d > "$OUT/assinado-logcat.txt"
      echo "o APK assinado não abriu"
      falhou=1
    else
      sleep 8
      if ! adb shell pidof io.github.jonjonesbr.jangada >/dev/null || adb logcat -d -s AndroidRuntime:E | grep -q "FATAL EXCEPTION"; then
        adb logcat -d > "$OUT/assinado-logcat.txt"
        echo "o APK assinado abriu e caiu"
        falhou=1
      else
        echo "APK assinado abriu."
      fi
    fi
  fi
fi
exit $falhou
