# Solução de problemas

*[English](TROUBLESHOOTING.md)*

- **proot / EACCES ao abrir o Linux:** o app precisa rodar a partir da pasta dele (targetSdk 28 de propósito). Reinstale o Linux em Ajustes; se persistir, informe o modelo e a versão do Android.
- **apt ou rede sem DNS:** troque de Wi‑Fi para dados móveis (ou o contrário) e tente de novo; o app atualiza o DNS ao mudar de rede.
- **Sandbox do Codex falha:** dentro do proot não há sandbox do kernel; use o modo sem sandbox do agente.
- **Erro 137 / "Killed":** o Android encerrou o agente. Pode ser pouca memória ou, no Android 12 ou mais novo, o limite de 32 processos somando todos os apps. Feche outros trabalhos ou apps e rode de novo; se voltar a acontecer, veja como tirar o limite em Ajustes › Avançado › Limite de processos.
- **Debian corrompido:** em Ajustes, faça o backup completo com senha (ele não depende do Debian), use **Reinstalar e manter os projetos** e restaure o backup para trazer os logins e as conversas de volta.
- **O app fecha ao abrir:** depois de duas vezes seguidas aparece uma tela de recuperação, que salva os projetos, volta os ajustes ao padrão e copia o erro para você relatar.
