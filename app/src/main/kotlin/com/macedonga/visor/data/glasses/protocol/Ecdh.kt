package com.macedonga.visor.data.glasses.protocol

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

private const val COORDINATE_BYTES = 32

// secp256r1, NIST P-256: the curve of every key on the link.
private val parameterSpec: ECParameterSpec by lazy {
    val parameters = AlgorithmParameters.getInstance("EC")
    parameters.init(ECGenParameterSpec(EC_CURVE))
    parameters.getParameterSpec(ECParameterSpec::class.java)
}

/** An ephemeral key pair with its public half already in wire form. */
class EphemeralKeyPair(val privateKey: PrivateKey, val publicKey64: ByteArray) {
    companion object {
        /** A new secp256r1 key pair. */
        fun generate(): EphemeralKeyPair {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec(EC_CURVE))
            val pair = generator.generateKeyPair()
            return EphemeralKeyPair(pair.private, pair.public.raw64())
        }
    }
}

/** The private key of this 32-byte big-endian scalar. */
fun ByteArray.toP256PrivateKey(): PrivateKey {
    require(size == COORDINATE_BYTES) { "private scalar must be $COORDINATE_BYTES bytes, got $size" }
    return KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, this), parameterSpec))
}

/** The public key of these 64 raw bytes of `x ‖ y`. */
fun ByteArray.toP256PublicKey(): PublicKey {
    require(size == 64) { "peer public key must be 64 bytes, got $size" }
    val x = BigInteger(1, copyOfRange(0, COORDINATE_BYTES))
    val y = BigInteger(1, copyOfRange(COORDINATE_BYTES, 64))
    return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), parameterSpec))
}

/** The wire form of a public key: 64 raw bytes of `x ‖ y`. */
fun PublicKey.raw64(): ByteArray {
    val point = (this as ECPublicKey).w
    return fixedWidth(point.affineX) + fixedWidth(point.affineY)
}

/** ECDH with [peerPublic64] to a 32-byte shared secret, the raw X coordinate of the shared point. */
fun PrivateKey.sharedSecret(peerPublic64: ByteArray): ByteArray {
    val agreement = KeyAgreement.getInstance("ECDH")
    agreement.init(this)
    agreement.doPhase(peerPublic64.toP256PublicKey(), true)
    return agreement.generateSecret()
}

/** A coordinate as exactly 32 bytes, big endian. */
private fun fixedWidth(value: BigInteger): ByteArray {
    val raw = value.toByteArray()
    return when {
        raw.size == COORDINATE_BYTES -> raw
        raw.size > COORDINATE_BYTES -> raw.copyOfRange(raw.size - COORDINATE_BYTES, raw.size)
        else -> ByteArray(COORDINATE_BYTES - raw.size) + raw
    }
}
