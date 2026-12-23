# Contribuir com o Jangada

*[English below](#english)*

Este guia é para quem desenvolve o Jangada. Para usar o app, veja o [README](../README.pt-BR.md).

## Adicionar um agente

Cada agente é um arquivo JSON em [`app/src/main/assets/agents/`](../app/src/main/assets/agents). Para incluir um novo, copie um dos existentes e mande um pull request:

```json
{
  "id": "meu-agente",
  "order": 110,
  "name": "Meu Agente",
  "vendor": "Quem faz",
  "command": "meuagente",
  "install": "curl -fsSL https://exemplo.com/install.sh | bash",
  "update": "meuagente update",
  "uninstall": "rm -rf ~/.meuagente/versions",
  "requires": ["nodejs", "npm"],
  "homepage": "https://exemplo.com",
  "npm": "meu-agente",
  "acp": { "command": "meuagente acp" },
  "description": { "pt": "O que ele faz.", "en": "What it does." },
  "note": { "pt": "Aviso opcional.", "en": "Optional note." }
}
```

- `command` abre o agente; o app usa esse nome para saber se ele está instalado.
- `install` roda dentro do Debian; `requires` instala pacotes do Debian antes.
- `update` e `uninstall` são opcionais (sem `update`, atualizar repete a instalação; o app sempre apaga o comando do agente ao desinstalar). `uninstall` remove o programa (pastas de versões, ambiente Python, pacote npm), nunca as configurações e os logins: quem reinstala volta como estava.
- `npm` é opcional: o pacote no npm, usado só para descobrir a versão mais nova.
- `size` é opcional: caminhos (a partir da home do Debian, sem `~/`) que também contam no espaço do agente, além da pasta do comando. Só para quem guarda arquivos fora da pasta de instalação, como o Freebuff, que baixa o binário para `~/.config/manicode` na primeira execução.
- `acp` é opcional: como abrir o agente no modo [ACP](https://agentclientprotocol.com) para ter chat no app. Com adaptador separado: `{ "command": "pi-acp", "bin": "pi-acp", "install": "npm i -g pi-acp", "requires": ["nodejs", "npm"] }`.
- `chat` é opcional (padrão `false`): `true` diz que o agente tem chat próprio no app, pelo protocolo dele. Hoje só o Claude Code usa (`"chat": true` no `claude-code.json`), e o app escolhe esse chat pelo id `claude-code`. Os demais agentes ganham chat pelo `acp`; um agente novo precisa de `acp` para ter chat, e `chat: true` sozinho não basta.
- `instructions` é opcional: onde o agente lê as instruções globais dele. O app grava nele o bloco de orientação sobre a memória do celular (ajuste "Orientar os agentes sobre a memória", ligado por padrão). `files` são os candidatos na ordem de precedência do agente: o bloco vai no primeiro com texto do usuário (um arquivo só com o bloco não conta, para não esconder o do usuário) e sai dos outros candidatos. `create` é o arquivo a criar quando nenhum existe (sem ele, o app só mantém o bloco nos arquivos que já existem). `blockedBy` são arquivos que, se existirem, impedem a criação (ex.: o OpenCode lê o `~/.claude/CLAUDE.md` quando não há `AGENTS.md` próprio). Caminhos começam com `~/` ou `/` (a raiz do Debian) e não podem ter `..`. Um campo inválido vira ausente. Ver `AgentInstructions` no código. Agente sem arquivo global próprio não tem o campo.
  Exemplo: `"instructions": { "files": ["~/.codex/AGENTS.override.md", "~/.codex/AGENTS.md"], "create": "~/.codex/AGENTS.md" }`.

**Checagem semanal:** o workflow `.github/workflows/recipes.yml` (toda segunda, às 06:00 UTC, e também pelo botão no GitHub) confere se os endereços https do campo `install` de todas as receitas ainda respondem. Ele não baixa nem executa nada. Se algum não responde, o workflow falha e o GitHub avisa o dono do repositório por e-mail. `update`, `uninstall` e `npm` ficam de fora dessa checagem.

## Sandbox do Codex nas chamadas entre agentes

O `jangada-call` verifica o sandbox da CLI antes de delegar ao Codex. Revisão e planejamento usam `read-only`. Implementação usa `workspace-write`. Se o teste falhar, o Jangada encerra a chamada antes de iniciar um turno do Codex. O uso interativo no chat ou terminal continua disponível, com possível aprovação manual para comandos afetados. A falha de isolamento dos sockets no Android com Debian em PRoot está registrada no [repositório do Codex](https://github.com/openai/codex/issues/47402).

## Compilar

Cada push na `main` gera o APK pelo GitHub Actions (`.github/workflows/build.yml`). Para compilar localmente: JDK 17 e Android SDK com NDK. O Gradle 8.11.1 já vem com o projeto (`./gradlew`).

```
bash scripts/fetch-proot.sh aarch64
./gradlew :app:assembleRelease
```

Para APKs assinados num fork, crie os secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` e `KEY_PASSWORD`; sem eles, o build usa a chave de debug.

## Publicar uma versão

1. Suba `versionCode` e `versionName` em `app/build.gradle.kts`.
2. Crie `fastlane/metadata/android/pt-BR/changelogs/<versionCode>.txt` e `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, e atualize o `CHANGELOG.md`.
3. Crie a tag: `git tag vX.Y.Z && git push origin vX.Y.Z`.

O workflow só publica a tag se o número bater com o `versionName`, se os dois changelogs existirem e se o APK for assinado com a chave do projeto. As notas da versão saem dos dois changelogs (pt-BR e en-US).

---

## English

This guide is for developers of Jangada. To use the app, see the [README](../README.md).

## Adding an agent

Each agent is a JSON file in [`app/src/main/assets/agents/`](../app/src/main/assets/agents). To add one, copy an existing file and open a pull request:

```json
{
  "id": "my-agent",
  "order": 110,
  "name": "My Agent",
  "vendor": "Who makes it",
  "command": "myagent",
  "install": "curl -fsSL https://example.com/install.sh | bash",
  "update": "myagent update",
  "uninstall": "rm -rf ~/.myagent/versions",
  "requires": ["nodejs", "npm"],
  "homepage": "https://example.com",
  "npm": "my-agent",
  "acp": { "command": "myagent acp" },
  "description": { "pt": "O que ele faz.", "en": "What it does." },
  "note": { "pt": "Aviso opcional.", "en": "Optional note." }
}
```

- `command` opens the agent; the app uses this name to know whether it is installed.
- `install` runs inside Debian; `requires` installs Debian packages first.
- `update` and `uninstall` are optional (without `update`, updating reruns the install; the app always deletes the agent command when uninstalling). `uninstall` removes the program (version folders, Python environment, npm package), never settings and logins, so a reinstall picks up where it left off.
- `npm` is optional: the npm package, used only to find the latest version.
- `acp` is optional: how to open the agent in [ACP](https://agentclientprotocol.com) mode to get chat in the app. With a separate adapter: `{ "command": "pi-acp", "bin": "pi-acp", "install": "npm i -g pi-acp", "requires": ["nodejs", "npm"] }`.
- `chat` is optional (default `false`): `true` says the agent has its own chat in the app, through its own protocol. Today only Claude Code uses it (`"chat": true` in `claude-code.json`), and the app picks that chat by the `claude-code` id. The other agents get chat through `acp`; a new agent needs `acp` to have chat, and `chat: true` alone is not enough.
- `instructions` is optional: where the agent reads its global instructions. The app writes the phone memory guidance block there (setting "Guide agents about memory", on by default). `files` are the candidates in the agent's precedence order: the block goes into the first one with user text (a file holding only the block does not count, so it never hides the user's) and is removed from the other candidates. `create` is the file to create when none exists (without it, the app only keeps the block in files that already exist). `blockedBy` are files that, if they exist, stop the creation (e.g. OpenCode reads `~/.claude/CLAUDE.md` when there is no own `AGENTS.md`). Paths start with `~/` or `/` (the Debian root) and cannot contain `..`. An invalid field is treated as absent. See `AgentInstructions` in the code. An agent without its own global file has no field.
  Example: `"instructions": { "files": ["~/.codex/AGENTS.override.md", "~/.codex/AGENTS.md"], "create": "~/.codex/AGENTS.md" }`.

**Weekly check:** the `.github/workflows/recipes.yml` workflow (every Monday at 06:00 UTC, and also from the GitHub button) checks whether the https addresses in the `install` field of every recipe still respond. It neither downloads nor runs anything. If one does not respond, the workflow fails and GitHub emails the repository owner. `update`, `uninstall` and `npm` are not part of this check.

## Codex sandbox for agent-to-agent calls

`jangada-call` checks the CLI sandbox before delegating to Codex. Review and planning use `read-only`. Implementation uses `workspace-write`. If the check fails, Jangada stops the call before starting a Codex turn. Interactive use in chat or in the terminal remains available, and affected shell commands may need manual approval. The socket isolation failure on Android with Debian under PRoot is tracked in the [Codex repository](https://github.com/openai/codex/issues/47402).

## Building

Every push to `main` builds the APK with GitHub Actions (`.github/workflows/build.yml`). To build locally: JDK 17 and Android SDK with NDK. Gradle 8.11.1 comes with the project (`./gradlew`).

```
bash scripts/fetch-proot.sh aarch64
./gradlew :app:assembleRelease
```

For signed APKs in a fork, create the secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`; without them, the build uses the debug key.

## Publishing a version

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Create `fastlane/metadata/android/pt-BR/changelogs/<versionCode>.txt` and `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, and update `CHANGELOG.md`.
3. Create the tag: `git tag vX.Y.Z && git push origin vX.Y.Z`.

The workflow publishes the tag only if the number matches `versionName`, if both changelogs exist, and if the APK is signed with the project key. The release notes are built from both changelogs (pt-BR and en-US).
