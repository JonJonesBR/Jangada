<p align="center">
  <img src="fastlane/metadata/android/pt-BR/images/icon.png" width="96" alt="Jangada" />
</p>

<h1 align="center">Jangada</h1>

<p align="center">
  <b>Claude Code, Codex, OpenCode e outros agentes de IA de programação, direto no seu Android.</b><br/>
  Sem root, sem computador e sem servidor.
</p>

<p align="center">
  <a href="https://github.com/JonJonesBR/jangada/releases/latest"><img src="https://img.shields.io/github/v/release/JonJonesBR/jangada?label=vers%C3%A3o&color=2e7d32" alt="Versão" /></a>
  <img src="https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white" alt="Android 8+" />
  <img src="https://img.shields.io/badge/root-n%C3%A3o%20precisa-1565c0" alt="Sem root" />
  <a href="LICENSE"><img src="https://img.shields.io/github/license/JonJonesBR/jangada?color=555" alt="Licença GPL-3.0" /></a>
</p>

<p align="center">
  <a href="https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk"><b>⬇️ Baixar o APK</b></a>
  &nbsp;·&nbsp;
  <a href="#instalar">Como instalar</a>
  &nbsp;·&nbsp;
  <a href="#english">English</a>
</p>

<p align="center">
  <img src="docs/screenshots/1-inicio.png" width="22%" alt="Tela inicial" />
  <img src="docs/screenshots/2-agentes.png" width="22%" alt="Agentes" />
  <img src="docs/screenshots/3-chat.png" width="22%" alt="Chat" />
  <img src="docs/screenshots/4-projetos.png" width="22%" alt="Projetos" />
</p>

O Jangada coloca um Linux Debian completo dentro do app e transforma o celular num lugar para programar com IA. Você instala um agente com um toque, cria ou clona um projeto e conversa com ele como num app de mensagens. O agente lê, escreve e testa o código numa pasta de verdade. No fim, você confere as mudanças, faz o commit e envia para o GitHub, tudo pelo celular.

## O que dá para fazer

### 💬 Conversar com o agente
- Respostas em tempo real, com Markdown, tabelas, blocos de código com Copiar e o plano de tarefas do agente.
- **Permissões com botões:** Permitir, Recusar ou Permitir sempre nesta conversa. Permitir e Recusar também aparecem na notificação.
- Fotos, prints e arquivos como anexos, ou compartilhados de qualquer app direto para o agente.
- Troca de modelo, esforço e modo no próprio chat; uso do contexto à vista, com atalho para compactar.
- Três visualizações (Detalhado, Normal e Resumo), fila de mensagens enquanto o agente trabalha e rascunho do que você ainda não enviou.
- No Claude Code, a mesma conversa no chat e no terminal.
- Faixa de status com o que o agente está fazendo e há quanto tempo; no OpenCode, cada subagente aparece num cartão próprio.
- Histórico de conversas por pasta, com busca, retomada, exportação e exclusão; compactação automática do contexto.
- **Limites do plano à vista** no Claude Code, Codex, OpenCode e Antigravity, com aviso ao chegar perto do limite.
- Presets de economia de contexto e cota para OpenCode e Antigravity. O do Antigravity vem ligado por padrão.
- Prazo opcional para excluir anexos antigos e conversas do Claude Code, disponível na versão estável.
- **Voltar a um ponto da conversa:** os arquivos do projeto voltam a como estavam antes de uma mensagem, e dá para desfazer.
- **Tarefas agendadas:** o pedido vai para o agente na hora e nos dias que você escolher.
- Ditado de mensagens e leitura das respostas em voz alta.
- Servidores MCP e skills numa tela só.

### 📁 Trabalhar em projetos de verdade
- **Novo projeto:** cria a pasta com git e, se você quiser, o repositório no GitHub ou no GitLab (com o login do `gh` ou do `glab`).
- **Clonar** um repositório pelo endereço (https ou ssh), do GitHub, do GitLab ou de outro site. Repositórios privados pedem login.
- **Mudanças:** revise o diff colorido, faça commits e envie a branch ao remoto. Também dá para abrir pull requests no GitHub e merge requests no GitLab pelo app.
- **Trabalho isolado:** use uma branch própria em outra pasta (git worktree). Quando o trabalho estiver pronto para revisão, confira as mudanças pela tela inicial e decida se quer integrar, manter ou descartar a cópia.
- **Projetos:** renomeie, duplique ou exclua pastas, veja o espaço de cada uma (git e dependências) e quantos arquivos estão sem commit.
- **Prévia do site** do projeto no navegador do celular, e arquivos que você pode abrir, salvar e compartilhar.
- Se você permitir, os agentes também leem e salvam nos arquivos do celular (`~/celular`: Downloads, Documentos…).

### ⚡ Vários agentes ao mesmo tempo
- Vários trabalhos rodando juntos (até 4, conforme a memória do aparelho), cada um com o seu agente e a sua pasta, sem um parar o outro.
- **Cuidado com a memória:** se ela apertar, o Linux encerra primeiro os comandos dos agentes (como navegadores de teste), não os agentes. Agentes parados "dormem" para liberar memória e continuam a conversa quando você escrever, e cada agente recebe orientações para não abrir vários navegadores ao mesmo tempo.
- A tela inicial mostra quem está trabalhando, quem espera você e quem terminou, com quem espera você em destaque.
- Telas largas (tablets, modo paisagem) com o conteúdo centralizado.
- Os agentes continuam em segundo plano, com a tela apagada ou em outro app, e um aviso chega quando a resposta fica pronta (o gasto de bateria é maior; dá para desligar nas configurações).
- Se você ativar as chamadas entre agentes, pode delegar revisão, planejamento ou implementação pelo `jangada-call`. Na nightly, Antigravity usa Gemini 4 Neon `medium` para revisão e planejamento e Gemini 4 Hydrogen `low` para implementação. Claude Code usa Sonnet 5.5 com esforço `high` para revisão e planejamento e `low` para implementação. O Codex usa GPT-6.2 Sol `medium` para revisão e planejamento e GPT-6.1 Terra `medium` para implementação, quando o sandbox da CLI está disponível. O OpenCode também aceita chamadas.
- **Codex no seu projeto:** abra o Codex no chat ou no terminal para ler, editar e testar o código. Se o sandbox do Codex falhar no Android com Debian em PRoot, comandos do terminal podem exigir aprovação manual. O `jangada-call` é opcional. Ele permite, por exemplo, que o Claude Code peça uma revisão ao Codex. O Jangada só inicia essa chamada automática se o sandbox do Codex passar na verificação.

### 🖥️ Acessar pelo computador
- Abra o Jangada no navegador de um computador na mesma rede, com acesso protegido por PIN. Use o chat e o terminal, revise mudanças no Git e gerencie projetos e backups enquanto o trabalho continua no celular.

### ⌨️ Terminal completo
- O terminal do Termux, com abas, teclas extras pensadas para agentes, caixa de texto com o corretor e o ditado do teclado, links clicáveis, fontes com os símbolos que os agentes usam e esquemas de cores.
- Um Debian de verdade: `apt install` o que precisar.

### 🔒 Seu, e só seu
- **Sem anúncios e sem rastreamento no Jangada.** Cada agente tem seus próprios termos e pode oferecer um plano com anúncios.
- Suas conversas vão só para o serviço de IA que você escolher, com a sua conta ou chave.
- As chaves de API ficam guardadas com criptografia (Android Keystore). O backup pode levar só os projetos ou tudo, num arquivo com senha.
- Código aberto (GPL-3.0).

## Agentes

Instalar, atualizar e desinstalar com um toque, vendo o espaço que cada um ocupa. Na primeira vez, o app guia o login de cada agente.

| Agente | De | Chat | Terminal |
|---|---|:---:|:---:|
| [Claude Code](https://github.com/anthropics/claude-code) | Anthropic | ✅ | ✅ |
| [Codex](https://github.com/openai/codex) | OpenAI | ✅ | ✅ |
| OpenCode | OpenCode | ✅ | ✅ |
| Command Code | Command Code | ✅ | ✅ |
| Antigravity CLI (agy) | Google | ✅ | ✅ |
| [Freebuff](https://freebuff.com/cli) | Codebuff | — | ✅ |

O chat funciona com o Claude Code e com os agentes que falam o [Agent Client Protocol](https://agentclientprotocol.com). Quer outro agente? Veja como adicionar em [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Instalar

1. Baixe o [`Jangada.apk`](https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk) e instale. O Android vai pedir permissão para instalar apps desta origem.
2. Abra o app e toque em **Instalar agora**. O Linux é preparado uma única vez, com cerca de 70 MB de download.
3. Escolha um agente, toque em **Instalar** e depois em **Conversar**.

**Atualizações automáticas:** adicione `https://github.com/JonJonesBR/jangada` no [Obtainium](https://github.com/ImranR98/Obtainium).

**Versão de teste:** o [APK nightly](https://github.com/JonJonesBR/Jangada/releases/download/nightly/Jangada.apk) é o último build de teste publicado. As novidades agora saem nas versões oficiais.

**Requisitos:** Android 8 ou mais novo, aparelho arm64 ou x86_64 e cerca de 700 MB livres, mais o espaço dos agentes que você instalar.

## Perguntas frequentes

**Preciso de root ou de um computador?**
Não. Tudo roda dentro do app, no próprio celular.

**Quanto custa?**
O Jangada é gratuito. Cada agente usa a sua conta ou a sua chave de API no serviço de IA correspondente, com os planos e os limites de lá.

**Funciona sem internet?**
O app e o Linux funcionam, mas os agentes precisam de internet para falar com o serviço de IA.

**Por que não está na Play Store?**
Para rodar o Linux dentro do app, o Jangada usa `targetSdk 28`, a mesma escolha do Termux, e a Play Store não aceita isso. Por isso ele é distribuído pelo GitHub.

**O agente pode mexer no meu celular?**
Só dentro do Linux do app e, se você der a permissão, na pasta `~/celular`, que dá acesso aos seus arquivos. Os agentes perguntam antes de agir (rodar comandos, editar arquivos). Isso muda se você escolher Permitir sempre nesta conversa ou, no Claude Code, o modo Automático nas configurações.

## Como funciona

O Jangada usa o motor de terminal do [Termux](https://github.com/termux/termux-app) e roda um Debian oficial com [proot](https://github.com/termux/proot), sem root. Os agentes são instalados com os instaladores oficiais de cada projeto. Junto com eles, o app instala alguns [complementos de terceiros](THIRD_PARTY_NOTICES.md#complementos-dos-agentes) que economizam tokens. O chat conversa com eles pelos protocolos que eles mesmos oferecem para a integração com editores.

Para contribuir, adicionar agentes ou compilar o APK, veja [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Licença

[GPL-3.0](LICENSE). Créditos e licenças dos componentes de terceiros em [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

<a id="english"></a>

## English

**Claude Code, Codex, OpenCode and other AI coding agents, right on your Android. No root, no computer, no server.**

[**⬇️ Download the APK**](https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk)

Jangada puts a full Debian Linux inside the app and turns your phone into a place to code with AI. Install an agent with one tap, create or clone a project and chat with it like in a messaging app. The agent reads, writes and tests code in a real folder. Then you review the changes, commit them and push to GitHub, all from your phone.

### What you can do

- **💬 Chat with the agent:**
  - live answers with Markdown, tables, code blocks and the agent's plan;
  - permission buttons (Allow, Deny, Always allow in this conversation); Allow and Deny also appear in the notification;
  - attachments, and sharing from any app;
  - model, effort and mode switching, plus context usage;
  - Detailed, Normal and Summary views, a message queue and drafts;
  - for Claude Code, the same conversation in chat and terminal;
  - a status bar with what the agent is doing and for how long; in OpenCode, each subagent gets its own card;
  - per-folder conversation history with search, resume, export and delete; automatic context compaction;
  - plan limits at a glance for Claude Code, Codex, OpenCode and Antigravity, with a warning when you get close;
  - presets to reduce context and quota usage for OpenCode and Antigravity, with the Antigravity preset on by default;
  - optional retention limits for old attachments and Claude Code conversations, available in the stable release;
  - take the project files back to how they were before a message, and undo it if you change your mind;
  - scheduled tasks that send a request to an agent at the time and on the days you choose;
  - voice dictation and answers read aloud;
  - MCP servers and skills on one screen.
- **📁 Work on real projects:**
  - New project with git and, optionally, a GitHub or GitLab repository (using your `gh` or `glab` login);
  - clone a repository by its address (private ones need a login);
  - color-coded diffs, commits and push from the Changes screen. You can also open GitHub pull requests and GitLab merge requests in the app;
  - isolated jobs on their own branches (git worktree). Review completed work from the home screen and merge, keep or discard the copy;
  - Projects screen to rename, duplicate or delete folders, with the space each one uses (git and dependencies) and how many files are uncommitted;
  - preview of the project's site in the phone's browser, plus files you can open, save and share;
  - access to your phone files (`~/celular`), if you allow it.
- **⚡ Several agents at once:**
  - several jobs running side by side (up to 4, depending on the device's memory);
  - memory care: if memory runs low, Linux stops the agents' commands first (such as test browsers), not the agents; idle agents sleep to free memory and pick up the conversation when you write;
  - the home screen shows who is working, who is waiting for you and who is done;
  - wide screens (tablets, landscape) with centered content;
  - agents keep going in the background and notify you when they are done (this uses more battery; you can turn it off in Settings);
  - enable agent-to-agent calls to delegate review, planning or implementation via `jangada-call`. In the nightly build, Antigravity uses Gemini 4 Neon `medium` for review and planning and Gemini 4 Hydrogen `low` for implementation. Claude Code uses Sonnet 5.5 at `high` effort for review and planning and `low` for implementation. Codex uses GPT-6.2 Sol `medium` for review and planning and GPT-6.1 Terra `medium` for implementation when the CLI sandbox is available. OpenCode also accepts calls.
  - **Codex in your project:** open Codex in chat or in the terminal to read, edit and test code. If the Codex sandbox fails on Android with Debian under PRoot, shell commands may need manual approval. The optional `jangada-call` lets agents delegate work, for example letting Claude Code ask Codex for a review. Jangada starts that automated call only if the Codex sandbox passes its check.
- **🖥️ Access from a computer:** Open Jangada in a browser on the same network using a PIN. Use chat and the terminal, review Git changes, and manage projects and backups while the work runs on your phone.
- **⌨️ Full terminal:**
  - Termux's terminal with tabs, agent-friendly extra keys, a text box with your keyboard's autocorrect and voice typing, clickable links and color schemes;
  - a real Debian, so you can `apt install` anything.
- **🔒 Yours only:**
  - Jangada has no ads or tracking. Each agent has its own terms and may offer an ad-supported plan;
  - your conversations go only to the AI service you choose;
  - encrypted API keys (Android Keystore), backup of your projects or of everything in a password-protected file, and open source code.

### Agents

Claude Code, Codex, OpenCode, Command Code and Antigravity CLI work in both chat and terminal. Freebuff works in the terminal only. One-tap install, update and uninstall, with a guided first login.

### Install

1. Download [`Jangada.apk`](https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk) and install it.
2. Open the app and tap **Install now**. Linux is set up once, with about 70 MB to download.
3. Pick an agent, tap **Install**, then **Talk**.

For automatic updates, add `https://github.com/JonJonesBR/jangada` to [Obtainium](https://github.com/ImranR98/Obtainium).

**Test build:** The [nightly APK](https://github.com/JonJonesBR/Jangada/releases/download/nightly/Jangada.apk) is the last test build published. New changes now ship in the official releases.

**Requirements:** Android 8 or newer, an arm64 or x86_64 device and about 700 MB of free space, plus space for the agents you install.

### FAQ

- **Do I need root or a computer?** No. Everything runs inside the app, on the phone.
- **How much does it cost?** Jangada is free. Each agent uses your own account or API key with its AI provider, under that provider's plans and limits.
- **Does it work offline?** The app and Linux do, but the agents need internet to reach their AI service.
- **Can the agent touch my phone?** Only inside the app's Linux and, if you grant it, the `~/celular` folder. Agents ask before acting, unless you choose Always allow in this conversation or, in Claude Code, Automatic mode in Settings.

### How it works

Jangada uses Termux's terminal engine and runs an official Debian through proot, without root. It is distributed through GitHub rather than the Play Store because it targets SDK 28, like Termux, to run Linux inside the app.

To contribute, add agents or build the APK, see [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

**License:** [GPL-3.0](LICENSE). Third-party notices are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
