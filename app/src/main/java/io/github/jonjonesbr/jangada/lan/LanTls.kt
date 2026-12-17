package io.github.jonjonesbr.jangada.lan

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Certificado X.509 autoassinado (ECDSA P-256) e [SSLContext] para HTTPS opcional no [LanServer].
 * Sem dependências externas: gera o DER do certificado em Kotlin puro e persiste em PKCS#12 privado
 * para manter a confiança (TOFU) do navegador entre reinícios no mesmo IP.
 */
object LanTls {

    data class Bundle(
        val sslContext: SSLContext,
        val certificate: X509Certificate,
        val fingerprint: String,
    )

    private const val ALIAS = "jangada-lan"
    private const val STORE_FILE = "lan-tls.p12"
    private const val IP_FILE = "lan-tls.ip"
    private const val VALIDITY_DAYS = 365L
    private const val RENEW_BEFORE_MS = 7L * 24 * 60 * 60 * 1000
    private val STORE_PASS = charArrayOf('j', 'a', 'n', 'g', 'a', 'd', 'a')

    /** Carrega o certificado salvo para [ip] em [dir] ou gera um novo e salva em disco. */
    fun loadOrCreate(dir: File, ip: String?): Bundle {
        val storeFile = File(dir, STORE_FILE)
        val ipFile = File(dir, IP_FILE)
        val savedIp = runCatching { ipFile.readText().trim() }.getOrNull()
        val wantedIp = ip.orEmpty().trim()
        if (storeFile.isFile && savedIp == wantedIp) {
            runCatching { loadStore(storeFile) }.getOrNull()?.let { bundle ->
                val minExpiry = System.currentTimeMillis() + RENEW_BEFORE_MS
                if (bundle.certificate.notAfter.time > minExpiry) return bundle
            }
        }
        val created = generate(ip)
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$STORE_FILE.tmp")
            tmp.outputStream().use { out -> created.second.store(out, STORE_PASS) }
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(storeFile)) {
                tmp.copyTo(storeFile, overwrite = true)
                tmp.delete()
            }
            ipFile.writeText(wantedIp)
        }
        return created.first
    }

    /** Gera um par de chaves EC P-256 + certificado autoassinado em memória (sem tocar em disco). */
    fun createEphemeral(ip: String? = null): Bundle = generate(ip).first

    /** Impressão digital SHA-256 do certificado em hex maiúsculo separado por dois-pontos (TOFU). */
    fun fingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString(":") { "%02X".format(Locale.US, it) }
    }

    /** Versão curta (primeiros 8 bytes) para exibição rápida sem perder unicidade visual. */
    fun shortFingerprint(fingerprint: String): String =
        fingerprint.split(':').take(8).joinToString(":")

    private fun loadStore(file: File): Bundle {
        val ks = KeyStore.getInstance("PKCS12")
        file.inputStream().use { ks.load(it, STORE_PASS) }
        val cert = ks.getCertificate(ALIAS) as? X509Certificate
            ?: error("certificado ausente no keystore LAN")
        val ctx = buildContext(ks)
        return Bundle(ctx, cert, fingerprint(cert))
    }

    private fun generate(ip: String?): Pair<Bundle, KeyStore> {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val pair = kpg.generateKeyPair()
        val cert = buildSelfSignedCert(pair, ip)
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, STORE_PASS)
        ks.setKeyEntry(ALIAS, pair.private, STORE_PASS, arrayOf(cert))
        val ctx = buildContext(ks)
        return Bundle(ctx, cert, fingerprint(cert)) to ks
    }

    private fun buildContext(ks: KeyStore): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, STORE_PASS)
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
    }

    private fun buildSelfSignedCert(pair: KeyPair, ip: String?): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + VALIDITY_DAYS * 24L * 60 * 60 * 1000)
        val serial = BigInteger(63, SecureRandom()).abs().max(BigInteger.ONE)

        val sigAlg = derSequence(derOid(OID_ECDSA_SHA256))
        val cnName = derSequence(
            derSet(
                derSequence(
                    derOid(OID_COMMON_NAME),
                    derUtf8("Jangada LAN"),
                ),
            ),
        )
        val validity = derSequence(derUtcTime(notBefore), derUtcTime(notAfter))
        val extensions = buildExtensions(ip)

        val tbs = derSequence(
            derTagged(0xA0, derInteger(BigInteger.valueOf(2))), // v3
            derInteger(serial),
            sigAlg,
            cnName, // issuer
            validity,
            cnName, // subject
            pair.public.encoded, // SubjectPublicKeyInfo já em DER
            derTagged(0xA3, extensions),
        )

        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(tbs)
        }.sign()

        val certDer = derSequence(tbs, sigAlg, derBitString(sig))
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun buildExtensions(ip: String?): ByteArray {
        val basicConstraints = derSequence(
            derOid(OID_BASIC_CONSTRAINTS),
            derOctetString(derSequence()), // CA:FALSE
        )
        val sanItems = mutableListOf<ByteArray>()
        sanItems += derTagged(0x82, "localhost".toByteArray(Charsets.US_ASCII))
        if (!ip.isNullOrBlank()) {
            runCatching { InetAddress.getByName(ip.trim()).address }.getOrNull()?.let { addr ->
                sanItems += derTagged(0x87, addr)
            }
        }
        val san = derSequence(
            derOid(OID_SUBJECT_ALT_NAME),
            derOctetString(derSequence(*sanItems.toTypedArray())),
        )
        return derSequence(basicConstraints, san)
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray = derWrap(0x30, concat(*parts))
    private fun derSet(vararg parts: ByteArray): ByteArray = derWrap(0x31, concat(*parts))
    private fun derInteger(value: BigInteger): ByteArray = derWrap(0x02, value.toByteArray())
    private fun derBitString(bytes: ByteArray): ByteArray = derWrap(0x03, byteArrayOf(0x00) + bytes)
    private fun derOctetString(bytes: ByteArray): ByteArray = derWrap(0x04, bytes)
    private fun derOid(encoded: ByteArray): ByteArray = derWrap(0x06, encoded)
    private fun derUtf8(value: String): ByteArray = derWrap(0x0C, value.toByteArray(Charsets.UTF_8))
    private fun derTagged(tag: Int, content: ByteArray): ByteArray = derWrap(tag, content)

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derWrap(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derWrap(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> {
                out.write(0x81)
                out.write(len)
            }
            len < 0x10000 -> {
                out.write(0x82)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    // 1.2.840.10045.4.3.2 (ecdsa-with-SHA256)
    private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
    // 2.5.4.3 (commonName)
    private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)
    // 2.5.29.19 (basicConstraints)
    private val OID_BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1D, 0x13)
    // 2.5.29.17 (subjectAltName)
    private val OID_SUBJECT_ALT_NAME = byteArrayOf(0x55, 0x1D, 0x11)
}
