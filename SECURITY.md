# Security

*[Português](#segurança)*

## Reporting a vulnerability
Don't open a public issue. Use "Report a vulnerability" in the repository's Security tab (GitHub's private report). Describe the problem, the app version and how to reproduce it.

## What the app stores
- API keys are encrypted by the Android Keystore and never go into files of the repository.
- The "Computer access" panel is on the local network, HTTP by default, protected by a PIN with lockout by address. Use it only on networks you trust. API keys and the backup password are only accepted from the panel over HTTPS, which you turn on in the app.
- A backup with logins or keys is always a password-protected file, also when it is downloaded from the panel. The projects-only backup is a plain archive.
- The APK is signed only in CI.

## Supported versions
Only the latest stable version gets security fixes.

---

## Segurança

### Como relatar uma vulnerabilidade
Não abra uma issue pública. Use "Report a vulnerability" na aba Security do repositório (relato privado do GitHub). Descreva o problema, a versão do app e como reproduzir.

### O que o app guarda
- Chaves de API ficam cifradas pelo Android Keystore; nunca em arquivos do repositório.
- O painel "Acesso pelo computador" fica na rede local, em HTTP por padrão, protegido por PIN com bloqueio por endereço. Use só em redes em que você confia. Chaves de API e a senha do backup só são aceitas pelo painel com HTTPS, que você ativa no app.
- O backup com logins ou chaves sai sempre num arquivo com senha, inclusive quando baixado pelo painel. O backup só dos projetos é um arquivo comum.
- A assinatura do APK é feita apenas no CI.

### Versões com correção
Só a última versão estável recebe correções de segurança.
