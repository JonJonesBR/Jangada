# Novidades

## 1.67.2

**Consertos**
- Backup do aparelho: a importação recusa arquivos grandes demais sem carregá-los inteiros e grava as chaves antes dos ajustes; se o Keystore falhar no meio, as chaves voltam ao que eram e os ajustes não mudam.
- Pontos de restauração: uma lista ilegível no Linux não derruba mais a requisição do painel no computador.
- Chamadas entre agentes: o arquivo de acesso da ponte é apagado sem seguir links.
- Serviço: o chat trocado ou fechado deixa de ser observado pelo controle de CPU acordada.

**Melhorias**
- "Repetir em" das tarefas agendadas e "Agentes que recebem" das chaves de API usam o painel padrão com caixas de marcar.
- Tela Sobre: o ícone deixa de ser lido como item sem nome pelo leitor de tela.

## 1.67.1

**Consertos**
- Chamadas entre agentes (`jangada-call`): trata melhor falhas e avisos de cota/crédito esgotados em chamadas headless e compara o token local em tempo constante.
- Painel no computador: alterar a opção de dicas de memória dos agentes agora atualiza a integração imediatamente.
- Operações curtas de disco e rede passam a reutilizar pools compartilhados em vez de abrir novas threads avulsas, e o cancelamento de `git push`/`pull` evita iniciar o processo quando cancelado na saída.

## 1.67.0

**Novidades**
- Ecossistema de agentes (`jangada-call`): roteamento automático (`--agent auto`) que equilibra a carga pela cota restante e pelo uso recente, novo papel `auxiliar` para tarefas repetitivas em modelos mais leves e consulta de cota (`--status`).
- Controles de colaboração entre agentes nos Ajustes e no painel do computador: ligue ou desligue o roteamento automático, ajuste o limite de cota restante, desative agentes para chamadas e escolha agente e modelo preferidos para cada papel (`auxiliar`, `revisor`, `planejador`, `implementador`, `orquestrador`).
- Julgamento no chat: nova opção "Julgar com outro agente" nas respostas, cartão com botão para cancelar delegações em andamento e contadores de uso por agente.
- Claude Code: agora é possível escolher modelos específicos nos Ajustes e no painel do computador, além das famílias padrão.
- Home, chat e Ajustes: menu do chat organizado em grupos, aviso separado para acesso aos arquivos e descrições mais curtas e diretas.
- Menções de arquivo (`@`): aceita arquivos e pastas com espaços no nome.

**Consertos**
- Voltar a um ponto: reserva a pasta durante a restauração para evitar conflitos e exclui arquivos rastreados grandes dos pontos.
- Painel no computador: alinha `pull` e `commit` ao git do app, valida temas recebidos, mantém a conversa selecionada ao abrir pela Web UI, reaproveita listas iguais na barra lateral e trata falhas offline ao sair revertendo os toggles.
- Limpeza automática: reagenda corretamente quando o serviço continua vivo.

## 1.66.1

**Consertos**
- Painel no computador: falha de rede deixa de aparecer como PIN inválido. Se o carregamento do estado falhar, a tela de erro tem "Tentar de novo" e não pede o PIN outra vez.
- Voltar a um ponto: a prévia das mudanças desiste depois de 30 segundos em vez de ficar presa, por exemplo num projeto muito grande.
- Tarefas agendadas: toques repetidos em "Executar agora" são ignorados enquanto a conversa é preparada.
- Busca nas conversas: o trecho encontrado não corta mais um emoji ao meio.
- Novo trabalho: a busca de pastas aparece a partir de 6 pastas.

## 1.66.0

**Novidades**
- Tarefas agendadas: botão "Executar agora" roda o pedido na hora, numa conversa nova, sem esperar o horário marcado; a próxima execução e o último resultado continuam como estavam.
- Anexos do chat: "Colar imagem" no menu de anexo quando há uma imagem copiada (print da tela, foto), sem precisar procurar no seletor de arquivos.
- Conversas do projeto: busca por título em todos os agentes e por conteúdo nas conversas do Claude; ao abrir uma conversa, "Retomar conversa" agora é a primeira opção.
- Chat vazio: sugestões para a primeira mensagem ("Explicar esta pasta", "Revisar mudanças sem commit" quando há arquivos alterados e "Planejar antes de mudar") que preenchem a caixa sem enviar.
- Novo trabalho: a pasta usada por último vem primeiro na lista e dá para filtrar as pastas pelo nome.
- Arquivos do projeto: "Perguntar ao agente sobre este arquivo" abre o chat na pasta com `@caminho` na caixa, reaproveitando a conversa aberta se houver.

## 1.65.2

**Consertos**
- Continuar com outro agente quando a cota acaba: o aviso de cota agora aparece também no Codex, no Command Code e nos provedores do OpenCode fora do plano Go (limite de uso, cota excedida, créditos insuficientes). Antes, essas mensagens viravam um erro comum, e o cartão de falhas só oferecia "Continuar em conversa nova", que reabria o mesmo agente.
- O cartão de falhas seguidas também oferece "Continuar com outro agente", e esse botão vem primeiro nos avisos.
- O resumo de "Continuar em conversa nova" ganhou o botão "Outro agente", que abre a lista de agentes.

## 1.65.1

**Consertos**
- Esforço: Extra alto e Máximo deixam de aparecer como padrão nos Ajustes e no painel do computador, porque viravam medium na conversa nova seguinte. Eles se escolhem no chip do modelo, só para a conversa aberta, e agora continuam ao retomar a mesma conversa (acordar, trocar a compactação ou o Code Mode) e ao abrir no terminal.
- Modelos com -max, -ultra ou -xhigh no nome só contam como esforço extremo quando existe a versão -high ou -medium do mesmo modelo: o gpt-5.1-codex-max, por exemplo, volta a ser lembrado e não gera aviso.
- Alerta de 3 falhas seguidas: não conta as ações interrompidas pelo Parar nem as que falharam porque você recusou a permissão, e várias ferramentas em paralelo falhando juntas contam como uma falha só.
- Revisar mudanças: pergunta antes de abrir a conversa nova (a aberta continua no Histórico) e, no Claude Code, abre no modo Planejar, que só lê. Com o chat ocupado, o pedido fica na caixa de mensagem.
- Foto pela câmera: a localização (GPS) sai do arquivo antes de ele ir para ~/projetos/anexos.
- Antigravity: a limpeza dos plugins antigos context e usage só remove os que o app instalou.

## 1.65.0

**Gasta menos da sua cota**
- Economia do Command Code (app e painel do computador): ligada por padrão sem alterar o seu `settings.json`, compactando mais cedo em 256 mil tokens; inclui modos opcionais para começar em modelo leve ou usar modelos `:free` do catálogo vivo (com supressão de avisos falsos de créditos baixos).
- Chamadas entre agentes (`jangada-call`): agora suporta o Command Code com papéis de leitura e escrita, teto de 25 turnos e queda automática para modelos `:free` quando os créditos acabam.
- Preset opcional do Command Code: novo botão nas Configurações para preencher, só com sua confirmação, apenas as chaves recomendadas que faltarem em `~/.commandcode/settings.json` (compactação em 256 mil tokens, limite de 25 turnos de subagentes e modelos auxiliares).

## 1.64.0

**Novidades**
- Chat: opção "Tirar foto" ao anexar arquivos para fotografar direto pela câmera do celular e enviar na conversa.

**Gasta menos da sua cota**
- Economia do OpenCode (app e painel do computador): agora funciona também sem o plano Go usando o modelo grátis sem retenção de dados, compactando mais cedo e usando modelos baratos em títulos, resumos, compactação e exploração.
- Catálogo grátis completo no OpenCode: nova opção opcional que escolhe modelos grátis especializados (planejamento, código, auxiliares e chamadas entre agentes) a partir do catálogo ativo.

## 1.63.0

**Novidades**
- Codex: opção "Bifurcar conversa" no menu da conversa e comando `/fork` abrem uma nova sessão preservando o histórico até o turno atual, mantendo a conversa original salva no Histórico.

**Gasta menos da sua cota**
- Economia do Codex (app e painel do computador): ligada por padrão sem alterar o seu `config.toml`; mantém o modo Fast desligado ao iniciar, compacta mais cedo (180 mil tokens), limita subagentes paralelos e usa modelos mais baratos em subagentes e revisões, com opção de modelo leve para conversas novas.
- Aviso de modo Fast: indica no chip do modelo e na escolha de opções que o modo Fast consome cerca de 2x a cota.
- Proteção e ajustes de cota: guarda de esforço extremo estendida para `ultra` e `persistent`, papéis e chamadas headless do Codex mais econômicos (sem subagentes, sem modo Fast e com menos verbosidade) e instruções para subagentes leves no Codex.

## 1.62.0

**Gasta menos da sua cota**
- Claude Code: aviso antes de trocar o nível de esforço em conversas longas com cache quente, para evitar reler toda a conversa sem querer.
- Painel de contexto (app e painel do computador): mostra a taxa de acerto e o estado (quente ou frio) do cache do prompt, com dica para compactar enquanto ainda está quente.
- Compactação com foco: escolher `/compact` nas sugestões ou "Compactar com foco…" no painel de contexto preenche `/compact ` para indicar o que manter no resumo.
- Calibração do Claude Code: redução automática de esforço extremo e papéis de revisão/planejamento passam a usar `medium`, instruções recomendam `haiku` em subagentes rotineiros e a tela de MCP lembra de preferir ferramentas de terminal.
- Painel do computador: troca de esforço do Claude agora valida opções e respeita a proteção de esforço extremo sem fixá-lo para conversas novas.

## 1.61.0

**Novidades**
- Chat: digite `@` seguido de parte do nome para escolher arquivos do projeto direto na mensagem.
- Mudanças: botão "Revisar mudanças" para abrir uma revisão focada só no `git diff` atual (sem alterar arquivos).
- Servidores MCP por projeto: ative ou desative servidores MCP só para uma pasta específica, sem mudar o padrão geral (no app e no painel do computador).

**Gasta menos da sua cota**
- Proteção contra esforço extremo: ao abrir conversa nova com esforço máximo, o app avisa ou reduz para poupar cota, e o alerta de 3 falhas seguidas oferece parar, recomeçar com resumo ou trocar modelo/esforço.
- Claude Code: alerta ao chegar a 180 mil tokens com atalho para continuar em conversa nova.
- Buscas e testes mais leves: lista global de arquivos ignorados para o `ripgrep` (lockfiles, builds e minificados), limpeza de plugins legados do Antigravity e filtros do `chop` para `vitest` e `jest`.
- Servidores MCP: corrigida falha no Android ao abrir servidores MCP ou renomear projetos.

## 1.60.0

**Gasta menos da sua cota**
- Compactação automática: a nova opção "Automática" passa a valer para quem nunca escolheu. No Claude Code, a conversa é resumida ao chegar a 200 mil tokens (antes, perto de 367 mil nos modelos com 1 milhão), então conversas longas perdem detalhes mais cedo. Um tamanho configurado no próprio Claude Code continua valendo, e "Padrão do agente" volta ao comportamento anterior. Os outros agentes não mudam.
- Economia do Claude Code (desligada por padrão): com ela ligada, os conectores e as skills da sua conta do claude.ai ficam de fora e, sem um modelo escolhido, o Claude usa Opus para planejar e Sonnet para fazer.
- Instruções dos agentes: pedem uma tarefa por conversa e sugerem abrir outra ao terminar.

## 1.59.1

- Backup automático: o app relê o arquivo que gravou e só apaga os antigos se ele estiver igual. Se algum arquivo dos projetos não puder ser lido, o backup daquela semana não é guardado, os antigos ficam e o aviso diz qual é o arquivo.
- Conversas: ao reabrir, o app reconhece também um plano ou um subagente que ficou pela metade e oferece continuar.
- Agentes ao mesmo tempo, no automático: com pouca memória livre na hora, o limite cai para 2 ou 1. Quem já está rodando não é encerrado, e um número escolhido nos Ajustes continua valendo.

## 1.59.0

- Backup automático dos projetos, nos Ajustes: você escolhe uma pasta, e o app guarda os projetos nela toda semana, com o celular carregando e no Wi-Fi. Ficam os 3 últimos arquivos, sem senha. Os logins e as chaves continuam só no backup completo, com senha.
- Com a tela apagada, o Wi-Fi fica ativo também durante downloads pelo terminal, clones e instalações, e não só enquanto um agente responde.

## 1.58.0

**Novidades**
- Modelos do Claude: o Fable, para os trabalhos mais longos e difíceis (dependendo do plano, pode gastar créditos à parte), e "Opus para planejar, Sonnet para fazer", que gasta menos do plano. No chat, nos Ajustes e no painel do computador.
- Tela inicial: uma linha mostra a próxima tarefa agendada, ou a que não terminou e você ainda não viu.
- Projetos: "Mudanças" no menu de cada projeto que é um repositório.

**Melhorias e correções**
- Tela inicial mais curta: Projetos e Conversas dividem uma linha. O acesso pelo computador fica no ícone do alto, e a busca por atualização, nos Ajustes.
- Tarefas agendadas: se o app fechou com uma tarefa em andamento, a lista diz que ela foi interrompida. Antes, continuava como enviada.
- Projetos: o campo de busca não aparece mais cortado.
- Voltar os ajustes ao padrão, na tela de recuperação, mantém a escolha de quais agentes recebem cada chave de API.

## 1.57.1

- Pontos: num projeto grande, um ponto que demora demais não é mais guardado depois de o agente começar. Antes, ele podia sair com arquivos já mudados.
- Claude Code: a lista de tarefas volta a aparecer no chat. Com a economia do Claude ligada, ela fica de fora, para não gastar mais.
- "Tentar de novo", no aviso de falha, reenvia também os anexos da mensagem.
- Backup: as pastas node_modules e .venv ficam fora também do backup só dos projetos. Depois de restaurar, peça ao agente para instalar as dependências de novo.
- Painel do computador: um backup em que algum arquivo não pôde ser lido não conta mais como feito.

## 1.57.0

**O que muda para quem já usa**
- O backup "Projetos + logins, sem senha" saiu. Logins e chaves só saem num arquivo com senha; os arquivos antigos continuam abrindo.
- Painel do computador: salvar chave de API, adicionar servidor MCP e baixar "Tudo" agora pedem HTTPS, que se ativa em Acesso pelo computador.
- O canal de testes (Nightly) saiu dos Ajustes. Quem estava nele passa a receber as versões oficiais.

**Novidades**
- Painel do computador: tarefas agendadas, voltar a um ponto, servidores MCP, skills, descartar a mudança de um arquivo e abrir pull request.
- Mudanças: toque no resumo para trocar ou criar uma branch e ver os últimos commits. Uma troca que faria perder algo sem commit é recusada.
- Chaves de API: escolha quais agentes recebem cada uma. As que já existem continuam indo para todos.
- Tarefas agendadas: escolha se o agente pode fazer tudo sem perguntar ou se espera você. A lista mostra se a última vez terminou, falhou ou ficou esperando.
- "Relatar um problema", nos Ajustes, abre um relato já preenchido no GitHub, depois de você revisar o texto.

**Melhorias e correções**
- Painel do computador: tabelas, listas e citações aparecem formatadas, e a conversa não pula mais enquanto o agente escreve.
- Renomear ou apagar um projeto cuida das tarefas agendadas dele, e cada tarefa perdida tem o seu aviso.
- Fechar um chat ou um terminal encerra de verdade o que ele deixou rodando, inclusive servidores.
- Com 12 terminais em uso, o app avisa em vez de fechar o mais antigo.
- Concisão, compactação e economia de cada projeto entram no backup.
- Um botão faz qualquer backup, e outro restaura qualquer um. Se algum arquivo ficou de fora, o lembrete de backup continua.
- A senha dos backups novos ficou mais difícil de adivinhar por tentativa.
- As falhas na chamada entre agentes aparecem no idioma do app.

## 1.56.1

- Painel do computador: os botões de permissão do Claude Code agora dizem o que fazem, e o pedido respondido mostra se você permitiu ou recusou.
- Painel do computador: pedido de alto risco traz o motivo e pede um segundo clique, como no celular. "Sempre permitir" não aparece nele. Perguntas do agente também podem ser puladas.
- Mais comandos são reconhecidos como de alto risco: formas menos diretas de enviar ao remoto, descartar trabalho, apagar arquivos, publicar pacotes e rodar o que acabou de ser baixado.
- Painel do computador: o código aparece como o agente escreveu, em qualquer linguagem, também enquanto a resposta chega.

## 1.56.0

- Primeiro uso guiado: o app pergunta que conta de IA você tem, instala o agente certo e abre um projeto de exemplo com um pedido pronto para enviar. O catálogo diz que conta cada agente pede.
- Criar ou clonar um projeto já abre a conversa nele.
- Claude Code: aviso antes de dois gastos que passam despercebidos numa conversa longa, trocar de modelo e voltar depois de uma hora, com a opção de compactar ou continuar em conversa nova.
- Economia do Claude Code, desligada de fábrica: compacta em 200 mil tokens e usa o Sonnet só nos subagentes. O modelo da conversa não muda.
- Backup: senha nova com pelo menos 10 caracteres; os backups antigos continuam abrindo. No painel do computador, a opção "Tudo" sai num arquivo com senha. A tela inicial mostra a data do último e avisa depois de 30 dias.
- Se o app fechar duas vezes seguidas ao abrir, aparece uma tela que salva os projetos, volta os ajustes ao padrão e copia o erro.
- As chaves dos servidores MCP só ficam em arquivo enquanto o agente que as usa está aberto.
- "Limpar builds e dependências" pula projetos com um agente trabalhando.
- "Voltar a um ponto" acompanha o projeto quando ele é renomeado e sai quando ele é apagado.
- O prazo para excluir conversas antigas alcança o OpenCode atual.
- Tarefas agendadas: aviso quando uma hora passou com o app parado à força, e botão "Nova tarefa".
- Trocar entre chat e terminal pergunta antes quando isso interrompe o agente ou a conversa.
- A leitura em voz alta continua com a tela apagada.
- O andamento das instalações e as descrições dos agentes seguem a língua do app. A página do projeto agora tem versão completa em inglês.

## 1.55.0

- Claude Code: a compactação automática agora é por tamanho, em 150, 200 ou 300 mil tokens. Quem usava 20% ou 30% passa para 200 ou 300 mil; as porcentagens maiores seguem o padrão do Claude, que já compacta antes delas.
- Antigravity: a economia ligada só compacta mais cedo e não troca mais o modelo. Para começar conversas novas num modelo leve, como antes, escolha "Ligada, com modelo leve". Sem isso, a cota dura menos.
- OpenCode: a economia não resume mais a conversa cedo demais nos modelos gratuitos, e a descrição diz quando ela muda o modelo da conversa.
- Compressor de saída: diffs de até 30 KB chegam inteiros ao agente; nos maiores, a lista de arquivos vem completa.
- Codex: o compressor passa a funcionar depois que você o aprova. Abra o Codex no terminal do app e use `/hooks`. Ali ele age só em consultas, como `git diff`.
- "Muito conciso" sempre conta o que falhou, o que ficou por fazer e o que não foi conferido.
- As instruções que o app dá aos agentes ficaram mais curtas e só citam ferramentas que cada um tem.
- O aviso da concisão no Claude diz quando ela passa a valer numa conversa já aberta.

## 1.54.1

- Restaurar um backup com senha (o completo ou o de aparelho novo) não faz mais o app fechar ao abrir. Quem já ficou com o app fechando só precisa instalar esta versão por cima, sem limpar os dados. Backups feitos na 1.54.0 e antes restauram normalmente.
- O estado das atualizações do app não entra mais no backup: ele é de cada aparelho.
- "Compartilhar acesso" envia o endereço do celular, o mesmo do "Copiar link". O link antigo passava por um serviço externo e o painel o recusava.
- O painel aceita o esforço "Muito alto" e recebe do app a lista de níveis.

## 1.54.0

- Segurança: mais proteção para pedidos que chegam de fora do app, que agora sempre pedem a sua confirmação.
- Voltar a um ponto da conversa: o app guarda como estavam os arquivos do projeto antes de cada mensagem e os devolve quando você pedir. Dá para desfazer a volta.
- Tarefas agendadas: um pedido vai para o agente na hora e nos dias que você escolher.
- Prévia do site do projeto no navegador do celular, a partir do chat.
- Voz: dite mensagens e ouça as respostas do agente.
- Cores no código, no chat, no diff e no editor.
- MCP e skills numa tela só, para o Claude Code e os agentes que falam ACP.
- Backup completo num arquivo com senha: projetos, logins, ajustes e chaves. Reinstalar o Linux mantém os projetos, a não ser que você peça para apagar tudo.
- Arquivos dos projetos podem ser abertos, salvos no celular e compartilhados.
- Mudanças: escolha quais arquivos entram no commit. Cancelar a abertura de um pull request agora interrompe mesmo a operação.
- O código 137 explica o limite de processos do Android e como resolver.
- Modo Simples com menos opções no chat e nos Ajustes.
- Antigravity e plugins: os complementos instalados junto com os agentes têm versão fixa e aparecem no app.
- O canal nightly também oferece as versões estáveis. O APK passa a ser publicado só nas versões, não mais a cada mudança na main.

## 1.53.0

- Atualização interna do app: cartão na Home com checagem automática configurável nos Ajustes, verificação obrigatória de integridade SHA-256 (fail-closed), cache condicional via ETag e limpeza automática de APKs antigos.
- Segurança e diagnóstico: sanitização automática de chaves, tokens e segredos no relatório de diagnóstico, aviso na tela de Chaves de API quando há entradas ilegíveis no Keystore e endurecimento do servidor LAN e backup.
- Estabilidade e desempenho: segregação de pools de threads de I/O e rede (`AppExecutors`), validação de alinhamento 16 KB do proot e correções em streaming ACP/subagentes, drenagem final do chat, worktrees, serviço em segundo plano e Web UI.
- Arquitetura e qualidade: modularização de `HomeActivity`, `ChatActivity`, `SettingsActivity` (com Activity Result API), `TerminalService`, `LanServer` e `ChatAdapter`; regras mais rígidas no Detekt e ampliação dos testes automatizados da Web UI.

## 1.52.1

- Painel LAN: ao ativar o HTTPS (TLS), o app exibe um aviso explicando que o alerta "Sua conexão não é particular" no navegador é esperado e seguro para certificados locais, com o passo a passo para avançar, e mantém o lembrete em destaque no cartão de status.

## 1.52.0

- LAN com HTTPS (TLS) opcional: gera e persiste certificado autoassinado ECDSA P-256 em Kotlin puro, ativa cookie `Secure` e exibe a impressão digital SHA-256 (TOFU) no painel de acesso.
- Web UI: corrigidos abertura, sono e fechamento de trabalhos/chats e terminais, com recuperação automática em `403 invalid_csrf` via `/api/csrf`, atualização imediata do estado local e avisos de erro.
- Arquitetura: extração de handlers da bridge LAN (`Git`, `Backup`, `Settings`, `History`), notificações do serviço, renderizador de memória da Home e barra de comandos do chat.
- Qualidade e CI: análise estática Kotlin com Detekt, ampliação dos testes da Web UI (incluindo fluxo ponta a ponta sobre HTTP real) e atualização de dependências do CI/testes.

## 1.51.0

- Segurança na LAN: validação estrita do cabeçalho `Host` e proteção CSRF (`X-Jangada-CSRF`) nos `POST` autenticados, isolamento de segredos na instalação/remoção e endurecimento na listagem de pastas.
- Backup cifrado de ajustes (PBKDF2 + AES-256-GCM) e reparo do ambiente Linux (OpenSSH, chave SSH e atualização do Debian) nos Ajustes.
- Integração com o sistema: seletor de idioma no app, widget de trabalhos na tela inicial, bloco rápido (Quick Settings) para a LAN, atalhos/deep link (`jangada://job`), aviso de trabalhos interrompidos após reiniciar e menu de texto/compartilhamento.
- UX e notificações: botões diretos de Novo projeto e Clonar na Home, cancelamento de operações do git, ações "Ver mudanças" e "Tentar de novo" e barra de progresso nas notificações.
- Desempenho e memória: pool limitado de threads de I/O, limite de sessões e histórico no terminal, poda de ferramentas no chat, `WifiLock` restrito à LAN/chats ativos e `keepScreenOn` desligado por padrão.

## 1.50.1

- Consultas repetidas dos agentes podem mostrar só as mudanças, com acesso à saída completa.
- Ajustes preserva a busca e oferece diagnóstico editável com logs opcionais.
- O chat mostra o preparo de anexos e o progresso ao juntar ou remover cópias isoladas.
- O painel LAN avisa sobre desconexões e mudanças de endereço.
- Melhorias de acessibilidade, desempenho e segurança na rede local e na restauração de backups.
- O Command Code informa quando os créditos acabam. A tela Mudanças dá acesso a Projetos e indica operações em andamento.

## 1.49.1

- Codex: avisos internos (como queda de WebSockets para HTTPS) chegam como aviso separado no chat, sem se misturar ao texto da resposta.
- Codex: ações do Guardian Review mostram o resumo legível da ação em vez do JSON cru (`{"threadId":...}`) na lista e na barra de status.

## 1.49.0

- Ajustes: o cartão de economia de bateria (Doze) mostra se o Jangada já está isento e pede a isenção do próprio app.
- LAN: sem Wi‑Fi, o painel mostra “conecte-se a uma rede Wi‑Fi” no lugar do endereço (sem repetir o PIN) e explica por que Compartilhar e Copiar estão indisponíveis.
- Chat: histórico vazio do Claude mostra o estado vazio, e os avisos apontam para ⋮ › Nova conversa.
- Tela: mudar o tamanho da tela recalcula as medidas na hora; a engrenagem da Home virou vetor (estável com fonte grande) e a barra de navegação fica escura no tema claro.
- Acessibilidade: a linha marcada nos painéis anuncia a seleção pelo estado, sem texto extra.
- Correções: entrada ruim num tar não derruba a instalação, apagar uma pasta não promete o que não apagou e a ponte de chamadas usa o mesmo escritor HTTP do painel.
- Testes: rotas `/api` cobradas por 401 sem sessão e leitura e preferência de IP da LAN.

## 1.48.0

- Memória: conversa longa ou dormindo guarda só os últimos itens, com um aviso; pedidos de permissão/login abertos e a âncora das edições locais ficam.
- Terminal: o texto da LAN é montado fora da thread principal e o buffer ganhou bloqueio nas escritas, sem travar a tela.
- Agentes: o vigia de memória lê o `/proc` uma vez por tique (10 s), resolve a árvore em memória e usa um arquivo temporário seguro.
- Trabalhos: instalação, clone e cópia compartilham a base de log, processo e cancelamento.

## 1.47.0

- Chat: só a linha que mudou é remontada no streaming; a fila de permissões atualiza os botões do próximo pedido.
- Terminal: aba parada no prompt solta CPU e Wi-Fi após 60 s; teclas extras em três fileiras de seis (60 dp), e a terceira some no compacto; o relatório de memória dos agentes passa a cada 10 s.
- LAN: o estado é montado fora da thread principal, uma falha de snapshot não derruba os clientes e exportar não trava a interface.
- Home e chat: IP local e `git status` com cache curto.
- Testes: paisagem e fonte 1.3 no chat, busca dos Ajustes e fumaça semanal em API 34.

## 1.46.0

- Projetos: busca no topo e navegador de arquivos com estado de pasta vazia e paginação no fim.
- Arquivos: Salvar só liga com mudança e fechar o editor com texto alterado pede confirmação; o diff abre em tela cheia, com Copiar e Descartar as mudanças do arquivo.
- Chat: Compartilhar resposta, aviso “N de M” da busca no TalkBack e botões Fechar/Mudanças identificando o trabalho.
- Terminal: a segunda fileira de teclas some em paisagem ou com o teclado aberto.
- LAN: WakeLock/Wi-Fi só com cliente conectado e uma falha de snapshot não derruba todos; notificações são pedidas uma vez em linha.
- Segurança e CI: escrita atômica no rootfs, Android 13+ vai direto ao acesso a arquivos e a tag só publica com a suíte do emulador verde.

## 1.45.0

- Chat: busca dentro da conversa aberta (contagem, marcação e salto até o trecho), streaming que atualiza durante a resposta e cartões de subagente sem reter views antigas.
- Ajustes: campo de busca que filtra as seções. Projetos: falha de leitura distinta de pasta vazia e editor de arquivos em painel de tela cheia.
- Tela inicial: um único botão de novo trabalho, com “começar uma conversa nova” no painel de pastas, que abre na hora e preenche ao ler.
- Terminal: bootstrap do proot fora da thread principal (não trava ao atualizar), proot 5.1.107.105, alvos de 48 dp, aviso ao colar vazio e confirmação ao copiar; filtros anunciam a seleção.
- LAN: sessões expiram por ociosidade (12 h) e por teto de 7 dias, com limite de 8.
- Bateria: WakeLock e Wi-Fi só com turno, tarefa ou sessão viva; chat aberto e ocioso não segura mais.
- Segurança e CI: nome de variável do login ACP validado, IDs hostis testados, assinatura do APK conferida (falha com chave de debug) e `lintRelease` no CI.

## 1.44.2

- Corrige o login pelo terminal do Antigravity (`agy`) e do OpenCode, usando o comando ACP (`agy acp --login` e `opencode acp --login`) sem quebrar `cmd login` no Command Code.

## 1.44.1

- Ignora o aviso assíncrono `taste learning failed:` vazado pelo Command Code no chat e evita que chunks recebidos fora de turno fiquem presos com o cursor de streaming.

## 1.44.0

- Inclui agentes só-terminal no fluxo de Nova conversa na tela inicial e em Projetos.
- Adiciona limpeza de caches de build de projetos (`node_modules`, `.gradle`, `build`, `target`, `.venv`) na tela de Armazenamento, além de caches do Gradle, logs antigos e runtime órfão do Hermes.
- Amplia a retenção automática de conversas para múltiplos agentes e executa a expiração de dados ao ficar ocioso.

## 1.43.2

- Permite excluir conversas antigas do Command Code e do Antigravity pelo histórico.
- Melhora a seleção em lote de conversas e a limpeza de históricos antigos do Claude.

## 1.43.1

- Corrige o atraso ou a ausência de respostas dos agentes no navegador e recupera o estado do chat após falhas de conexão.
- Unifica o histórico por projeto e amplia o gerenciamento pelo painel web, com acesso direto aos anexos armazenados.
- No painel web, visualize, baixe e exclua anexos armazenados individualmente ou em lote. A exclusão funciona com a LAN ativa e preserva os anexos em rascunhos.

## 1.43.0

- Selecione várias conversas para apagar pelo Histórico ou por projeto, nos agentes que oferecem essa opção.
- Selecione vários anexos locais para apagar e feche vários chats ativos pela tela inicial. Fechar um chat preserva seu histórico.
- Apague várias mensagens de uma vez na visualização do Jangada. O agente mantém o contexto original.

## 1.42.0

- Tela inicial: comece uma nova conversa escolhendo o agente e o projeto. Use **Conversas e anexos** para retomar uma conversa antiga, excluir sessões quando o agente oferece essa opção e salvar ou excluir anexos locais.
- Projetos: abra conversas e históricos por projeto. Crie, renomeie e exclua arquivos e pastas e edite arquivos de texto pelo app.
- Mensagens: edite ou apague mensagens individuais na visualização e nas novas exportações. O agente retoma a conversa com seu próprio histórico. O menu do chat permite restaurar as mensagens originais.
- Linux: prazos opcionais para excluir anexos antigos e conversas do Claude Code, desligados por padrão.
- Mudanças e cópias isoladas: envie a branch e abra um PR no GitHub ou MR no GitLab pelo app.

## 1.41.2

- Hermes Agent, OpenClaw, Qwen Code, Pi e oh-my-pi foram removidos do catálogo de agentes.
- Codex e chat ACP: reaproveitamento do adaptador e do Codex instalados, login pelo chat e recuperação de downloads inválidos. A instalação libera o arquivo baixado após concluir.
- Linux: downloads interrompidos podem continuar de onde pararam.
- Chat: copiar texto de mensagens enviadas, melhorias na busca e exclusão do histórico do Claude e histórico ACP com menos fragmentos de continuações automáticas.
- Terminais: reutilização restrita a trabalhos ativos do mesmo agente e da mesma pasta.
- Mudanças: tratamento de caminhos literais e erros nos diffs do Git.

## 1.41.1

- Chat do Codex (e de outros agentes que usam adaptador): corrige o erro "Não consegui preparar o chat" quando o Node.js vem do NodeSource. O app tentava instalar o `npm` do Debian, que conflita com ele; agora pula o `npm` quando já existe.

## 1.41.0

- Codex: a instalação passa a baixar o pacote com retomada, recomeçando de onde parou em vez de baixar tudo de novo, e tolera rede lenta sem desistir.
- Command Code e Freebuff: atualizar agora só baixa quando existe versão nova. Antes o npm reinstalava as 285 dependências mesmo sem mudança, o que levava cerca de 6 minutos.
- Instalar ou atualizar agentes não roda mais o `apt-get update` quando os pacotes necessários já estão instalados.
- Novo trabalho: agora lista também os agentes que só funcionam no terminal (como o Freebuff), não só os que têm chat. Escolhido o agente e a pasta, o trabalho abre no terminal daquele projeto (e o cartão do agente passa a abrir a última pasta usada).
- Chat do Command Code: quando o agente encerrava a resposta só anunciando o que ia fazer ("Vou verificar a issue…"), sem ter chamado ferramenta alguma, a tela ficava ociosa e parecia travada. O Command Code já tem uma retentativa própria para isso, mas ela só reconhece inglês; agora o app reconhece o caso em português e inglês e pede para o agente continuar sozinho (no máximo duas vezes por turno), com um aviso na conversa.

## 1.40.0

- Freebuff no catálogo: agente gratuito, custeado por anúncios, só no terminal (sem chat no app e sem modo de um comando só, então não atende `jangada-call`). Instala pelo npm e, na primeira execução, baixa cerca de 140 MB e mostra o link de login. O plano gratuito mostra anúncios e pode usar os dados para treino.
- Espaço dos agentes: a receita pode declarar pastas que contam no tamanho além da pasta do comando (`size`), para agentes que guardam arquivos fora dela.

## 1.39.1

- Economia nos outros agentes: instalação automática do `chop` (com verificação SHA-256) e registro automático dos hooks `PreToolUse` no Claude Code e no Codex e da extensão `chop.ts` no Pi, sempre preservando configurações existentes do usuário.
- Antigravity (agy) e Orchestrator: com a economia ligada, o teto absoluto de 180K tokens não é mais sobrescrito por percentuais do `AutoCompact`; chamadas via `jangada-call` também herdam as variáveis de corte e compactação, e as instruções globais orientam delegação para subagentes leves.

## 1.39.0

- Antigravity (agy): instalação automática do `chop` (com hook `PreToolUse` e filtros padrão que preservam edições do usuário) e limpeza do plugin duplicado `context-mode`.
- Economia do agy reforçada: ligada por padrão, compactação com teto absoluto de 180K tokens, alerta proativo aos 180K com atalho "Continuar em conversa nova", `AutoCompact` com faixas de 20%, 30% e 40%, e limpeza de dados antigos do `context.db` em Armazenamento.
- Chat e concisão: links Markdown `[texto](url)` agora aparecem limpos no chat (clicáveis para `http(s)://` e sem despejar caminhos `file:///...`), e os modos Conciso e Muito conciso reforçam a proibição de links de arquivo, caminhos absolutos e listas longas.

## 1.38.1

- Limites do plano: botão "Atualizar agora" no painel do chip, nos agentes que conseguem reler sem esperar uma resposta (Codex, OpenCode e agy). No Claude o botão não aparece: o limite só chega junto com a resposta.
- Tela inicial: os limites de Codex e OpenCode são relidos ao abrir o app (no máximo a cada 2 minutos), para o cartão não mostrar valor velho.

## 1.38.0

- Acesso pelo computador: os comandos `/` do app funcionam no PC, iguais aos do celular. `/new`, `/clear` e `/reset` começam uma conversa nova, `/resume` abre o Histórico e `/compact` compacta a conversa; antes os três primeiros e o `/resume` iam como texto para o agente. O Histórico agora lista e retoma também as conversas dos agentes ACP (OpenCode, Codex, agy e outros), não só as do Claude.
- Acesso pelo computador: backup e restauração pelo navegador (com barra de progresso e envio que não estoura mais o tempo), e reparar e reinstalar o Linux pelo PC.
- Configurações do PC completas: concisão das respostas, preset de economia do OpenCode e do agy, chamadas entre agentes (com os papéis fixos), tempo para dormir por inatividade e as demais opções do celular.

## 1.37.0

- Chat do OpenCode: preset de economia, ligado nas Configurações ou por trabalho no chat (menu ⋮, ajustes e painel de contexto). Usa o modelo barato do plano OpenCode Go nos agentes de apoio (título, resumo e compactação) e compacta mais cedo, gravado num arquivo próprio do app; o `opencode.json` do usuário não é lido nem alterado.
- Concisão das respostas: ajuste geral nas Configurações e por trabalho no chat, do normal ao muito curto. No Claude vale na hora; nos outros agentes, a partir de uma conversa nova.
- Chat: seleção parcial do texto das mensagens, para copiar comandos e trechos; o botão Copiar ao lado do horário copia a resposta inteira num toque.
- Agente chamando agente: o comando `jangada-call`, no chat e no terminal, chama outro agente num turno só, com um papel (revisor, planejador, implementador ou orquestrador) e o modelo barato nos papéis de apoio. Desligado por padrão nas Configurações, com papel fixo por agente ou o chamador decidindo; papel que escreve só roda com o Aprovar tudo no chat que chamou, um agente chamado não chama outro, e o resultado aparece num cartão na conversa.
- Chat do Antigravity (agy): preset de economia, ligado nas Configurações ou por trabalho (menu ⋮). Compacta a conversa aos 55% do contexto, corta as leituras de ferramenta em 4 KB/120 linhas e começa conversas novas num modelo único barato (Hydrogen Medium; Neon, Carbon e 3.8 Flash como alternativas) com esforço médio. Escolha salva do usuário e conversas retomadas não mudam; vale também no terminal (ajuste geral) e no `jangada-call`.
- Telas: "Lendo as mudanças…" e "Lendo os projetos…" só na primeira leitura, chat vazio mostra a pasta real, "Trabalhos abertos" na Home, linha de trabalho sem relatório de memória esconde o detalhe, vocabulário único "cópia isolada" e ações do cartão do agente em até duas linhas.
- Setup: previsão de alguns minutos na etapa das ferramentas básicas.
- `jangada-call`: a ponte escuta no IPv4 e grava o endereço no `call.conf`; no celular o loopback era IPv6 e a chamada não conectava.

## 1.35.0

- Acesso pelo computador (rede local): servidor HTTP/SSE embutido no app com interface web sincronizada em tempo real com o celular, protegida por PIN de 6 dígitos e link clicável com login automático via `sslip.io` para compartilhar no WhatsApp.
- Interface web no PC com paridade completa: chat em tempo real com Markdown, permissões e perguntas do agente, troca de modelo e nível de raciocínio/esforço, cotas e uso de contexto (`/compact`), comandos `/`, anexos (upload, arrastar e soltar ou `Ctrl+V`), Git (status, diff, commit e sincronizar), projetos e worktrees, histórico do Claude, exportação `.md`, continuar com outro agente, terminal interativo, catálogo de agentes, Configurações (com chaves de API) e Sistema (memória, armazenamento e limpeza de caches).
- Tela inicial e chat: atalho rápido na barra superior (verde quando o acesso pelo computador está ativo), cartão de status reorganizado e correção de quebra de linha no nome dos agentes (como OpenCode).
- Ambiente Linux: normalização para quebras de linha LF nos scripts embutidos (`jangada-agent` e `tool-env.sh`) e `.gitattributes` para builds no Windows, além da variante `dev` (`Jangada Dev`) para testes paralelos no aparelho.

## 1.34.0

- Chat do Claude: Code Mode (experimental), em que o Claude escreve um trecho de JavaScript que faz várias ações de uma vez. Liga nas Configurações (desligado por padrão) ou por trabalho no menu ⋮ do chat, com o aviso de que regras de permissão e hooks continuam sendo a barreira para ações sensíveis.
- Chat do Claude: chip "Code Mode" quando ligado ("Code Mode ✓" depois do primeiro uso). Cada conversa mantém o modo em que começou: ao dormir, pelo Histórico ou no ⇄ ela volta no mesmo modo; mudar o ajuste com conversa em andamento oferece uma nova conversa.
- Terminal: "continuar no terminal" e abrir o Claude pela tela inicial seguem o Code Mode do trabalho (o login pelo terminal abre sem ele).
- Antigravity (agy): o monitor de uso passa a ser o plugin `agy-usage`, e o corte de leitura sobe para 8 KB/200 linhas.
- Chat ACP: ao reabrir, o modelo é reaplicado antes do nível de raciocínio, e o erro de restauração incompatível não aparece mais.

## 1.33.0

- Chat do OpenCode: o chip de limites mostra a cota do OpenCode Go lida direto pela chave do próprio opencode (5 horas, semana e mês), sem depender do login no Console; a janela mensal também entra no chip, com aviso a 90%.
- Chat do OpenCode: os budgets do Console aparecem como "Zen" e, quando não há cota publicada (Zen sem Console ou modelos grátis), o chip e o painel mostram o consumo local dos últimos 7 dias (gasto em US$ e tokens grátis).

## 1.32.0

- Antigravity (agy): a instalação traz os plugins nativos de economia de contexto (`antigravity-plugin-context-mode` com busca SQLite FTS5 e `agy-context`), o monitor `antigravity-usage` e o Node.js 22 LTS necessário para eles.
- Economia de contexto e cota: limites de corte de leitura (`CONTEXT_MODE_MAX_READ_BYTES=4096` e `CONTEXT_MODE_MAX_LINE_RANGE=120`) ativos no ambiente do Linux e dos agentes, além de orientação global em `AGENTS.md` para evitar leituras inteiras de arquivos grandes e pastas pesadas.

## 1.31.0

- Tela inicial: os trabalhos em andamento ficam logo abaixo de "Novo trabalho"; cada agente instalado é uma linha compacta (status, limites, Conversar e Atualizar), com descrição, site, terminal, Nova conversa, reinstalar e desinstalar no menu ⋯.
- Tela inicial: os agentes não instalados saem da lista e ficam no painel "＋ Mais agentes"; tocar num deles já inicia a instalação. Um agente instalando, na fila ou com erro continua na lista. Sem nenhum agente instalado, a lista completa aparece.
- Tela inicial: memória, armazenamento, projetos e terminal ficam num bloco "Sistema" recolhível (começa recolhido e lembra o estado), com um aviso visível quando falta memória ou espaço.
- Antigravity (agy): os limites de uso (5 horas e semanal do grupo Gemini; o grupo Claude/GPT no painel de detalhes) aparecem no chat e na linha do agente, lidos pelo `/usage` do próprio agy no máximo a cada 10 minutos.
- Chat: o chip de limites fica logo depois da pasta e continua visível com o teclado aberto.
- Confirmação ao "Encerrar tudo", instalação inicial (Setup) mais clara, Ajustes reorganizados e aviso de notificações.
- Chat do agy: com "Aprovar tudo" os membros do /swarm não travam na permissão; esperar os membros não conta como travamento. Chat ACP: sem erro de ajuste de modelo quando o agente dorme ou para.
- Testes de emulador estabilizados (Home, chip de limites e perguntas do Claude).

## 1.30.1

- Chat: corrige a largura das bolhas das mensagens enviadas quando exibem horário (antes o texto podia ficar espremido na largura do carimbo de hora).

## 1.30.0

- Chat: as mensagens e respostas agora mostram o horário (respeitando o formato 12h/24h do Android) e um separador de dia ("Hoje", "Ontem", data) sempre que a conversa atravessa dias. O histórico do Claude lê a data e hora gravadas de cada mensagem; em agentes ACP, mensagens antigas sem horário no protocolo ficam sem carimbo, sem chutar data.
- Exportação do chat: o Markdown salvo passa a incluir data e hora nas mensagens que têm horário conhecido.

## 1.29.0

- Chat: "Continuar com outro agente" (no menu ⋮ e no atalho quando a cota acaba) monta um resumo editável com pedido original, últimas mensagens, plano, última falha, branch/worktree, `git diff --stat` e arquivos alterados, sem enviar sozinho. A lista de agentes é ordenada pelo uso da cota e o campo avisa se encontrar possíveis segredos no texto.
- Tela inicial: cartão de aviso quando as notificações do app estão desligadas no Android, levando direto aos ajustes de notificação (some assim que são ligadas).
- Memória: o app reage na hora aos avisos de falta de memória do Android (`onTrimMemory`) para pôr agentes ociosos para dormir, e a leitura do uso de memória na Home e no painel de trabalhos agora roda fora da thread principal.
- Chat: as ações dos avisos da conversa (Continuar, Trocar de modelo, Continuar com outro agente, Detalhes e links) agora são botões maiores (48 dp) para facilitar o toque.
- Histórico do chat: conversas sem título são puladas antes do limite da lista (evita abrir conversa nova sem aviso ao retomar a última do Claude).
- Correções no terminal, serviço e CI: cancelamento da digitação lenta ao trocar de sessão ou sair, `stderr` isolado por execução do agente, debounce ao atualizar o DNS da rede e publicação da `nightly` pela API sem guardar credenciais no git.

## 1.28.3

- Chat do agy: o aviso "O agente segue esperando algo em segundo plano" some quando o agente termina o que estava em segundo plano e responde sozinho. Antes podia ficar na tela por até uma hora, com a resposta mostrando o cursor de digitação parado.

## 1.28.2

- Chat do agy: ao acordar do sono, o agente volta com o modelo que o chat usava (antes voltava ao padrão e podia dar cota esgotada). A primeira mensagem espera o modelo ser reaplicado, sem prender a fila mais de 15 s.
- Chat do agy: o aviso "O agente segue esperando algo em segundo plano" some quando o agente responde depois de terminar o que estava em segundo plano. Antes podia ficar na tela por até uma hora.
- Chat ACP: o Histórico avisa que está carregando e não repete o pedido.
- CI: o gitleaks procura segredos no código e no histórico.

## 1.28.1

- Chat do Claude: ao retomar uma conversa, o contexto não mostra mais 100% falso. O app lembra a janela de contexto de cada modelo e, enquanto não a conhece, esconde o percentual em vez de chutar.

## 1.28.0

- Chat do agy: quando o agente acorda sozinho depois de um comando em segundo plano e pede aprovação de uma ação, o pedido não chegava ao app e o chat parecia parado. Agora o app avisa ("O agente espera sua aprovação para rodar…") com o link Continuar; com o "Aprovar tudo" ligado, continua sozinho.
- "Aprovar tudo" pode ser lembrado entre chats, por agente (Claude, agy, OpenCode e os outros), por uma opção nas Configurações. Vem desligada; desligar a opção esquece o que estava salvo.
- Chat do Claude: o modo de permissão que você escolheu passa aos chats seguintes (como já era nos outros agentes).

## 1.27.0

- Chat do agy: enquanto o app acompanha algo que o agente deixou em segundo plano (um comando longo, um CI), a faixa de status mostra um spinner e o aviso de que o resultado aparece sozinho. Antes o chat parecia parado.

## 1.26.0

- Chat do agy: o resultado de comandos e subagentes em segundo plano (um download, um `gh run watch`) agora volta ao chat sozinho. O agy fecha o canal de atualizações no fim do turno; depois dele, o app relê a conversa a intervalos e mostra só o que é novo, sem você enviar nada. O chat também não dorme enquanto espera.

## 1.25.0

- Chat: quando a cota de um modelo acaba (erro 429, comum no agy, onde alguns modelos têm cota separada), o aviso explica e traz o link "Trocar de modelo", que abre o seletor.

## 1.24.0

- Chat: o "Aprovar tudo" e o modo de permissão não se perdem mais quando o agente dorme ou é reiniciado. O modo do agy e dos outros agentes ACP fica guardado por agente, como o modelo.
- Chat do agy: não dorme enquanto tiver um acompanhamento agendado (`schedule`, usado para vigiar um CI); dormir fechava o processo e o agendamento sumia.
- Chat do agy: o subagente (`invoke_subagent`) aparece como Subagente, com função, tipo e pedido. O agy não informa o andamento dele, só o início e o fim.

## 1.23.0

- Chat: o modelo e o nível de raciocínio escolhidos em cada agente ACP (agy, Codex, OpenCode e outros) ficam guardados e valem em toda conversa nova; antes voltavam ao padrão do agente. Nos Ajustes, "Modelo padrão dos outros agentes" mostra e limpa o que está guardado.
- Chat: "Aprovar tudo" no chip de modo, para qualquer agente. O app permite uma vez cada pedido de permissão, nunca "sempre", e deixa um rastro no chat. Desligado por padrão, pede confirmação e não persiste; perguntas ao usuário e aprovação de plano continuam com você.
- O Wi-Fi fica ativo junto com o processador (ajuste "Manter o processador ativo"), para o Android não derrubar a conexão dos agentes com a tela apagada.

## 1.22.0

- Telas largas: o conteúdo fica centralizado com largura máxima (720 dp; 840 dp no chat; Mudanças sem limite).
- Projetos: mostra quantos arquivos sem commit cada repositório tem, e a tela abre pela tela inicial.
- Acessibilidade: alvos de toque de 48 dp, listas dos Ajustes em painel, cor de erro e contraste do texto melhores.
- Release com R8: remove código e recursos não usados, sem ofuscar; o app fica menor.
- Correções: a busca da conversa do Claude não trava a tela, o vigia de links é recriado, a CPU acorda na hora, a integração do Linux sai da thread principal e os anexos são gravados de forma atômica.

## 1.21.0

- Chat: chip do modo de permissão no fim da barra de atalhos, com nomes simples e troca na hora (agy, Claude e demais agentes com modos).
- Chat: pedido de permissão mais simples, um cartão enxuto com Detalhes; a faixa de aviso só aparece quando o cartão sai da tela.
- Antigravity CLI (agy): caminho legível no pedido de permissão, nomes das ferramentas traduzidos e sem mensagem duplicada.
- Chat ACP: o pedido de permissão de um agente que dormiu (ou foi parado) e voltou não some mais; antes o chat parecia travado, com o agente esperando uma resposta que não aparecia.
- Teste do emulador: o Claude falso grava o arquivo da conversa, para cobrir a retomada com --resume.

## 1.20.0

- Antigravity CLI (agy): agora tem chat, pelo servidor ACP que vem no próprio CLI (`agy acp`); o primeiro login abre o terminal para colar o código da conta Google.
- Chat do OpenCode: cada subagente aparece num cartão com agente e descrição, estado com o tempo, ações recolhidas e o resultado ao terminar; a faixa de status resume quantos subagentes há e quantos rodam. O pedido de permissão de um subagente mostra quem pediu, e o cartão indica que espera a sua resposta.
- Chat: faixa de status honesta, com relógio do turno e do tempo de cada ação do agente; um único pedido de permissão por vez, com o risco e fila para os seguintes.
- Chat: /clear e /reset aparecem nas sugestões de comandos.
- Conversas: apagar todas (no chat e no painel do projeto) e apagar uma pelo painel; uma conversa sem arquivo não é mais retomada (isso causava o erro código 1).
- Agentes: os comandos rodados pelo app não usam paginador nem pedem resposta interativa.
- Mais testes no emulador (exportar conversa, encerrar trabalho isolado, Mudanças, limites, Consumo do OpenCode, tela inicial e terminal).

## 1.19.0

- Projetos: cada projeto mostra quanto ocupa e, no painel, o total separado em git e dependências. O painel também lista as conversas do Claude do projeto (tocar abre a conversa) e apaga as paradas há mais de 30 dias, só com o projeto fechado.
- Projetos: Apagar dependências (node_modules, .venv e parecidos), com a lista das pastas antes de confirmar; nunca entra no .git nem segue links.
- Chat: Buscar nas conversas (Histórico do Claude), com o trecho onde a palavra aparece; Exportar conversa em Markdown, no arquivo que você escolher; os anexos ainda não enviados ficam no rascunho do trabalho e voltam ao reabrir.
- Chat: encerrar um trabalho isolado trava a pasta até o git terminar, para nenhum chat reabrir nela no meio, e não fica esperando para sempre um agente que não fecha.
- OpenCode, Contas e chaves: a lista vem do próprio opencode (sem precisar do sqlite3); antes de conectar, o app pergunta ao provedor se a chave vale, sem gastar nada, e oferece digitar de novo quando ela é recusada.
- OpenCode: Consumo nos Ajustes do chat (tokens e custo por modelo nos últimos 7 dias); limites do OpenCode Go (5 horas, semanal e mensal) no chat e no cartão, com aviso a 90%; e, quando o limite grátis acaba, um aviso com o que fazer e o link do OpenCode Go.
- OpenCode: nenhum comando do app deixa o servidor do opencode rodando em segundo plano.
- Clone e cópia: o progresso volta à tela quando você retorna (a não ser que tenha mandado para segundo plano), e o aviso de falha abre o log.
- Testes no emulador para o painel do projeto, a busca e o rascunho com anexos.

## 1.18.0

- Projetos: tela nova, aberta pelo cartão de armazenamento da tela inicial, com a lista de ~/projetos e, para cada um, Renomear, Duplicar e Excluir. Antes de renomear ou excluir, os chats e terminais da pasta são fechados, e nenhum chat abre nela até o fim.
- Renomear leva junto as conversas do Claude (o continuar segue funcionando), os rascunhos e a compactação de cada trabalho; as conversas de outros agentes ficam no nome antigo.
- Excluir pede o nome do projeto digitado e mostra os arquivos sem commit; um trabalho isolado sai pelo git. Apagar as conversas do Claude é opcional. Um repositório com trabalhos isolados não se renomeia nem se exclui antes deles.
- Duplicar copia a pasta inteira (também o que está fora do git, sem seguir links e sem os trabalhos isolados) em segundo plano, com Cancelar, e confere o espaço livre antes.
- Mudanças: Atualizar do remoto (git pull só avançando a branch), com explicação quando as branches se separaram ou há mudanças sem commit no caminho.

## 1.17.0

- Chat do Claude: perguntas do agente (AskUserQuestion) viram um cartão com as opções, uma por pergunta, com "Outra resposta…" para escrever; o plano (ExitPlanMode) aparece formatado, com Aprovar plano ou Continuar planejando, e o aviso não oferece mais "Permitir" para ele.
- Chat: um segundo Parar encerra o agente que não responde ao primeiro. Agente ACP que não abre a conversa em 5 minutos avisa, em vez de ficar subindo para sempre. Uma mensagem estranha do agente não trava o turno nem deixa um pedido sem resposta.
- Chat: anexos e o que foi compartilhado não somem nem se duplicam quando a tela é recriada (girar, trocar o tema). Histórico com o agente ACP dormindo avisa em vez de falhar; copiar que falha avisa.
- OpenCode, Contas e chaves: a lista é lida no celular mesmo com o banco ocupado, e uma consulta que falha não aparece como "nenhuma conta"; o login é conferido antes de dizer que deu certo; conta sem rótulo se remove pelo terminal.
- Git e clone: leituras do git (status, diff, log) têm tempo limite de 2 minutos, com aviso próprio; endereço de repositório com senha ou token é recusado.
- Serviço: aba de terminal encerrada não segura mais o aviso do serviço; backup roda em primeiro plano e o aviso diz que está em andamento. A limpeza automática espera terminais e agentes pararem, e uma busca que falha não apaga nada.
- Telas: a barra de cima ficou legível no tema claro, e trocar claro/escuro no Android redesenha as telas abertas.
- Linux também em x86_64 (Chromebooks e emuladores).
- Reforços: extração da imagem do Linux mais segura, restaurar backup nunca mexe em ~/celular, títulos e blocos de código do Markdown corrigidos.
- Testes automáticos num emulador (telas, instalação do Linux, chats do Claude e do OpenCode, contas, serviço), com agentes falsos e sem nenhum dado pessoal.

## 1.16.0

- Espaço no Linux: o painel ganhou uma barra com Linux e agentes, conversas, projetos e o que pode limpar, uma lista das maiores pastas (a partir de 50 MB) e o espaço livre do celular. As legendas ficaram curtas.
- Liberar espaço: também apaga o que está parado há mais de 7 dias em /tmp (entradas inteiras sem nenhum arquivo, socket ou pasta mexido nesse prazo; nunca /tmp/claude-0 em si, .X11 e .ICE). As saídas de tarefas antigas do Claude Code chegaram a ocupar 17 GB.
- Limpeza automática: no máximo uma vez por dia, com o Linux instalado e nada instalando, atualizando ou limpando. Dá para desligar nos Ajustes ("Limpar sozinho uma vez por dia").
- Liberar espaço nos Ajustes ficou muito mais rápido: o Debian não é mais varrido três vezes; o próprio script informa quanto liberou.
- Chat do OpenCode: painel Contas e chaves (adicionar chave, remover, voltar ao plano free).
- Chat ACP: reabrir uma conversa que já está na tela não refaz nem duplica o histórico, e uma faixa avisa "Recarregando conversa…" enquanto o agente recarrega a sessão.

## 1.15.0

- Limites do plano: quando o limite de 5 horas ou o semanal passa de 90%, chega um aviso (uma vez por período). O cartão do Claude e o do Codex na tela inicial mostram o uso, em vermelho a partir de 80%.
- Chat: trocar modelo, esforço, compactação automática, conversa ou começar outra espera o agente terminar a resposta e as tarefas em segundo plano, em vez de cortá-las.
- Chat: o agente que fecha no meio da resposta avisa uma vez só (também nos agentes ACP) e oferece Continuar; o Continuar não aparece numa conversa que você já continuou. Agente ACP que não responde ao iniciar avisa em 2 minutos.
- Chat ACP: uma opção de permissão de tipo desconhecido aparece com o nome dado pelo agente, por último, e não vira mais "Permitir".
- Memória: servidores que o agente solta (nohup, setsid) continuam contando como dele, e o trabalho não dorme com eles rodando. A linha de cada trabalho não mostra mais "0 processo".
- Liberar espaço: roda em primeiro plano, nunca duas ao mesmo tempo, e o aviso do serviço diz que está limpando. O painel de espaço conta as conversas do Hermes e do oh-my-pi.
- Correções: uma pasta ~/celular com arquivos é guardada ao lado (celular.antigo-<data>) em vez de apagada; fotos giram pela orientação também no Android 8 e 9; desinstalar nunca apaga arquivos de projeto; nomes de worktree que o git recusa são recusados antes; a faixa de segundo plano não fica com texto vazio.
- Painéis: ação Fechar pelo leitor de tela, e o título de uma linha não é mais espremido pelo valor à direita.
- Capturas de tela novas no README.

## 1.14.0

- Chat: compactação automática configurável, nos Ajustes (geral) e em cada trabalho (menu ⋮ ou chip de contexto): padrão do agente, desligada (no Claude) ou ao chegar a 50, 60, 70, 80 ou 90% do contexto. No Claude, quem compacta é o próprio Claude Code; nos outros agentes, o app manda /compact ao fim da resposta.
- Liberar espaço: uma limpeza só, na tela inicial e nos Ajustes, que apaga apenas o que os programas baixam de novo sozinhos (caches de download, temporários de navegador e versões antigas do Claude Code, mantendo a atual, a mais nova e as em uso). Não apaga mais navegadores de teste nem pacotes do npx. O painel de espaço mostra quanto dá para liberar.
- Painéis: puxar para baixo pela alça, título ou texto fecha o painel.
- Espaço: a linha de limpar diz por que está desligada (nada a limpar, ou instalação/atualização em andamento).

## 1.13.0

- Tela inicial: com chats abertos, uma barra mostra a memória do celular dividida entre agentes, outros apps e livre, e quanto dá para usar antes de o Android começar a fechar apps. Cada trabalho mostra quanto usa (≈ 420 MB · 6 processos) ou que está dormindo; o painel ⇄ do chat também.
- Tela inicial: o app guarda até onde cada agente costuma chegar de memória e diz se cabe mais um, quanto pôr os parados para dormir libera ou que não cabe. O painel ao abrir mais um agente também usa essa conta.
- Chat: no Claude e no Codex, um chip mostra quanto dos limites de 5 horas e semanal do plano já foi usado; tocar nele mostra quando cada um renova. Os outros agentes não informam limites.
- Tela inicial: o cartão de armazenamento mostra o espaço livre do celular e, em "Ver o que ocupa espaço", o Linux dividido em projetos, conversas dos agentes, caches e o resto, com Limpar caches (não apaga conversas, logins nem projetos).
- Correção: tocar em Parar não mostra mais o cartão "O agente encontrou um erro" (no Claude e nos outros agentes).

## 1.12.1

- Chat: com o teclado aberto, a conversa ganha espaço. Os atalhos acima da caixa somem, a faixa de segundo plano fica em uma linha (tocar nela continua abrindo o painel para parar), a caixa de texto vai até 3 linhas (o resto rola dentro dela) e o título mostra só a pasta e o branch. Ao fechar o teclado, tudo volta.
- Chat: o botão ↓ ficou menor e semitransparente, para tapar menos a conversa; a área de toque continua do mesmo tamanho.
- Correção: o botão ↓ vai sempre até o fim da conversa. Antes, com respostas mais altas que a tela, parava em pontos do meio, e tocar de novo subia ou descia a lista.

## 1.12.0

- Chat: subagentes e comandos que o Claude deixa rodando em segundo plano aparecem na faixa acima da caixa de texto, com o que cada um faz agora, mesmo depois do fim da resposta. Com eles, o trabalho conta como Trabalhando e não dorme para liberar memória.
- Chat: tocar na faixa abre um painel para parar uma tarefa em segundo plano ou todas. O Parar de sempre continua parando só a resposta do agente principal, e as mensagens seguem indo para ele.
- Chat: quando o Claude volta a trabalhar sozinho (um subagente terminou), aparece Trabalhando… e chega o aviso de resposta pronta.
- Chat: enviar uma mensagem leva a conversa até ela, e a resposta aparece logo abaixo. Lendo mais para cima, o botão ↓ volta à última mensagem.

## 1.11.1

- Correção: o toque na notificação "Linux rodando" volta para a tela em que você estava; com o app fechado, abre o chat mais recente (com a tela inicial embaixo) ou a tela inicial. Antes abria sempre o terminal e, só com chats abertos, criava um terminal novo.

## 1.11.0

- Tela inicial: os agentes instalados aparecem primeiro na lista, e os outros vêm depois.
- Tela inicial: Atualizar todos, ao lado do título Agentes, atualiza de uma vez os agentes que pedem atualização, um por vez.
- Agentes: instalar, atualizar ou desinstalar com outra tarefa rodando entra na fila (instalações ao mesmo tempo disputam o apt e a memória). O cartão mostra "Na fila para instalar/atualizar/desinstalar" e Cancelar tira da fila; ao cancelar a tarefa em andamento, Cancelar todos para a fila inteira.
- Avisos: com a fila, um aviso só quando ela termina, mostrando a falha se houve uma.
- Correção: agentes sem versão no npm (Hermes, Antigravity) não voltam mais a pedir Atualizar quando a atualização termina com a tela inicial fechada.

## 1.10.0

- Memória: os comandos que os agentes rodam (navegador de testes, builds, servidores) cedem primeiro quando a memória acaba. O Android encerra o comando, que falha com "Killed", e o agente continua.
- Memória: agentes parados dormem para liberar memória (memória apertada, tempo parado escolhido nos Ajustes ou para abrir outro agente) e aparecem como Dormindo; a próxima mensagem os acorda na mesma conversa. Quem trabalha, espera você ou tem comandos rodando não dorme.
- Memória: Agentes ao mesmo tempo, nos Ajustes: automático pela RAM do celular (até 4) ou de 1 a 4. Aviso de pouca memória com o trabalho que mais usa, e um painel ao abrir mais um agente com a memória apertada.
- Memória: o app orienta os agentes (Claude, Codex, OpenCode, Qwen, Pi e outros) a rodar um navegador de testes por vez e fechá-lo ao terminar, nas instruções globais de cada um. Desliga nos Ajustes.
- Chat: o erro 137 explica que o Android encerrou o agente por falta de memória e que dá para continuar a conversa.
- Chat: ao digitar "/", sugestões começando por /new, /resume e /compact (o app executa na hora), seguidas dos comandos do agente, agora também no Claude. /new, /clear e /reset digitados abrem a Nova conversa; /resume abre o Histórico.
- Chat: aviso quando a conversa é compactada, e o "Trabalhando…" não fica mais preso depois do /compact.

## 1.9.0

- Novo projeto: no Novo trabalho da tela inicial e no seletor de pasta do chat, cria uma pasta em ~/projetos com git init e, com login no gh ou no glab, o repositório privado no GitHub ou no GitLab. O chat abre direto nela.
- Clonar um repositório: cole o endereço (https ou ssh) e o app copia o repositório para uma pasta nova, com progresso, Cancelar e Em segundo plano (um aviso chega quando termina). Falhas mostram o registro com uma dica (login, chave ssh, ssh ausente, repositório não encontrado).
- Mudanças: repositório remoto. Vincular um endereço, enviar (git push), trocar o endereço e desvincular; sem remoto, criar no GitHub ou no GitLab (privado ou público), ou entrar e instalar o gh e o glab pelo terminal.
- Chat: o texto ainda não enviado fica como rascunho de cada trabalho e volta ao reabrir o chat.

## 1.8.0

- Painel que sobe de baixo, no alcance do polegar, no lugar das listas em diálogo: ajustes do chat, pastas, trabalhos, histórico, ações do resumo, menu do agente e compartilhar. Cada opção tem uma frase explicando e o valor atual.
- Chat: o título mostra o trabalho (agente, pasta e branch) e abre a troca de trabalho; o menu ⋮ tem texto (Nova conversa, Histórico, Trabalhos, Mudanças, Encerrar trabalho isolado, Ajustes do chat).
- Chat: barra de atalhos acima da caixa de texto com a pasta, o modelo e o esforço, a visualização, o contexto (com aviso e Compactar agora a partir de 80%) e o número de mudanças do git.
- Chat: o pedido de permissão fica fixo acima da caixa de texto, com Permitir, Recusar e Detalhes.
- Tela inicial: botão Novo trabalho (agente, pasta e, num repositório, direto ou numa cópia isolada); quem espera você aparece primeiro e em destaque.
- Mudanças: botão para pedir ao agente que revise e faça o commit.
- Acessibilidade: o leitor de tela anuncia resposta pronta, pedidos de permissão e erros com o chat aberto; vibração opcional no fim da resposta; tamanho do texto do chat nas configurações; fechar um trabalho que está rodando pede confirmação.

## 1.7.0

- Trabalhos: cada par agente + pasta é um trabalho, e até 3 rodam ao mesmo tempo sem um parar o outro. O botão ⇄ no chat alterna entre eles; trocar de pasta abre outro trabalho e deixa o anterior rodando. A tela inicial mostra cada trabalho com o estado (Trabalhando, Esperando você, Pronto, Parado) e, com 4 ou mais, filtros por estado e por pasta.
- Trabalho isolado (git worktree): no seletor de pasta, cria uma cópia de trabalho do repositório numa branch própria (jangada/<nome>). Encerrar junta na branch do repositório, descarta (com confirmação) ou mantém.
- Mudanças (git), nos ajustes do chat: arquivos alterados, diff colorido de cada um e commit com mensagem.
- Avisos: o pedido de permissão mostra o que o agente quer fazer e tem os botões Permitir e Recusar (Permitir pede o desbloqueio do celular no Android 12 ou mais novo). Cada trabalho tem o próprio aviso.

## 1.6.0

- Chat: nos ajustes do chat, a linha Pasta escolhe em que repositório de ~/projetos o agente trabalha (ou todos os projetos, como antes), mostrando a branch do git. O título do chat mostra a pasta, e dá para criar uma pasta nova ali.
- Cada pasta tem o próprio histórico de conversas; o terminal aberto a partir do chat (e o agente aberto pela tela inicial) entra na mesma pasta, e o Claude confia nela sem perguntar.
- Trocar de pasta com o agente trabalhando pede confirmação. Os anexos continuam em ~/projetos/anexos, e o Claude os lê de qualquer pasta.

## 1.5.0

- Chat: modos de visualização nos ajustes do chat. Detalhado mostra o raciocínio do agente e o começo da saída de cada ação; Normal fica como antes; Resumo junta as ações de cada resposta numa linha ("9 ações · 5× Comando, 3× Editar"), que abre a lista num toque.
- Chat: mensagens enviadas com o agente ocupado esperam na fila e saem quando ele termina. Parar, ou um erro no turno, descarta a fila; a mensagem não enviada volta para a caixa com um toque.
- Chat: o título mostra quanto do contexto a conversa já usa (Claude e agentes ACP que informam), e um atalho para compactar aparece quando passa de 80%.

## 1.4.0

- Chat: tocar numa ação mostra o resultado dela (saída do comando, arquivo lido, resposta da ferramenta), já limpo e cortado no começo e no fim quando é grande. Ações que falharam mostram a primeira linha do erro na própria conversa. Vale para o Claude, os agentes ACP e as conversas reabertas.
- Terminal: ao abrir um agente, o app espera a confiança na pasta de projetos ser gravada, e o Claude não pergunta de novo.

## 1.3.0

- Tela inicial: cartão de boas-vindas (some ao tocar em Entendi), menos redesenho e versões do npm guardadas por 1 hora.
- Chat: agentes ACP sugerem os comandos / ao digitar; Parar no Claude recusa as permissões pendentes e respeita o cancelamento do agente; "limite de passos" e outros erros com mensagem clara; o histórico reaberto mostra as ações que falharam.
- Acessibilidade: botões do chat e teclas extras com 48 dp, estado do Ctrl/Alt e erros anunciados pelo leitor de tela.
- Segurança: anexos e integração não seguem links nas pastas do Linux; extração de imagens com limites; chave de API ilegível aparece como tal; a saída dos agentes não vai mais para o log do sistema; no máximo 3 links abertos direto a cada 30 s.
- Instalação do Linux: falta de espaço tem a mensagem certa e downloads pela metade são apagados.
- Restaurar um arquivo que não é backup mostra o erro real.
- Terminal: a confiança na pasta do Claude é feita fora da thread principal (sem travar com ~/.claude.json grande).
- Seletor de anexos moderno; células de tabela cortadas ganham reticências; notas dos agentes sem prazo.
- Repositório: release com SHA-256 do APK, CI confere o proot dentro do APK e vigia semanalmente as URLs de instalação; código morto removido e preferências organizadas.

## 1.2.0

- Chat: pedidos de edição mostram o diff (linhas removidas e adicionadas), a lista de tarefas do Claude aparece como plano, e o cartão de permissão mostra sempre o comando, com o pedido inteiro num toque.
- "Sempre permitir" num comando do terminal vale só para aquele comando; o botão diz o que libera.
- Chat dos agentes ACP: falha ao iniciar não trava mais o envio; avisa quando o agente começou conversa nova sem lembrar das anteriores; apagar ou listar conversas com erro mostra o motivo.
- Markdown não apaga mais os "_" de nomes como ANTHROPIC_API_KEY.
- Fotos anexadas chegam ao agente na orientação certa.
- Compartilhar aceita só arquivos vindos de apps (content://), até 20 itens e 100 MB por arquivo.
- Tela inicial: uma falha do Linux na verificação não apaga mais a lista de agentes instalados.
- Terminal: tocar em pontuação não abre um link qualquer.
- Textos e acessibilidade: instalação do Linux avisa que roda em segundo plano, apagar chave de API pede confirmação, e o leitor de tela lê o agente no título do chat.
- Repositório: lint no CI, tempos limite, Dependabot para o Gradle e novos testes.

## 1.1.1

- Desinstalar remove o programa de todos os agentes (Hermes, Qwen Code, Codex, Pi, OpenClaw, oh-my-pi e Antigravity), mantendo configurações e logins.
- Anexos com nome longo mantêm a extensão, e uma cópia que falha no meio é apagada.
- A escolha do backup (tudo ou só projetos) não se perde se a tela for recriada.
- Textos: esforço padrão como "Padrão" e mensagem inicial do chat mais precisa.

## 1.1.0

- Avisos: o celular avisa quando o agente pede permissão ou login, termina a resposta ou dá erro com o chat fora da tela, e quando uma instalação de agente acaba.
- Compartilhar: mande fotos, arquivos e textos de qualquer app direto para o chat de um agente.
- A instalação do Linux continua com a tela apagada ou em outro app, mostra o progresso na notificação e avisa quando termina.
- O Debian usa o DNS da rede do celular (Wi-Fi, dados ou VPN), com DNS públicos de reserva: instalações funcionam em redes que bloqueiam o DNS do Google.
- Capturas de tela e ícone para o README e as lojas; actions do CI atualizadas.

## 1.0.3

- Instalações, atualizações e desinstalações de agentes têm botão Cancelar.
- Reinstalar o Linux e restaurar backup esperam instalações e chat terminarem de verdade antes de apagar ou sobrescrever.
- A notificação fixa só aparece com terminal, chat ou instalação em andamento.
- Chat mais leve em respostas longas; com o Claude Code aberto no terminal, o chat abre uma conversa nova em vez de gravar na mesma.
- Histórico mantém mensagens que começam com "<"; apagar uma conversa fecha o chat antes.
- Erros do chat dizem o que fazer, com a saída técnica em Detalhes.
- Tela inicial redesenha menos durante uma instalação; barras e botões não cortam o texto com fonte grande.
- Repositório: publicação separada do build, Gradle wrapper, actions fixadas, notas da versão em português e inglês, licenças completas.

## 1.0.2

- Chaves de API só para os agentes: instalar, atualizar e desinstalar rodam sem elas no ambiente. Nomes reservados (PATH, HOME...) são recusados.
- Links abertos pelos agentes: só http/https e só arquivos pequenos; backup e restauração nunca deixam o tar pendurado.
- Chat: o texto dos subagentes do Claude não entra mais na resposta; ao parar o agente, permissões pendentes são canceladas; login com Cancelar e tempo limite.
- Chat dos agentes ACP: o adaptador não é instalado duas vezes, o envio espera ele ficar pronto, e a falha tem Tentar de novo e Detalhes.
- Instalação: um download que falha no "curl | bash" agora falha a instalação, e downloads travados são detectados.
- Telas: âmbar com contraste no tema claro, botões de 48dp, ✕ para fechar abas, teclas extras com descrição para leitor de tela, faixa de volta ao chat depois do login, temas do terminal traduzidos.
- Texto de privacidade corrigido.

## 1.0.1

- Chat abre mais rápido: integração com o Linux, conversa mais recente e histórico são lidos fora da thread principal. O terminal não copia mais o proot a cada abertura.
- Chat dos agentes ACP mais estável: ao fechar e reabrir, nada da execução anterior (pedidos, fila, estado) vaza para a nova.
- Mensagens do chat, nomes das ferramentas, avisos da instalação e créditos traduzidos para o inglês.
- Versões fixas do proot (Termux) e da imagem do Debian: toda instalação nova recebe o mesmo sistema.
- Testes automáticos no build (leitor de tar, receitas e scripts, histórico, traduções).

## 1.0.0

Primeira versão pública.

- Linux Debian dentro do app, instalado com um toque.
- Catálogo com 10 agentes: Claude Code, Antigravity CLI (agy), Codex, OpenCode, Pi, oh-my-pi, Qwen Code, Hermes Agent, Command Code e OpenClaw.
- Chat para o Claude Code e para os agentes compatíveis com o Agent Client Protocol, com permissões, anexos, histórico e troca de modelo.
- Terminal com abas, teclas extras, caixa de texto com corretor e voz, temas de cores.
- Login guiado, segundo plano, arquivos do celular, chaves de API com criptografia, backup e limpeza de espaço.
- Modo Simples e Modo Pro, tema claro, escuro ou do sistema.
