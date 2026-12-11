package com.sanctum.tower.transfer.crypto

import android.content.Context
import okhttp3.OkHttpClient
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class TransferIdentity(
    val keyStore: KeyStore,
    val certificate: X509Certificate,
    val fingerprint: String
)

class TransferIdentityManager(private val context: Context) {

    private val lock = Any()
    @Volatile
    private var cachedIdentity: TransferIdentity? = null

    fun getOrCreateIdentity(): TransferIdentity {
        cachedIdentity?.let { return it }
        synchronized(lock) {
            cachedIdentity?.let { return it }
            val identity = loadOrGenerate()
            cachedIdentity = identity
            return identity
        }
    }

    fun createServerSslContext(): SSLContext {
        val identity = getOrCreateIdentity()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(identity.keyStore, KEYSTORE_PASSWORD)
        }
        // Want client auth at TLS layer; per-request certificate fingerprint pinning
        // is strictly enforced in TransferHttpsServer so mismatches return HTTP 403.
        val handshakeCollectorTrustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) {
                    throw CertificateException("Client certificate is required")
                }
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, arrayOf<TrustManager>(handshakeCollectorTrustManager), SecureRandom())
        }
    }

    fun createPinnedOkHttpClient(
        baseClient: OkHttpClient,
        expectedFingerprint: String,
        callTimeoutSeconds: Long = 0L,
        connectTimeoutSeconds: Long = 10L,
        readTimeoutSeconds: Long = 60L,
        writeTimeoutSeconds: Long = 60L,
        socketFactory: SocketFactory? = null
    ): OkHttpClient {
        val identity = getOrCreateIdentity()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(identity.keyStore, KEYSTORE_PASSWORD)
        }
        val normalizedExpected = expectedFingerprint.trim().lowercase()
        val pinningTrustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client verification not supported on outbound client")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw CertificateException("Server presented no X.509 certificate")
                val actual = sha256Hex(leaf.encoded)
                if (!actual.equals(normalizedExpected, ignoreCase = true)) {
                    throw CertificateException("Server certificate fingerprint mismatch")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, arrayOf<TrustManager>(pinningTrustManager), SecureRandom())
        }
        val pinningHostnameVerifier = HostnameVerifier { _, session ->
            val leaf = session?.peerCertificates?.firstOrNull() as? X509Certificate ?: return@HostnameVerifier false
            val actual = sha256Hex(leaf.encoded)
            actual.equals(normalizedExpected, ignoreCase = true)
        }
        return baseClient.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, pinningTrustManager)
            .hostnameVerifier(pinningHostnameVerifier)
            .apply {
                if (socketFactory != null) {
                    socketFactory(socketFactory)
                }
            }
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .apply {
                if (callTimeoutSeconds > 0L) {
                    callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
                } else {
                    callTimeout(0, TimeUnit.SECONDS)
                }
            }
            .build()
    }

    private fun loadOrGenerate(): TransferIdentity {
        val dir = File(context.filesDir, DIRECTORY_NAME).apply {
            if (!exists()) mkdirs()
        }
        val keystoreFile = File(dir, KEYSTORE_FILE_NAME)
        if (keystoreFile.exists()) {
            val loaded = runCatching { loadExisting(keystoreFile) }.getOrNull()
            if (loaded != null) {
                return loaded
            }
            keystoreFile.delete()
        }
        return generateAndPersist(keystoreFile)
    }

    private fun loadExisting(keystoreFile: File): TransferIdentity? {
        val ks = KeyStore.getInstance(KEYSTORE_TYPE)
        FileInputStream(keystoreFile).use { input ->
            ks.load(input, KEYSTORE_PASSWORD)
        }
        val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate ?: return null
        val key = ks.getKey(KEY_ALIAS, KEYSTORE_PASSWORD) ?: return null
        if (cert.notAfter.before(Date())) return null
        // Verify key reference resolves cleanly
        if (key.encoded == null && key.algorithm.isBlank()) return null
        return TransferIdentity(
            keyStore = ks,
            certificate = cert,
            fingerprint = sha256Hex(cert.encoded)
        )
    }

    private fun generateAndPersist(keystoreFile: File): TransferIdentity {
        val random = SecureRandom()
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
        keyPairGenerator.initialize(2048, random)
        val keyPair = keyPairGenerator.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60L * 60L * 1000L)
        val notAfter = Date(now + 10L * 365L * 24L * 60L * 60L * 1000L)
        val serial = BigInteger(128, random).abs().max(BigInteger.ONE)
        val subject = X500Name("CN=SanctumTower, O=SanctumTower")

        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public
        ).apply {
            addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            addExtension(
                Extension.keyUsage,
                true,
                KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment)
            )
            addExtension(
                Extension.extendedKeyUsage,
                false,
                ExtendedKeyUsage(arrayOf(KeyPurposeId.id_kp_serverAuth, KeyPurposeId.id_kp_clientAuth))
            )
        }

        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        val certHolder = certBuilder.build(signer)
        val certificate = JcaX509CertificateConverter().getCertificate(certHolder)

        val ks = KeyStore.getInstance(KEYSTORE_TYPE).apply {
            load(null, null)
            setKeyEntry(KEY_ALIAS, keyPair.private, KEYSTORE_PASSWORD, arrayOf(certificate))
        }

        val tempFile = File(keystoreFile.parentFile, "$KEYSTORE_FILE_NAME.tmp")
        FileOutputStream(tempFile).use { output ->
            ks.store(output, KEYSTORE_PASSWORD)
        }
        if (keystoreFile.exists()) keystoreFile.delete()
        if (!tempFile.renameTo(keystoreFile)) {
            tempFile.copyTo(keystoreFile, overwrite = true)
            tempFile.delete()
        }

        return TransferIdentity(
            keyStore = ks,
            certificate = certificate,
            fingerprint = sha256Hex(certificate.encoded)
        )
    }

    companion object {
        private const val DIRECTORY_NAME = "neural_transfer"
        private const val KEYSTORE_FILE_NAME = "identity.p12"
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val KEY_ALIAS = "neural_transfer"
        private val KEYSTORE_PASSWORD = "sanctum_neural_transfer".toCharArray()

        fun bytesToHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return bytesToHex(digest)
        }

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
