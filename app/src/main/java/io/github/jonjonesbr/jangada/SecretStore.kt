package io.github.jonjonesbr.jangada

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Chaves de API guardadas com criptografia. A chave que cifra fica no
 * Android Keystore (hardware do celular, quando disponível) e nunca sai
 * dele; no armazenamento do app só fica o texto cifrado.
 *
 * As chaves viram variáveis de ambiente (ex.: OPENAI_API_KEY) nas sessões
 * e nos chats abertos depois de salvas.
 */
class SecretStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val settings = AppSettings(context)

    fun names(): List<String> = prefs.all.keys.sorted()

    fun has(name: String) = prefs.contains(name)

    /** Nomes salvos nas preferências que não puderam ser decifrados (ex.: Keystore reiniciado). */
    fun unreadableNames(): List<String> = names().filter { prefs.contains(it) && get(it) == null }

    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP)
        synchronized(LOCK) {
            prefs.edit().putString(name, blob).apply()
            environmentCache = null
        }
    }

    fun get(name: String): String? = runCatching {
        val blob = prefs.getString(name, null) ?: return null
        val (iv, data) = blob.split(":", limit = 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    fun remove(name: String) {
        synchronized(LOCK) {
            prefs.edit().remove(name).apply()
            environmentCache = null
        }
        // Uma chave nova com o mesmo nome começa valendo para todos.
        settings.setKeyAgents(name, null)
    }

    /**
     * As chaves que o agente [agentId] recebe, decifradas, como "NOME=valor" para o ambiente do Linux.
     * null = o terminal que a pessoa abre: todas.
     */
    fun environment(agentId: String?): List<String> = forAgent(everything(), agentId, settings::keyAgents)

    /** Todas as chaves (nomes reservados ficam de fora), em cache até uma ser salva ou removida. */
    private fun everything(): List<String> = synchronized(LOCK) {
        environmentCache ?: names()
            .filterNot { isReserved(it) }
            .mapNotNull { name -> get(name)?.let { "$name=$it" } }
            .also { environmentCache = it }
    }

    /** A chave do Keystore fica guardada depois da primeira vez (abrir o Keystore é caro). */
    private fun key(): SecretKey = synchronized(LOCK) {
        cachedKey ?: loadOrCreateKey().also { cachedKey = it }
    }

    private fun loadOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ALIAS = "jangada_secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        val VALID_NAME = Regex("""^[A-Z_][A-Z0-9_]{1,63}$""")

        /** Protege a chave e o cache: a chave é criada uma vez só (criar de novo perderia os dados). */
        private val LOCK = Any()

        @Volatile private var cachedKey: SecretKey? = null

        /** Resultado de [environment]; zerado em put e remove. */
        @Volatile private var environmentCache: List<String>? = null

        /**
         * Variáveis que o próprio app e o Linux usam (PATH, HOME...) ou que o
         * proot lê (LD_*, PROOT_*). Uma chave com esses nomes quebraria o ambiente.
         */
        private val RESERVED = setOf(
            "PATH", "HOME", "USER", "LOGNAME", "LANG", "TERM", "COLORTERM",
            "TMPDIR", "BROWSER", "SHELL", "PWD", "BASH_ENV", "ENV", "NODE_OPTIONS",
            "GIT_SSH_COMMAND", "SSH_ASKPASS", "GIT_ASKPASS",
        )

        /** Só as chaves de [environment] liberadas para [agentId]; sem escolha salva ([agentsOf] null), todos recebem. */
        internal fun forAgent(environment: List<String>, agentId: String?, agentsOf: (String) -> Set<String>?): List<String> =
            if (agentId == null) environment else environment.filter { entry ->
                agentsOf(entry.substringBefore('='))?.let { agentId in it } ?: true
            }

        fun isReserved(name: String): Boolean {
            val upper = name.uppercase()
            return upper in RESERVED || upper.startsWith("LD_") || upper.startsWith("PROOT_")
        }
    }
}
