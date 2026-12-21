package com.macedonga.visor.data.identity

import com.macedonga.visor.data.glasses.protocol.toP256PrivateKey
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import org.bouncycastle.asn1.sec.ECPrivateKey as Sec1PrivateKey
import org.bouncycastle.asn1.x9.ECNamedCurveTable

/** The PEM is not a key, or not a key of the right kind. */
class CredentialsException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** The owner key of an [IdentityBundle]. */
class BundleCredentials(private val bundle: IdentityBundle) {

    val appEcKey: PrivateKey by lazy { bundle.privateKeyPem.pemToPrivateKey() }

    /** The public key as 64 raw bytes, x then y. */
    val appPublicKey: ByteArray by lazy { appEcKey.publicKey64() }

    val serial: String get() = bundle.serial

    /** The glasses' certificate, whose key signs their 0x1000. */
    val deviceCertificate: ByteArray? get() = bundle.deviceCertificate

    /** The glasses' EC key, 64 raw bytes, whose hint and signature their 0x1001 carries. */
    val deviceEcKey: ByteArray? get() = bundle.devicePublicKey

    /** Says which identity, never anything about the key. */
    override fun toString(): String = "BundleCredentials(serial=${bundle.serial})"
}

/** The 64 raw bytes of a private key's public half. */
internal fun PrivateKey.publicKey64(): ByteArray {
    val ec = this as? ECPrivateKey
        ?: throw CredentialsException("the owner key is not an elliptic curve key")
    val point = SECP256R1.g.multiply(ec.s).normalize()
    return point.affineXCoord.encoded + point.affineYCoord.encoded
}

private val SECP256R1 = ECNamedCurveTable.getByName("secp256r1")

/** The EC private key in a PKCS#8 or SEC1 PEM. */
fun ByteArray.pemToPrivateKey(): PrivateKey {
    val text = String(this, Charsets.US_ASCII)
    return when {
        text.contains(ENCRYPTED_HEADER) -> throw CredentialsException("the owner key is encrypted")

        text.contains(SEC1_HEADER) ->
            (sec1Scalar(derBody(text, SEC1_HEADER, SEC1_FOOTER))).toP256PrivateKey()

        text.contains(PKCS8_HEADER) -> {
            val der = derBody(text, PKCS8_HEADER, PKCS8_FOOTER)
            val key = try {
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
            } catch (error: Exception) {
                // An RSA key in a PKCS#8 PEM fails here.
                throw CredentialsException("the owner key is not an elliptic curve key", error)
            }
            key
        }

        else -> throw CredentialsException("this is not a PEM private key")
    }
}

private const val PKCS8_HEADER = "-----BEGIN PRIVATE KEY-----"
private const val PKCS8_FOOTER = "-----END PRIVATE KEY-----"
private const val SEC1_HEADER = "-----BEGIN EC PRIVATE KEY-----"
private const val SEC1_FOOTER = "-----END EC PRIVATE KEY-----"
private const val ENCRYPTED_HEADER = "-----BEGIN ENCRYPTED PRIVATE KEY-----"

/** The base64 between a PEM's two markers, decoded. */
private fun derBody(text: String, header: String, footer: String): ByteArray {
    val start = text.indexOf(header) + header.length
    val end = text.indexOf(footer, start)
    if (end < 0) throw CredentialsException("this is not a PEM private key")
    val body = text.substring(start, end).filterNot { it.isWhitespace() }
    return try {
        Base64.getDecoder().decode(body)
    } catch (error: IllegalArgumentException) {
        throw CredentialsException("this is not a PEM private key", error)
    }
}

/** The private scalar out of a SEC1 `ECPrivateKey`, RFC 5915 section 3. */
private fun sec1Scalar(der: ByteArray): ByteArray {
    // BouncyCastle answers a wrong structure with whichever runtime exception it meets.
    val scalar = runCatching { Sec1PrivateKey.getInstance(der).key }
        .getOrElse { throw CredentialsException("the owner key is not in the expected format", it) }
    if (scalar.bitLength() > 256) throw CredentialsException("the owner key is not a P-256 key")
    return scalar.to32()
}
