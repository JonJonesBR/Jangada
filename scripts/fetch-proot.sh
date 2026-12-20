#!/usr/bin/env bash
# Baixa o proot e as bibliotecas de que ele precisa do repositório oficial
# do Termux e coloca tudo nos assets do app (app/src/main/assets/bootstrap).
# Roda no GitHub Actions antes do build; para compilar localmente, rode
# este script uma vez antes do Gradle.
#
# Uso: scripts/fetch-proot.sh [aarch64|x86_64]   (ou --latest para ver versões novas)
set -euo pipefail

ARCH="${1:-aarch64}"
REPO="https://packages-cf.termux.dev/apt/termux-main"
DEST="app/src/main/assets/bootstrap/$ARCH"
WORK="$(mktemp -d)"
# Os .deb ficam num cache (o CI usa actions/cache): espelho fora do ar não para o build.
CACHE="${PROOT_CACHE:-${XDG_CACHE_HOME:-$HOME/.cache}/jangada-proot}"
STAGE=""
trap 'rm -rf "$WORK" ${STAGE:+"$STAGE"}' EXIT
mkdir -p "$CACHE"

# Versões fixas (arquivo e SHA-256 do repositório do Termux). Assim o mesmo
# commit sempre gera o mesmo proot, e uma atualização do Termux não muda o
# app sem ninguém ver. Para atualizar: rode "scripts/fetch-proot.sh --latest",
# troque as linhas abaixo e faça um commit só disso.
PINS_aarch64=(
  "proot pool/main/p/proot/proot_5.1.107.105_aarch64.deb da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439"
  "libtalloc pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb 556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7"
  "libandroid-shmem pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb 0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6"
)
# Aparelhos x86_64 (Chromebooks, emuladores; os testes no emulador do CI usam este).
PINS_x86_64=(
  "proot pool/main/p/proot/proot_5.1.107.105_x86_64.deb 34ffe5451db21351365202c4932b0713d668628c34aad4a04046fe2dacc9e388"
  "libtalloc pool/main/libt/libtalloc/libtalloc_2.5.0_x86_64.deb b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530"
  "libandroid-shmem pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_x86_64.deb ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797"
)

# Mostra as versões mais novas do índice, no formato das linhas acima.
latest() {
  curl -fsSL --retry 3 --connect-timeout 20 --max-time 300 "$REPO/dists/stable/main/binary-$ARCH/Packages" -o "$WORK/Packages"
  for pkg in proot libtalloc libandroid-shmem; do
    awk -v pkg="$pkg" '
      /^Package: / { cur = substr($0, 10) }
      cur == pkg && /^Filename: / { file = substr($0, 11) }
      cur == pkg && /^SHA256: / { sha = substr($0, 9) }
      END { printf "  \"%s %s %s\"\n", pkg, file, sha }
    ' "$WORK/Packages"
  done
}

fetch() {
  local pkg="$1" file="$2" sha="$3"
  local deb="$CACHE/$pkg-$sha.deb"
  echo "-> $pkg (${file##*/})"
  # O cache só vale com o SHA-256 certo: arquivo corrompido é baixado de novo.
  if [ ! -f "$deb" ] || ! echo "$sha  $deb" | sha256sum -c --quiet - 2>/dev/null; then
    rm -f "$deb"
    if ! curl -fsSL --retry 3 --connect-timeout 20 --max-time 300 "$REPO/$file" -o "$WORK/$pkg.deb"; then
      echo "ERRO: $file não está mais no repositório do Termux." >&2
      echo "Versões atuais (troque os PINS deste script):" >&2
      latest >&2
      exit 1
    fi
    echo "$sha  $WORK/$pkg.deb" | sha256sum -c --quiet -
    mv "$WORK/$pkg.deb" "$deb"
  fi
  dpkg-deb -x "$deb" "$WORK/root"
}

if [ "$ARCH" = "--latest" ]; then
  for ARCH in aarch64 x86_64; do
    echo "PINS_$ARCH=("
    latest
    echo ")"
  done
  exit 0
fi

pins="PINS_$ARCH[@]"
if [ -z "${!pins+x}" ]; then
  echo "ERRO: sem versões fixadas para $ARCH" >&2
  exit 1
fi
for pin in "${!pins}"; do
  # shellcheck disable=SC2086
  fetch $pin
done

PREFIX="$WORK/root/data/data/com.termux/files/usr"
# Monta ao lado e troca só no fim: uma falha no meio não deixa a pasta de assets pela metade.
STAGE="$(dirname "$DEST")/.stage-$$"
rm -rf "$STAGE"
mkdir -p "$STAGE"
cp -L "$PREFIX/bin/proot" "$STAGE/proot"
cp -L "$PREFIX/libexec/proot/loader" "$STAGE/loader"
if [ -f "$PREFIX/libexec/proot/loader32" ]; then
  cp -L "$PREFIX/libexec/proot/loader32" "$STAGE/loader32"
fi

# Copia cada biblioteca que o proot (e as bibliotecas dele) pedem e que não
# fazem parte do próprio Android.
needed() { readelf -d "$1" | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p'; }
queue=("$STAGE/proot")
while [ "${#queue[@]}" -gt 0 ]; do
  current="${queue[0]}"
  queue=("${queue[@]:1}")
  for lib in $(needed "$current"); do
    [ -e "$STAGE/$lib" ] && continue
    if [ -e "$PREFIX/lib/$lib" ]; then
      cp -L "$PREFIX/lib/$lib" "$STAGE/$lib"
      queue+=("$STAGE/$lib")
    fi
  done
done

for lib in $(needed "$STAGE/proot"); do
  case "$lib" in
    libc.so|libdl.so|libm.so|liblog.so) ;;
    *) [ -e "$STAGE/$lib" ] || { echo "ERRO: biblioteca $lib não encontrada" >&2; exit 1; } ;;
  esac
done

# Android 15+ com páginas de 16 KB só carrega ELF de 64 bits cujos PT_LOAD
# têm p_align >= 0x4000; confere proot, loader e bibliotecas antes da troca.
python3 "$(dirname "$0")/check-elf-align.py" "$STAGE"

# Troca atômica: a pasta antiga só sai depois que a nova está completa.
rm -rf "$DEST"
mv "$STAGE" "$DEST"
STAGE=""

echo "Pronto:"
ls -la "$DEST"
