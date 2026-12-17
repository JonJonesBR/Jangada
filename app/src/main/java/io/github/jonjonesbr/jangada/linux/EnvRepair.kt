package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Scripts do painel "Consertar ambiente": instalar openssh-client, gerar/ler chave SSH
 * e atualizar pacotes do Debian, reaproveitando o terminal existente.
 */
object EnvRepair {

    const val SSH_PUB_REL = "root/.ssh/id_ed25519.pub"

    fun installSshScript(): String =
        "apt-get update && apt-get install -y openssh-client"

    fun createSshKeyScript(): String =
        "mkdir -p ~/.ssh && chmod 700 ~/.ssh && " +
            "if [ -f ~/.ssh/id_ed25519 ]; then " +
            "echo 'Chave existente em ~/.ssh/id_ed25519.pub:'; cat ~/.ssh/id_ed25519.pub; " +
            "else " +
            "ssh-keygen -t ed25519 -N '' -f ~/.ssh/id_ed25519 && cat ~/.ssh/id_ed25519.pub; " +
            "fi"

    fun updateDebianScript(): String =
        "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y"

    /** Lê a chave pública SSH dentro de [rootfs] sem seguir links simbólicos; null se ausente. */
    fun readPublicKey(rootfs: File): String? {
        val file = File(rootfs, SSH_PUB_REL)
        val path = file.toPath()
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        return runCatching { file.readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()
    }
}
