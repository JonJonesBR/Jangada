#!/usr/bin/env python3
"""Confere se os binários ELF de 64 bits têm todo PT_LOAD alinhado para páginas de 16 KB.

O Android 15+ com páginas de 16 KB só carrega ELF de 64 bits cujos segmentos
PT_LOAD tenham p_align >= 0x4000 (16384). Os ELF de 32 bits (loader32) usam
páginas de 4 KB e ficam fora da conferência.
Uso: scripts/check-elf-align.py ARQUIVO...
"""

import os
import struct
import sys

MIN_ALIGN = 0x4000
PT_LOAD = 1
ELFCLASS64 = 2
ELFDATA2MSB = 2
EHDR64_SIZE = 64
PHDR64_SIZE = 56


def load_paths(args):
    for arg in args:
        if os.path.isdir(arg):
            for root, dirs, files in os.walk(arg):
                dirs.sort()
                for name in sorted(files):
                    path = os.path.join(root, name)
                    if os.path.isfile(path):
                        yield path
        else:
            yield arg


def check(path):
    """Devolve [(índice, alinhamento)] dos PT_LOAD abaixo de 16 KB, ou None se não for ELF."""
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 16 or data[:4] != b"\x7fELF":
        return None
    if data[4] != ELFCLASS64:
        return []
    if len(data) < EHDR64_SIZE:
        raise ValueError("cabeçalho ELF truncado")
    endian = ">" if data[5] == ELFDATA2MSB else "<"
    e_phoff = struct.unpack_from(endian + "Q", data, 0x20)[0]
    e_phentsize, e_phnum = struct.unpack_from(endian + "HH", data, 0x36)
    if e_phentsize < PHDR64_SIZE:
        raise ValueError(f"tamanho de program header inválido: {e_phentsize}")
    bad = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if off + PHDR64_SIZE > len(data):
            raise ValueError("program headers truncados")
        if struct.unpack_from(endian + "I", data, off)[0] != PT_LOAD:
            continue
        align = struct.unpack_from(endian + "Q", data, off + 0x30)[0]
        if align < MIN_ALIGN:
            bad.append((i, align))
    return bad


def main(args):
    errors = []
    for path in load_paths(args):
        try:
            bad = check(path)
        except (OSError, ValueError) as exc:
            errors.append(f"  {path}: não consegui ler: {exc}")
            continue
        if bad is None:
            continue
        for i, align in bad:
            errors.append(f"  {path}: PT_LOAD #{i} com p_align=0x{align:x}")
    if errors:
        print(
            "ERRO: ELF de 64 bits com segmento PT_LOAD desalinhado para páginas de 16 KB"
            " (mínimo 0x4000):",
            file=sys.stderr,
        )
        for line in errors:
            print(line, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Uso: check-elf-align.py ARQUIVO...", file=sys.stderr)
        sys.exit(2)
    sys.exit(main(sys.argv[1:]))
