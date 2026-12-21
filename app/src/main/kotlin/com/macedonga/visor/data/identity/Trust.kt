package com.macedonga.visor.data.identity

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.HandshakeBinding
import com.macedonga.visor.data.glasses.protocol.IdentityMsgType
import com.macedonga.visor.data.glasses.protocol.IdentityStatus
import com.macedonga.visor.data.glasses.protocol.RESIGN_PROVISIONING_CAPABILITIES
import com.macedonga.visor.data.glasses.protocol.ServiceId
import com.macedonga.visor.data.glasses.protocol.toP256PublicKey
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.TrustExchange
import com.macedonga.visor.data.glasses.session.TrustResult
import com.macedonga.visor.data.proto.meta.identity.ManifestKey
import com.macedonga.visor.data.proto.meta.identity.enableTrust
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.crypto.signers.StandardDSAEncoding
import java.math.BigInteger
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature

/** The secp256r1 group order. */
private val SECP256R1_ORDER = BigInteger(
    "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16,
)

private val HALF_ORDER: BigInteger = SECP256R1_ORDER.shiftRight(1)

/** The trust credential the glasses push at us, by message type. */
private val TRUST_PUSH_TYPES = setOf(
    IdentityMsgType.ENABLE_TRUST_EC.value,
    IdentityMsgType.ENABLE_TRUST.value,
)

/** How long one try of the trust exchange waits for both directions, as the Meta app's enableTrustTimeoutMs. */
private const val TRUST_TIMEOUT_MILLIS: Long = 10_000

/** How long a verified 0x1000 waits for the MANIFEST_KEY its ENABLE_EC_AUTH asks for. */
private const val MANIFEST_WAIT_MILLIS: Long = 1_500

private fun buildEnableTrust(credentials: BundleCredentials, txChallenge: ByteArray): ByteArray {
    require(txChallenge.size == 32) {
        "the channel binding is a SHA-256 digest and must be 32 bytes, got ${txChallenge.size}"
    }
    val signature = credentials.appEcKey.signDigest(txChallenge)
    // As the Meta app checks the keystore's: a signature its own key does not verify is never sent.
    if (!signature.signsDigest(txChallenge, credentials.appPublicKey)) {
        throw CredentialsException("the trust signature failed its self-check")
    }
    return enableTrust {
        identifier =
            MessageDigest.getInstance("SHA-256").digest(credentials.appPublicKey).toByteString()
        this.signature = signature.toByteString()
        provisioningCapabilities = RESIGN_PROVISIONING_CAPABILITIES
    }.toByteArray()
}

/** A SHA-256 [digest] signed as the glasses check signatures: NONEwithECDSA, r then low s, 64 bytes. */
internal fun PrivateKey.signDigest(digest: ByteArray): ByteArray {
    val signer = Signature.getInstance("NONEwithECDSA")
    signer.initSign(this)
    signer.update(digest)
    val (r, s) = StandardDSAEncoding.INSTANCE.decode(SECP256R1_ORDER, signer.sign())
    val canonical = if (s > HALF_ORDER) SECP256R1_ORDER.subtract(s) else s
    return r.to32() + canonical.to32()
}

/** Whether this signature, r then s, 64 bytes, signs [digest] with [publicKey64], x then y. */
internal fun ByteArray.signsDigest(digest: ByteArray, publicKey64: ByteArray): Boolean {
    if (size != 64 || publicKey64.size != 64) return false
    return runCatching {
        val r = BigInteger(1, copyOfRange(0, 32))
        val s = BigInteger(1, copyOfRange(32, 64))
        Signature.getInstance("NONEwithECDSA").run {
            initVerify(publicKey64.toP256PublicKey())
            update(digest)
            verify(StandardDSAEncoding.INSTANCE.encode(SECP256R1_ORDER, r, s))
        }
    }.getOrDefault(false)
}

/**
 * The svc36 exchange, filling `:core:session`'s seam. The glasses' own credential is checked against the keys kept at
 * setup; one that does not check out is logged and answered SUCCESS all the same, as before (not yet tried on hardware).
 */
class IdentityTrustExchange(
    private val credentials: BundleCredentials,
    /** Where the outcome and the notes go; null keeps them nowhere. */
    private val ledger: TrustLedger? = null,
    /** The challenge the glasses' credential signs, from the link's handshake; null when the link does not give it. */
    private val rxChallenge: (HandshakeBinding) -> ByteArray? = { null },
    private val timeoutMillis: Long = TRUST_TIMEOUT_MILLIS,
) : TrustExchange {

    override suspend fun run(
        connection: DataXConnection,
        binding: HandshakeBinding,
    ): TrustResult {
        require(connection.hasReader) {
            "the trust exchange bounds its wait, and a bounded wait needs the session's " +
                    "reader. Without one, giving up would abandon a read that carries on."
        }

        val ourChannel = connection.openChannel(ServiceId.IDENTITY.value)
        val ours = buildEnableTrust(credentials, binding.txChallenge())
        connection.send(
            ourChannel,
            ours,
            messageType = IdentityMsgType.ENABLE_TRUST.value,
            serviceId = ServiceId.IDENTITY.value,
        )
        val ourStatusChannel = DataXConnection.mirror(ourChannel)
        val device = DeviceTrust(credentials.deviceCertificate, credentials.deviceEcKey)
        val challenge = rxChallenge(binding)

        var txOk = false
        var rxOk = false
        var rxVerified = false
        var ecAuthSent = false
        var manifestSeen = false
        var refusal: Int? = null
        // Anything this loop does not consume belongs to the caller.
        val deferred = mutableListOf<DataXMessage>()

        suspend fun take(message: DataXMessage) {
            val info = message.info
            when {
                info.flags.hasError && info.channelId == ourStatusChannel -> {
                    // DataX's own OK, 0, only says the message came through.
                    if (info.errorId == IdentityStatus.SUCCESS.value) {
                        txOk = true
                        refusal = null
                    } else if (info.errorId != 0 && !txOk) refusal = info.errorId
                }

                info.messageType == IdentityMsgType.MANIFEST_KEY.value &&
                        (info.channelId == ourStatusChannel ||
                                (DataXConnection.hasOriginatorBit(info.channelId) && info.serviceId == ServiceId.IDENTITY.value)) -> {
                    manifestSeen = true
                    keepManifestKey(message.payload, ecAuthSent)
                }

                DataXConnection.hasOriginatorBit(info.channelId) &&
                        info.serviceId == ServiceId.IDENTITY.value &&
                        info.messageType in TRUST_PUSH_TYPES -> {
                    val verdict = device.check(info.messageType, message.payload, challenge)
                    rxVerified = verdict == RxVerdict.Verified
                    when (verdict) {
                        RxVerdict.Verified -> ledger?.note("the glasses' credential 0x%04x verified".format(info.messageType))
                        is RxVerdict.Refused -> ledger?.note(
                            "the glasses' credential 0x%04x did not verify: %s. The Meta app answers 0x%04x; Visor answers SUCCESS as before"
                                .format(info.messageType, verdict.why, verdict.status.value),
                        )
                    }
                    // As the Meta app: a verified certificate credential asks for the device EC key. Not yet tried on hardware.
                    if (verdict == RxVerdict.Verified && info.messageType == IdentityMsgType.ENABLE_TRUST.value && !ecAuthSent) {
                        connection.send(ourChannel, ByteArray(0), messageType = IdentityMsgType.ENABLE_EC_AUTH.value)
                        ecAuthSent = true
                    }
                    connection.sendStatus(
                        DataXConnection.mirror(info.channelId),
                        IdentityStatus.SUCCESS.value,
                    )
                    rxOk = true
                }

                else -> deferred += message
            }
        }

        try {
            var resent = false
            while (true) {
                val settled = withTimeoutOrNull(timeoutMillis) {
                    // Refused, their credential still counts: with it the owner was replaced, without it the link is at fault.
                    while (!(rxOk && (txOk || refusal != null))) take(connection.receive())
                } != null
                // The Meta app tries once more when ours went unanswered.
                if (settled || resent || txOk || refusal != null) break
                resent = true
                ledger?.note("no answer to this phone's credential in $timeoutMillis ms; sending it once more")
                connection.send(ourChannel, ours, messageType = IdentityMsgType.ENABLE_TRUST.value)
            }
            if (ecAuthSent && !manifestSeen) {
                withTimeoutOrNull(MANIFEST_WAIT_MILLIS) { while (!manifestSeen) take(connection.receive()) }
            }
        } finally {
            connection.pushback(deferred)
        }

        ledger?.record(TrustRecord(credentials.serial, txOk = txOk, rxOk = rxOk, rxVerified = rxVerified))
        return TrustResult(txOk = txOk, rxOk = rxOk, refusal = refusal)
    }

    /** The device EC key MANIFEST_KEY carries, kept when none is; only after a verified 0x1000, as the Meta app. */
    private suspend fun keepManifestKey(payload: ByteArray, ecAuthSent: Boolean) {
        if (!ecAuthSent) {
            ledger?.note("MANIFEST_KEY before the glasses' credential verified; dropped")
            return
        }
        val key = runCatching { ManifestKey.parseFrom(payload).pubkey.toByteArray().rawPublicKey() }.getOrNull()
        when {
            key == null -> ledger?.note("MANIFEST_KEY carries no P-256 key")
            credentials.deviceEcKey != null -> ledger?.note("MANIFEST_KEY: a device EC key is kept already")
            else -> ledger?.keepDeviceEcKey(credentials.serial, key)
        }
    }
}
