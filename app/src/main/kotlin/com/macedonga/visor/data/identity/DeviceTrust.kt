package com.macedonga.visor.data.identity

import com.macedonga.visor.data.glasses.protocol.IdentityMsgType
import com.macedonga.visor.data.glasses.protocol.IdentityStatus
import com.macedonga.visor.data.proto.meta.identity.EnableTrust
import com.macedonga.visor.data.proto.meta.identity.EnableTrustEC
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.interfaces.RSAPublicKey

/** What the phone made of the glasses' own svc36 credential. */
sealed interface RxVerdict {
    data object Verified : RxVerdict

    /** Not verified; [status] is what the Meta app answers then. */
    data class Refused(val status: IdentityStatus, val why: String) : RxVerdict
}

/**
 * Checks the glasses' trust push as the Meta app does: a 0x1000 names the device certificate's key by its SHA-256 and
 * signs the RX challenge with it (SHA256withRSA); a 0x1001 names the device EC key by a key hint and signs the RX
 * challenge itself, r then s.
 */
class DeviceTrust(
    /** The device certificate, DER. */
    private val certificate: ByteArray?,
    /** The device EC key, 64 raw bytes. */
    private val ecKey: ByteArray?,
) {
    fun check(messageType: Int, payload: ByteArray, rxChallenge: ByteArray?): RxVerdict = when (messageType) {
        IdentityMsgType.ENABLE_TRUST.value -> checkCertificate(payload, rxChallenge)
        IdentityMsgType.ENABLE_TRUST_EC.value -> checkEc(payload, rxChallenge)
        else -> RxVerdict.Refused(IdentityStatus.FAILURE, "message type $messageType is no trust credential")
    }

    private fun checkCertificate(payload: ByteArray, rxChallenge: ByteArray?): RxVerdict {
        val trust = runCatching { EnableTrust.parseFrom(payload) }.getOrNull()
            ?: return RxVerdict.Refused(IdentityStatus.FAILURE, "an unreadable EnableTrust")
        val capabilities = trust.provisioningCapabilities.toUInt()
        if (capabilities > 1u) return RxVerdict.Refused(IdentityStatus.FAILURE, "provisioning capabilities $capabilities")
        val stored = certificate ?: return RxVerdict.Refused(IdentityStatus.INVALID_APP_IDENTITY, "no device certificate kept")
        val key = runCatching {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(stored)).publicKey
        }.getOrNull() ?: return RxVerdict.Refused(IdentityStatus.INVALID_SIGNATURE, "the kept device certificate does not parse")
        // The Meta app checks only RSA here: an EC certificate never verifies there either.
        if (key !is RSAPublicKey) return RxVerdict.Refused(IdentityStatus.INVALID_SIGNATURE, "the device certificate's key is not RSA")
        val identifier = MessageDigest.getInstance("SHA-256").digest(key.encoded)
        if (!identifier.contentEquals(trust.identifier.toByteArray())) {
            return RxVerdict.Refused(IdentityStatus.INVALID_APP_IDENTITY, "the identifier names another key")
        }
        val challenge = rxChallenge ?: return RxVerdict.Refused(IdentityStatus.FAILURE, "the link gave no RX challenge")
        val verified = runCatching {
            Signature.getInstance("SHA256withRSA").run {
                initVerify(key)
                update(challenge)
                verify(trust.signature.toByteArray())
            }
        }.getOrDefault(false)
        return if (verified) RxVerdict.Verified else RxVerdict.Refused(IdentityStatus.INVALID_SIGNATURE, "the signature does not verify")
    }

    private fun checkEc(payload: ByteArray, rxChallenge: ByteArray?): RxVerdict {
        val trust = runCatching { EnableTrustEC.parseFrom(payload) }.getOrNull()
            ?: return RxVerdict.Refused(IdentityStatus.FAILURE, "an unreadable EnableTrustEC")
        val key = ecKey ?: return RxVerdict.Refused(IdentityStatus.KEY_NOT_FOUND, "no device EC key kept")
        if (!trust.keyHint.toByteArray().keyHintMatches(key)) {
            return RxVerdict.Refused(IdentityStatus.KEY_NOT_FOUND, "the key hint names another key")
        }
        val challenge = rxChallenge ?: return RxVerdict.Refused(IdentityStatus.FAILURE, "the link gave no RX challenge")
        return if (trust.signature.toByteArray().signsDigest(challenge, key)) RxVerdict.Verified
        else RxVerdict.Refused(IdentityStatus.INVALID_SIGNATURE, "the signature does not verify")
    }
}
