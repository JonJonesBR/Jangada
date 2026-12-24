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
  <a href="README.md">English</a>
</p>

<p align="center">
  <img src="docs/screenshots/pt-BR/1-inicio.png" width="22%" alt="Tela inicial" />
  <img src="docs/screenshots/pt-BR/2-chat.png" width="22%" alt="Chat" />
  <img src="docs/screenshots/pt-BR/3-projetos.png" width="22%" alt="Projetos" />
  <img src="docs/screenshots/pt-BR/4-painel.png" width="22%" alt="Opções do projeto" />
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
- Economia de contexto e cota para Claude Code, OpenCode e Antigravity, com avisos antes dos gastos que passam despercebidos.
- Prazo opcional para excluir anexos antigos e conversas do Claude Code e do OpenCode.
- **Voltar a um ponto da conversa:** os arquivos do projeto voltam a como estavam antes de uma mensagem, e dá para desfazer.
- **Tarefas agendadas:** o pedido vai para o agente na hora e nos dias que você escolher.
- Ditado de mensagens e leitura das respostas em voz alta.
- Servidores MCP e skills numa tela só.

### 📁 Trabalhar em projetos de verdade
- **Novo projeto:** cria a pasta com git e, se você quiser, o repositório no GitHub ou no GitLab (com o login do `gh` ou do `glab`).
- **Clonar** um repositório pelo endereço (https ou ssh), do GitHub, do GitLab ou de outro site. Repositórios privados pedem login.
- **Mudanças:** revise o diff colorido, faça commits e envie a branch ao remoto. Troque ou crie branches e veja os últimos commits. Também dá para abrir pull requests no GitHub e merge requests no GitLab pelo app.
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
- **Um agente chama outro**, se você ativar: por exemplo, o Claude Code pede uma revisão ao Codex ou deixa a implementação com o Antigravity, pelo `jangada-call`. Cada papel já vem com um modelo adequado.
- **Codex no seu projeto:** abra o Codex no chat ou no terminal para ler, editar e testar o código. Se o sandbox do Codex falhar no Android com Debian em PRoot, comandos do terminal podem exigir aprovação manual. Uma chamada automática ao Codex só começa se o sandbox dele passar na verificação.

### 🖥️ Acessar pelo computador
- Abra o Jangada no navegador de um computador na mesma rede, com acesso protegido por PIN. Use o chat e o terminal, revise mudanças no Git, abra pull requests, agende tarefas, volte a um ponto e gerencie projetos e backups enquanto o trabalho continua no celular. Com HTTPS ativado, dá para salvar chaves e baixar o backup completo por lá.

### ⌨️ Terminal completo
- O terminal do Termux, com abas, teclas extras pensadas para agentes, caixa de texto com o corretor e o ditado do teclado, links clicáveis, fontes com os símbolos que os agentes usam e esquemas de cores.
- Um Debian de verdade: `apt install` o que precisar.

### 🔒 Seu, e só seu
- **Sem anúncios e sem rastreamento no Jangada.** Cada agente tem seus próprios termos e pode oferecer um plano com anúncios.
- Suas conversas vão só para o serviço de IA que você escolher, com a sua conta ou chave.
- As chaves de API ficam guardadas com criptografia (Android Keystore), e você escolhe quais agentes recebem cada uma. O backup pode levar só os projetos ou tudo, num arquivo com senha, o app pode guardar os projetos numa pasta toda semana, e lembra quando faz tempo que você não faz um.
- Código aberto (GPL-3.0).

## Agentes

Instalar, atualizar e desinstalar com um toque, vendo o espaço que cada um ocupa. Na primeira vez, o app guia o login de cada agente.

| Agente | De | Conta | Chat | Terminal |
|---|---|---|:---:|:---:|
| [Claude Code](https://github.com/anthropics/claude-code) | Anthropic | assinatura paga do Claude ou créditos de API | ✅ | ✅ |
| [Codex](https://github.com/openai/codex) | OpenAI | ChatGPT, inclusive a gratuita, ou chave de API | ✅ | ✅ |
| [OpenCode](https://opencode.ai) | OpenCode | nenhuma, com os modelos gratuitos, ou a de outros serviços | ✅ | ✅ |
| [Command Code](https://commandcode.ai) | Command Code | Command Code, com créditos ou plano pago | ✅ | ✅ |
| Antigravity CLI (agy) | Google | Google, inclusive a gratuita | ✅ | ✅ |
| [Freebuff](https://freebuff.com/cli) | Codebuff | gratuito, com anúncios | — | ✅ |

O chat funciona com o Claude Code e com os agentes que falam o [Agent Client Protocol](https://agentclientprotocol.com). Quer outro agente? Veja como adicionar em [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Instalar

1. Baixe o [`Jangada.apk`](https://github.com/JonJonesBR/jangada/releases/latest/download/Jangada.apk) e instale. O Android vai pedir permissão para instalar apps desta origem.
2. Abra o app e toque em **Instalar agora**. O Linux é preparado uma única vez, com cerca de 70 MB de download.
3. Diga que conta de IA você já tem (ou nenhuma). O app instala o agente certo e abre um projeto de exemplo com um pedido pronto para enviar.

**Atualizações automáticas:** adicione `https://github.com/JonJonesBR/jangada` no [Obtainium](https://github.com/ImranR98/Obtainium).

**Requisitos:** Android 8 ou mais novo, aparelho arm64 ou x86_64 e cerca de 700 MB livres, mais o espaço dos agentes que você instalar.

## Perguntas frequentes

**Preciso de root ou de um computador?**
Não. Tudo roda dentro do app, no próprio celular.

**Quanto custa?**
O Jangada é gratuito. Cada agente usa a sua conta ou a sua chave de API no serviço de IA correspondente, com os planos e os limites de lá. Para testar sem conta nenhuma, use o OpenCode com os modelos gratuitos.

**Funciona sem internet?**
O app e o Linux funcionam, mas os agentes precisam de internet para falar com o serviço de IA.

**Por que não está na Play Store?**
Para rodar o Linux dentro do app, o Jangada usa `targetSdk 28`, a mesma escolha do Termux, e a Play Store não aceita isso. Por isso ele é distribuído pelo GitHub.

**O agente pode mexer no meu celular?**
Só dentro do Linux do app e, se você der a permissão, na pasta `~/celular`, que dá acesso aos seus arquivos. Os agentes perguntam antes de agir (rodar comandos, editar arquivos). Isso muda se você escolher Permitir sempre nesta conversa ou, no Claude Code, o modo Automático nas configurações.

**Algo não funcionou.**
Veja a [solução de problemas](docs/SOLUCAO-DE-PROBLEMAS.md) ou abra uma issue.

## Como funciona

O Jangada usa o motor de terminal do [Termux](https://github.com/termux/termux-app) e roda um Debian oficial com [proot](https://github.com/termux/proot), sem root. Os agentes são instalados com os instaladores oficiais de cada projeto. Junto com eles, o app instala alguns [complementos de terceiros](THIRD_PARTY_NOTICES.md#complementos-dos-agentes) que economizam tokens. O chat conversa com eles pelos protocolos que eles mesmos oferecem para a integração com editores.

Para contribuir, adicionar agentes ou compilar o APK, veja [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Licença

[GPL-3.0](LICENSE). Créditos e licenças dos componentes de terceiros em [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
