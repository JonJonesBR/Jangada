#!/usr/bin/env bash
set -euo pipefail

fetch() {
    curl -fsSL --connect-timeout 20 --max-time 90 --retry 2 "$@"
}

version=$(fetch https://registry.npmjs.org/@qwen-code/qwen-code/latest |
    grep -oE '"version"[[:space:]]*:[[:space:]]*"[0-9]+\.[0-9]+\.[0-9]+"' |
    sed -n '1s/[^0-9.]//gp')
[[ -n "$version" ]] || { echo 'Qwen Code: versão mais recente indisponível.' >&2; exit 1; }

case "$(uname -m)" in
    aarch64|arm64) arch=arm64 ;;
    x86_64|amd64) arch=x64 ;;
    *) echo 'Qwen Code: arquitetura sem pacote standalone.' >&2; exit 1 ;;
esac

base="https://github.com/QwenLM/qwen-code/releases/download/v$version"
archive="qwen-code-linux-$arch.tar.gz"
cache_root="${XDG_CACHE_HOME:-$HOME/.cache}/jangada/qwen"
cache="$cache_root/v$version/$arch"
mkdir -p "$cache"
exec 9>"$cache_root/lock"
flock 9

installer=$(mktemp)
trap 'rm -f "$installer"' EXIT
fetch https://qwen-code-assets.oss-cn-hangzhou.aliyuncs.com/installation/install-qwen-standalone.sh -o "$installer"
fetch "$base/SHA256SUMS" -o "$cache/SHA256SUMS"
expected=$(awk -v archive="$archive" '$2 == archive || $2 == "*" archive { print $1; exit }' "$cache/SHA256SUMS")
[[ "$expected" =~ ^[a-fA-F0-9]{64}$ ]] || { echo 'Qwen Code: checksum oficial indisponível.' >&2; exit 1; }

if [[ ! -f "$cache/$archive" ]]; then
    partial="$cache/$archive.partial"
    for attempt in {1..6}; do
        echo "Qwen Code $version: download $attempt/6 ($(stat -c %s "$partial" 2>/dev/null || echo 0) bytes guardados)."
        if curl -fsSL --connect-timeout 20 --max-time 150 --speed-limit 1000 --speed-time 45 \
                --continue-at - "$base/$archive" -o "$partial"; then
            mv -f "$partial" "$cache/$archive"
            break
        else
            case "$?" in
                33) rm -f "$partial" ;;
                22) exit 1 ;;
            esac
        fi
    done
fi
[[ -f "$cache/$archive" ]] || { echo 'Qwen Code: download interrompido. Tente atualizar novamente para retomar.' >&2; exit 1; }

actual=$(sha256sum "$cache/$archive")
if [[ "${actual%% *}" != "$expected" ]]; then
    rm -f "$cache/$archive"
    echo 'Qwen Code: checksum do pacote inválido.' >&2
    exit 1
fi

bash "$installer" --method standalone --version "$version" --archive "$cache/$archive"
qwen_bin="${QWEN_INSTALL_BIN_DIR:-${QWEN_INSTALL_ROOT:-$HOME/.local}/bin}/qwen"
installed=$("$qwen_bin" --version)
if [[ "$installed" != "$version" ]]; then
    echo "Qwen Code: instalada $installed, esperada $version." >&2
    exit 1
fi
rm -f "$cache/$archive"
echo "Qwen Code $installed"
