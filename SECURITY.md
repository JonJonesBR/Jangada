# Segurança

## Como relatar uma vulnerabilidade
Não abra uma issue pública. Use "Report a vulnerability" na aba Security do repositório (relato privado do GitHub). Descreva o problema, a versão do app e como reproduzir.

## O que o app guarda
- Chaves de API ficam cifradas pelo Android Keystore; nunca em arquivos do repositório.
- O painel "Acesso pelo computador" é HTTP na rede local, protegido por PIN com bloqueio por endereço. Use só em redes em que você confia.
- A assinatura do APK é feita apenas no CI.

## Versões com correção
Só a última versão estável recebe correções de segurança.
