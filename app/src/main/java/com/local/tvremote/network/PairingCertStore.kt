package com.local.tvremote.network

import android.content.Context
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class PairingCertStore(context: Context) {
    private val keyStoreFile = File(context.filesDir, "atv_client.p12")
    private val password = "tvremote_local".toCharArray()
    private val alias = "atv_client"

    private val keyStore: KeyStore by lazy { loadOrCreateKeyStore() }

    val clientCertificate: X509Certificate
        get() = keyStore.getCertificate(alias) as X509Certificate

    fun createSslContext(): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, trustAll, SecureRandom())
        }
    }

    private fun loadOrCreateKeyStore(): KeyStore {
        val ks = KeyStore.getInstance("PKCS12")
        if (keyStoreFile.exists()) {
            try {
                keyStoreFile.inputStream().use { ks.load(it, password) }
                if (ks.containsAlias(alias)) return ks
            } catch (_: Exception) {
                keyStoreFile.delete()
            }
        }

        val kpg = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 10L * 365 * 24 * 60 * 60 * 1000)
        val subject = X500Name("CN=TvRemote,O=Local,C=GB")
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)

        val certHolder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private))

        val cert = JcaX509CertificateConverter().getCertificate(certHolder)

        ks.load(null, null)
        ks.setKeyEntry(alias, keyPair.private, password, arrayOf(cert))
        keyStoreFile.outputStream().use { ks.store(it, password) }
        return ks
    }
}
