#!/usr/bin/env python3
"""Diagnóstico no Debian do Jangada. Execute com python3 scripts/check-agents.py."""

import argparse
from contextlib import suppress
import json
import os
from pathlib import Path
import re
import selectors
import shlex
import shutil
import signal
import subprocess
import sys
import time
from urllib.parse import quote
from urllib.request import urlopen

RECIPES = Path(__file__).resolve().parents[1] / "app/src/main/assets/agents"
VERSION = re.compile(r"\d+\.\d+\.\d+")
TIMEOUT = 60


def stop(process):
    with suppress(ProcessLookupError):
        os.killpg(process.pid, signal.SIGKILL)
    process.wait()


def version(command):
    with subprocess.Popen(
        [command, "--version"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, start_new_session=True,
    ) as process:
        try:
            stdout, stderr = process.communicate(timeout=TIMEOUT)
        except subprocess.TimeoutExpired:
            stop(process)
            return None, "tempo esgotado"
        if process.returncode:
            return None, f"saída {process.returncode}"
        match = VERSION.search((stdout or stderr).decode(errors="replace"))
        return (match[0], None) if match else (None, "versão ilegível")


def acp(command):
    args = shlex.split(command)
    if not shutil.which(args[0]):
        return f"{args[0]} ausente"
    with subprocess.Popen(
        args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        start_new_session=True,
    ) as process, selectors.DefaultSelector() as selector:
        try:
            request = {
                "jsonrpc": "2.0", "id": 1, "method": "initialize",
                "params": {"protocolVersion": 1, "clientCapabilities": {}},
            }
            process.stdin.write(json.dumps(request).encode() + b"\n")
            process.stdin.flush()
            selector.register(process.stdout, selectors.EVENT_READ)
            deadline = time.monotonic() + TIMEOUT
            pending = b""
            while time.monotonic() < deadline and selector.select(max(0, deadline - time.monotonic())):
                chunk = os.read(process.stdout.fileno(), 16384)
                if not chunk:
                    return "encerrou antes de responder"
                *lines, pending = (pending + chunk).split(b"\n")
                for line in lines:
                    try:
                        response = json.loads(line)
                    except (ValueError, UnicodeError):
                        continue
                    if isinstance(response, dict) and response.get("id") == 1:
                        result = response.get("result") or {}
                        if isinstance(result, dict) and result.get("protocolVersion") == 1:
                            return None
                        return "inicialização rejeitada ou protocolo incompatível"
            return "tempo esgotado"
        except BrokenPipeError:
            return "encerrou antes de receber a solicitação"
        finally:
            stop(process)


def latest_on_npm(package, installed):
    try:
        with urlopen(f"https://registry.npmjs.org/{quote(package, safe='')}/latest", timeout=15) as response:
            latest = json.load(response)["version"]
        if not VERSION.fullmatch(latest):
            return f"npm latest {latest} (comparação indisponível)"
    except (OSError, ValueError, KeyError):
        return "npm indisponível"
    newer = tuple(map(int, latest.split("."))) > tuple(map(int, installed.split(".")))
    return f"npm latest {latest}" + (" (mais nova)" if newer else "")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--npm", action="store_true", help="consulta a tag latest no npm")
    parser.add_argument("agents", nargs="*", help="IDs a verificar (padrão: todos)")
    options = parser.parse_args()
    recipes = [json.loads(path.read_text()) for path in RECIPES.glob("*.json")]
    unknown = set(options.agents) - {recipe["id"] for recipe in recipes}
    if unknown:
        parser.error("IDs desconhecidos: " + ", ".join(sorted(unknown)))
    failed = False
    for recipe in sorted(recipes, key=lambda entry: entry["order"]):
        agent = recipe["id"]
        if options.agents and agent not in options.agents:
            continue
        command = shutil.which(recipe["command"])
        installed = None
        details = []
        if command:
            try:
                installed, error = version(command)
            except OSError as exc:
                error = exc.strerror
            details.append(f"CLI {installed or error} ({command})")
        else:
            details.append("CLI ausente")
        failed |= installed is None

        spec = recipe.get("acp")
        scripts = {"install": recipe["install"], "update": recipe.get("update") or recipe["install"]}
        if spec and spec.get("install"):
            scripts["install ACP"] = spec["install"]
        for field, steps in scripts.items():
            syntax = subprocess.run(["bash", "-n"], input=steps, text=True, capture_output=True)
            failed |= syntax.returncode != 0
            details.append(f"{field}: sintaxe " + ("OK" if syntax.returncode == 0 else "inválida"))

        if command and spec:
            try:
                error = acp(spec["command"])
            except OSError as exc:
                error = exc.strerror
            failed |= error is not None
            details.append(f"ACP: {error or 'OK'}")

        if options.npm and installed:
            package = recipe.get("npm")
            details.append(latest_on_npm(package, installed) if package else "sem versão de referência no npm")
        print(f"{agent}: " + " | ".join(details), flush=True)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
