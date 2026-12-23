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
  # TEMPORÁRIO: imagens no log.
  python3 -m pip install -q pillow
  for f in "$OUT"/capturas/*.png; do n=$(basename "$f" .png); python3 -c "from PIL import Image;import sys;Image.open(sys.argv[1]).convert('RGB').quantize(128).save('/tmp/x.png',optimize=True)" "$f"; echo "IMG-INICIO $n"; base64 -w 3000 /tmp/x.png | sed 's/^/IMG /'; echo "IMG-FIM $n"; done
  exit 0
fi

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
