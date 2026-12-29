package com.madrestacoshop.orderpad.station

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/*
 * The station makes its own certificate, so no authority vouches for it. The
 * tablet instead remembers the station's public key. When signing in, the key is
 * matched against the station check printed on the code slip before anything is
 * sent. These numbers must match server/internal/auth/cert.go.
 */

private const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
private const val CHECK_SALT = "orderpad station check v1"
private const val CHECK_ITERATIONS = 600_000
internal const val CHECK_LENGTH = 8

/** The short code derived from a public key. Deliberately slow: about a second. */
fun stationCheck(publicKeyInfo: ByteArray): String {
    val password = Base64.getEncoder().encodeToString(publicKeyInfo).toCharArray()
    val spec = PBEKeySpec(password, CHECK_SALT.toByteArray(), CHECK_ITERATIONS, 64)
    val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    var value = key.fold(0UL) { all, byte -> (all shl 8) or byte.toUByte().toULong() }
    val size = ALPHABET.length.toULong()
    return buildString {
        repeat(CHECK_LENGTH) {
            append(ALPHABET[(value % size).toInt()])
            value /= size
        }
    }
}

/** Codes and checks are typed from paper: dashes, spaces and case don't matter. */
fun normalizeCode(input: String): String = input.filterNot { it == '-' || it.isWhitespace() }.uppercase()

fun keyPin(publicKeyInfo: ByteArray): String =
    Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(publicKeyInfo))

/** Trusts exactly the certificates that [accepts] does, and no authority. */
private class KeyTrust(private val accepts: (X509Certificate) -> Boolean) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("The station sent no certificate.")
        if (!accepts(leaf)) throw CertificateException("This is not the station this tablet signed in to.")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Not a server.")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class PinnedTls(val socketFactory: SSLSocketFactory, val trustManager: X509TrustManager, val hostnames: HostnameVerifier)

private fun tls(trust: X509TrustManager): SSLSocketFactory =
    SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory

/** TLS that only completes with the station holding the key [pin] was taken from. */
fun pinnedTls(pin: String): PinnedTls {
    val matches = { certificate: X509Certificate -> keyPin(certificate.publicKey.encoded) == pin }
    val trust = KeyTrust(matches)
    // The key is the identity, so whatever address it answers on will do.
    val hostnames = HostnameVerifier { _, session ->
        (session.peerCertificates.firstOrNull() as? X509Certificate)?.let(matches) == true
    }
    return PinnedTls(tls(trust), trust, hostnames)
}

/**
 * The public key of whatever answers at [host]:[port]. Only the TLS handshake
 * happens: no request, code or token is sent over this connection.
 */
fun readServerKey(host: String, port: Int, timeoutMs: Int = 5_000): ByteArray {
    // Any well-formed certificate is read here; the caller decides whether it is the right one.
    val factory = tls(KeyTrust { it.publicKey.encoded.isNotEmpty() })
    java.net.Socket().use { plain ->
        plain.connect(java.net.InetSocketAddress(host, port), timeoutMs)
        plain.soTimeout = timeoutMs
        (factory.createSocket(plain, host, port, true) as SSLSocket).use { socket ->
            socket.startHandshake()
            return socket.session.peerCertificates.first().publicKey.encoded
        }
    }
}
