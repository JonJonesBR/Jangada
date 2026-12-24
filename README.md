<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" width="96" alt="Jangada" />
</p>

<h1 align="center">Jangada</h1>

<p align="center">
  <b>Claude Code, Codex, OpenCode and other AI coding agents, running on your Android phone.</b><br/>
  No root, no computer and no server.
</p>

<p align="center">
  <a href="https://github.com/JonJonesBR/jangada/releases/latest"><img src="https://img.shields.io/github/v/release/JonJonesBR/jangada?label=version&color=2e7d32" alt="Version" /></a>
  <img src="https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white" alt="Android 8+" />
  <img src="https://img.shields.io/badge/root-not%20needed-1565c0" alt="No root" />
  <a href="LICENSE"><img src="https://img.shields.io/github/license/JonJonesBR/jangada?color=555" alt="GPL-3.0 license" /></a>
</p>

<p align="center">
  <a href="https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk"><b>⬇️ Download the APK</b></a>
  &nbsp;·&nbsp;
  <a href="#install">How to install</a>
  &nbsp;·&nbsp;
  <a href="README.pt-BR.md">Português</a>
</p>

<p align="center">
  <img src="docs/screenshots/en/1-inicio.png" width="22%" alt="Home screen" />
  <img src="docs/screenshots/en/2-chat.png" width="22%" alt="Chat" />
  <img src="docs/screenshots/en/3-projetos.png" width="22%" alt="Projects" />
  <img src="docs/screenshots/en/4-painel.png" width="22%" alt="Project options" />
</p>

Jangada puts a full Debian Linux inside an app and turns your phone into a place to code with AI. Install an agent with one tap, create or clone a project and talk to it like in a messaging app. The agent reads, writes and tests code in a real folder. Then you review the changes, commit them and push to GitHub, all from your phone.

## What you can do

### 💬 Talk to the agent
- Live answers with Markdown, tables, code blocks with Copy and the agent's task plan.
- **Permission buttons:** Allow, Deny or Always allow in this conversation. Allow and Deny also show in the notification.
- Photos, screenshots and files as attachments, or shared from any app straight to the agent.
- Model, effort and mode switching in the chat, with context usage in sight and a shortcut to compact it.
- Three views (Detailed, Normal and Summary), a message queue while the agent works, and drafts of what you haven't sent.
- With Claude Code, the same conversation in chat and in the terminal.
- A status bar with what the agent is doing and for how long; in OpenCode, each subagent gets its own card.
- Conversation history per folder, with search, resume, export and delete, and automatic context compaction.
- **Plan limits in sight** for Claude Code, Codex, OpenCode and Antigravity, with a warning when you get close.
- Context and quota savings for Claude Code, OpenCode and Antigravity, with warnings before costs that are easy to miss.
- **Go back to a point in the conversation:** the project files return to how they were before a message, and you can undo it.
- **Scheduled tasks:** the request goes to the agent at the time and on the days you choose.
- Voice dictation and answers read aloud.
- MCP servers and skills on one screen.
- Optional time limit to delete old attachments and old Claude Code and OpenCode conversations.

### 📁 Work on real projects
- **New project:** creates the folder with git and, if you want, the repository on GitHub or GitLab (with your `gh` or `glab` login).
- **Clone** a repository by its address (https or ssh), from GitHub, GitLab or elsewhere. Private ones ask for a login.
- **Changes:** review the colored diff, commit, push, switch or create branches and see the latest commits. You can also open GitHub pull requests and GitLab merge requests in the app.
- **Isolated work:** use a separate branch in another folder (git worktree). When it is ready, review it from the home screen and merge, keep or discard the copy.
- **Projects:** rename, duplicate or delete folders, and see the space each one uses and how many files are uncommitted.
- **Site preview** in the phone's browser, and files you can open, save and share.
- If you allow it, agents can also read and save your phone files (`~/celular`: Downloads, Documents…).

### ⚡ Several agents at once
- Several jobs running together (up to 4, depending on the phone's memory), each with its own agent and folder.
- **Memory care:** when memory runs low, Linux stops the agents' commands first (such as test browsers), not the agents. Idle agents sleep and pick up the conversation when you write.
- The home screen shows who is working, who is waiting for you and who is done.
- Agents keep going in the background and notify you when the answer is ready (this uses more battery; you can turn it off in Settings).
- **One agent can call another**, if you enable it: Claude Code can ask Codex for a review, or hand the implementation to Antigravity, through `jangada-call`. Each role comes with a suitable model.
- **Codex in your project:** if the Codex sandbox fails on Android with Debian under PRoot, shell commands may need manual approval. An automated call to Codex only starts if its sandbox passes a check.

### 🖥️ Use it from a computer
- Open Jangada in the browser of a computer on the same network, protected by a PIN. Use the chat and the terminal, review Git changes, open pull requests, schedule tasks, go back to a point and manage projects and backups while the work runs on the phone. With HTTPS on, you can also save keys and download the complete backup there.

### ⌨️ Full terminal
- The Termux terminal, with tabs, extra keys made for agents, a text box with your keyboard's autocorrect and dictation, clickable links and color schemes.
- A real Debian: `apt install` whatever you need.

### 🔒 Yours only
- **No ads and no tracking in Jangada.** Each agent has its own terms and may offer an ad-supported plan.
- Your conversations go only to the AI service you choose, with your own account or key.
- API keys are stored encrypted (Android Keystore), and you choose which agents get each one. The backup can hold just your projects or everything, in a password-protected file, the app can save your projects to a folder every week, and it reminds you when it has been a while.
- Open source (GPL-3.0).

## Agents

Install, update and uninstall with one tap, and see the space each one uses. The app guides the first login of each agent.

| Agent | By | Account | Chat | Terminal |
|---|---|---|:---:|:---:|
| [Claude Code](https://github.com/anthropics/claude-code) | Anthropic | paid Claude subscription or API credits | ✅ | ✅ |
| [Codex](https://github.com/openai/codex) | OpenAI | ChatGPT, the free one included, or an API key | ✅ | ✅ |
| [OpenCode](https://opencode.ai) | OpenCode | none with the free models, or other services' | ✅ | ✅ |
| [Command Code](https://commandcode.ai) | Command Code | Command Code, with credits or a paid plan | ✅ | ✅ |
| Antigravity CLI (agy) | Google | Google, the free one included | ✅ | ✅ |
| [Freebuff](https://freebuff.com/cli) | Codebuff | free, with ads | — | ✅ |

The chat works with Claude Code and with agents that speak the [Agent Client Protocol](https://agentclientprotocol.com). Want another agent? See how to add one in [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md#english).

## Install

1. Download [`Jangada.apk`](https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk) and install it. Android will ask for permission to install apps from this source.
2. Open the app and tap **Install now**. Linux is set up once, with about 70 MB to download.
3. Say which AI account you already have (or none). The app installs the right agent and opens a sample project with a request ready to send.

**Automatic updates:** add `https://github.com/JonJonesBR/jangada` to [Obtainium](https://github.com/ImranR98/Obtainium).

**Requirements:** Android 8 or newer, an arm64 or x86_64 device and about 700 MB of free space, plus the space of the agents you install.

## FAQ

**Do I need root or a computer?**
No. Everything runs inside the app, on the phone.

**How much does it cost?**
Jangada is free. Each agent uses your own account or API key with its AI provider, under that provider's plans and limits. To try it with no account at all, use OpenCode with its free models.

**Does it work offline?**
The app and Linux do, but the agents need internet to reach their AI service.

**Why isn't it on the Play Store?**
To run Linux inside the app, Jangada uses `targetSdk 28`, the same choice as Termux, and the Play Store doesn't accept it. That's why it is distributed through GitHub.

**Can the agent touch my phone?**
Only inside the app's Linux and, if you grant it, the `~/celular` folder, which gives access to your files. Agents ask before acting (running commands, editing files), unless you choose Always allow in this conversation or, in Claude Code, Automatic mode in Settings.

**Something went wrong.**
See [troubleshooting](docs/TROUBLESHOOTING.md) or open an issue.

## How it works

Jangada uses the [Termux](https://github.com/termux/termux-app) terminal engine and runs an official Debian with [proot](https://github.com/termux/proot), without root. Agents are installed with each project's official installer. Along with them, the app installs a few [third-party add-ons](THIRD_PARTY_NOTICES.md#complementos-dos-agentes) that save tokens. The chat talks to the agents through the protocols they offer for editor integration.

To contribute, add agents or build the APK, see [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md#english).

## License

[GPL-3.0](LICENSE). Credits and licenses of third-party components are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
