package com.conecode.cloud.transport

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.net.URI
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509ExtendedKeyManager

internal object DeviceIdentity {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    fun matches(origin: URI, host: String, port: Int): Boolean =
        origin.scheme == "https" && origin.host.equals(host, ignoreCase = true) &&
            (if (origin.port == -1) 443 else origin.port) == port

    @Synchronized
    fun forOrigin(origin: URI): KeyStore.PrivateKeyEntry {
        require(origin.scheme == "https" && origin.host != null)
        val authority = origin.host.lowercase(Locale.ROOT) + ":" + (if (origin.port == -1) 443 else origin.port)
        val hash = MessageDigest.getInstance("SHA-256").digest(authority.toByteArray(Charsets.UTF_8))
        val alias = "cone-device-tls-v1-" + android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)
        if (!store.containsAlias(alias)) {
            val params = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // Conscrypt supplies the TLS transcript digest to NONEwithECDSA.
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(params)
                generateKeyPair()
            }
        }
        return store.getEntry(alias, null) as KeyStore.PrivateKeyEntry
    }

    fun certificates(entry: KeyStore.PrivateKeyEntry): Array<X509Certificate> =
        entry.certificateChain.map { it as X509Certificate }.toTypedArray()

    fun socketFactory(origin: URI, trust: Array<javax.net.ssl.TrustManager>? = null): SSLSocketFactory {
        val entry = forOrigin(origin)
        val manager = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
                if (types?.contains("EC") == true) "device" else null
            override fun getCertificateChain(alias: String?) = if (alias == "device") certificates(entry) else null
            override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == "device") entry.privateKey else null
            override fun getClientAliases(type: String?, issuers: Array<out Principal>?) =
                if (type == "EC") arrayOf("device") else null
            override fun getServerAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
            override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        }
        return SSLContext.getInstance("TLS").apply { init(arrayOf(manager), trust, null) }.socketFactory
    }
}
