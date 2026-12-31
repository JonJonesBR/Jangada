package io.github.jonjonesbr.jangada

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backup "novo aparelho": exporta e importa ajustes, presets e chaves de API cifrados por senha
 * (PBKDF2WithHmacSHA256 + AES-256-GCM), já que o Android Keystore não sai do aparelho.
 */
object EncryptedBackup {

    enum class Kind { DEVICE, COMPLETE, PLAIN }

    /** O tipo do arquivo, pelos 8 primeiros bytes: só ajustes e chaves, backup completo cifrado, ou .tar.gz. */
    fun kindOf(header: ByteArray): Kind {
        val data = DataInputStream(ByteArrayInputStream(header))
        if (header.size < 8 || data.readInt() != MAGIC) return Kind.PLAIN
        return if (data.readInt() == VERSION_STREAM) Kind.COMPLETE else Kind.DEVICE
    }

    internal const val MAGIC = 0x4A47424B // "JGBK"
    private const val VERSION = 1

    /** O backup completo (projetos, logins, ajustes e chaves) num fluxo cifrado; ver [SealedStream]. */
    internal const val VERSION_STREAM = 2
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 600_000
    /**
     * Mínimo para criar um backup: quem tem o arquivo pode testar senhas sem limite, e ele guarda logins e chaves.
     * Abrir não confere o tamanho: até a 1.55.0 o mínimo era 6.
     */
    const val MIN_PASSWORD_LENGTH = 10
    private const val TYPE_LONG = "long"
    private const val TYPE_FLOAT = "float"

    data class Payload(
        val settings: Map<String, Any?>,
        val secrets: Map<String, String>,
    )

    /** Teto do arquivo do backup do aparelho (só ajustes e chaves): um arquivo maior não é lido inteiro na memória. */
    const val MAX_DEVICE_BYTES = 8 * 1024 * 1024

    /** Lê o backup do aparelho até [max] bytes; acima disso falha sem carregar o resto. */
    internal fun readDevice(input: InputStream, max: Int = MAX_DEVICE_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > max) throw IOException("backup_too_large")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /** Acesso às chaves guardadas (o [SecretStore] no app; um mapa nos testes). */
    internal interface Secrets {
        fun has(name: String): Boolean
        fun get(name: String): String?
        fun put(name: String, value: String)
        fun remove(name: String)
    }

    /**
     * Restaura as chaves antes dos ajustes. Se gravar uma chave falhar, as já gravadas voltam ao que eram
     * (as que não existiam saem; as ilegíveis no Keystore não têm como voltar) e os ajustes ficam como estavam.
     */
    internal fun restoreDevice(payload: Payload, secrets: Secrets, importSettings: (Map<String, Any?>) -> Unit) {
        val existed = payload.secrets.keys.filter(secrets::has).toSet()
        val before = existed.associateWith(secrets::get)
        val written = mutableListOf<String>()
        try {
            for ((name, value) in payload.secrets) {
                secrets.put(name, value)
                written += name
            }
        } catch (e: Exception) {
            for (name in written) {
                runCatching {
                    val old = before[name]
                    if (name !in existed) secrets.remove(name) else if (old != null) secrets.put(name, old)
                }
            }
            throw e
        }
        importSettings(payload.settings)
    }

    fun encrypt(payload: Payload, password: String): ByteArray {
        require(password.length >= MIN_PASSWORD_LENGTH) { "Senha muito curta" }
        val plain = toJson(payload)
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plain)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            dos.writeInt(MAGIC)
            dos.writeInt(VERSION)
            dos.writeInt(PBKDF2_ITERATIONS)
            dos.writeInt(salt.size)
            dos.write(salt)
            dos.writeInt(iv.size)
            dos.write(iv)
            dos.writeInt(ciphertext.size)
            dos.write(ciphertext)
        }
        return out.toByteArray()
    }

    fun decrypt(blob: ByteArray, password: String): Payload {
        require(password.isNotEmpty()) { "Senha vazia" }
        val dis = DataInputStream(ByteArrayInputStream(blob))
        val magic = dis.readInt()
        require(magic == MAGIC) { "Formato de backup inválido" }
        val version = dis.readInt()
        require(version == VERSION) { "Versão de backup não suportada: $version" }
        val iterations = dis.readInt()
        require(iterations in 10_000..1_000_000) { "Parâmetro inválido" }
        val saltLen = dis.readInt()
        require(saltLen in 8..64) { "Salt inválido" }
        val salt = ByteArray(saltLen).also { dis.readFully(it) }
        val ivLen = dis.readInt()
        require(ivLen in 12..16) { "IV inválido" }
        val iv = ByteArray(ivLen).also { dis.readFully(it) }
        val ctLen = dis.readInt()
        require(ctLen in 16..(16 * 1024 * 1024)) { "Tamanho inválido" }
        val ciphertext = ByteArray(ctLen).also { dis.readFully(it) }

        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return fromJson(cipher.doFinal(ciphertext))
    }

    internal fun toJson(payload: Payload): ByteArray {
        val json = JSONObject().apply {
            put("version", VERSION)
            val settingsObj = JSONObject()
            // O JSON não distingue 1.0 de 1 nem Long de Int: o tipo desses números vai à parte.
            val typesObj = JSONObject()
            for ((k, v) in payload.settings) {
                when (v) {
                    null -> Unit
                    is Collection<*> -> settingsObj.put(k, org.json.JSONArray(v))
                    else -> settingsObj.put(k, v)
                }
                when (v) {
                    is Long -> typesObj.put(k, TYPE_LONG)
                    is Float -> typesObj.put(k, TYPE_FLOAT)
                }
            }
            put("settings", settingsObj)
            put("types", typesObj)
            val secretsObj = JSONObject()
            for ((k, v) in payload.secrets) {
                secretsObj.put(k, v)
            }
            put("secrets", secretsObj)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    internal fun fromJson(plain: ByteArray): Payload {
        val json = JSONObject(String(plain, Charsets.UTF_8))

        val settings = LinkedHashMap<String, Any?>()
        // Ausente nos backups feitos até a 1.54.0.
        val types = json.optJSONObject("types") ?: JSONObject()
        json.optJSONObject("settings")?.let { s ->
            val keys = s.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val raw = s.get(k)
                val type = types.optString(k)
                settings[k] = when {
                    raw is org.json.JSONArray -> LinkedHashSet<String>().apply {
                        for (i in 0 until raw.length()) add(raw.optString(i, ""))
                    }
                    raw is Number && type == TYPE_LONG -> raw.toLong()
                    raw is Number && type == TYPE_FLOAT -> raw.toFloat()
                    else -> raw
                }
            }
        }
        val secrets = LinkedHashMap<String, String>()
        json.optJSONObject("secrets")?.let { s ->
            val keys = s.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = s.optString(k, "")
                if (v.isNotEmpty()) secrets[k] = v
            }
        }
        return Payload(settings, secrets)
    }

    internal fun deriveKey(password: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
