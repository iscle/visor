package com.macedonga.visor.data.identity.provision

import com.google.protobuf.ByteString
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.glasses.protocol.IdentityMsgType
import com.macedonga.visor.data.glasses.protocol.IdentityStatus
import com.macedonga.visor.data.glasses.protocol.ServiceId
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.identity.MetaPost
import com.macedonga.visor.data.identity.point64
import com.macedonga.visor.data.identity.publicKey64
import com.macedonga.visor.data.identity.pyUrlencode
import com.macedonga.visor.data.identity.pemToPrivateKey
import com.macedonga.visor.data.identity.token.checkSession
import com.macedonga.visor.data.identity.token.errorMessage
import com.macedonga.visor.data.proto.meta.identity.IdentityResponse
import com.macedonga.visor.data.proto.meta.identity.SkipChallengeResponse
import com.macedonga.visor.data.proto.meta.identity.StartChangeOwnerRequest
import com.macedonga.visor.data.proto.meta.identity.startChangeOwnerRequest
import com.macedonga.visor.domain.model.setup.ProvisionFailure
import com.macedonga.visor.domain.model.setup.ProvisionStep
import com.macedonga.visor.domain.model.setup.ProvisioningError
import com.macedonga.visor.domain.model.setup.WrongOwnerError
import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// Ownership receipts come from the hardware Graph host.
private const val GRAPH_BASE = "https://graph.facebook-hardware.com"
private const val PAIR_PROTOCOL_VERSION = "4"
private const val STEP_TIMEOUT_MILLIS = 20_000L
private const val SLOW_MILLIS = 3_000L
private const val PRESS_TIMEOUT_MILLIS = 90_000L

/** The glasses' own trust credential, which they may push while the owner changes. */
private val TRUST_PUSHES = setOf(IdentityMsgType.ENABLE_TRUST.value, IdentityMsgType.ENABLE_TRUST_EC.value)

private fun hwAppToken(): String = BuildConfig.META_HW_TOKEN.ifEmpty {
    throw ProvisioningError("This build has no Meta app token. Add VISOR_META_HW_TOKEN to local.properties and build again.")
}

/** What svc36 [status] tells the person, as the Meta app reads it. */
internal fun provisionFailureOf(status: Int): ProvisionFailure = when (status) {
    IdentityStatus.INVALID_USER_ID.value -> ProvisionFailure.WrongOwner
    IdentityStatus.INVALID_APP_IDENTITY.value, IdentityStatus.INVALID_SIGNATURE.value -> ProvisionFailure.KeyRefused
    IdentityStatus.INVALID_RECEIPT.value, IdentityStatus.INVALID_NONCE.value, IdentityStatus.INVALID_TIME.value ->
        ProvisionFailure.ReceiptRefused
    IdentityStatus.UNAVAILABLE.value -> ProvisionFailure.Unavailable
    else -> ProvisionFailure.Stopped
}

/** What Meta's pairing `error` says of the glasses themselves, by subcode or user title; null for anything else. */
internal fun JsonObject.pairingFailure(): ProvisionFailure? {
    val error = this["error"] as? JsonObject ?: return null
    val title = (error["error_user_title"] as? JsonPrimitive)?.content
    return when ((error["error_subcode"] as? JsonPrimitive)?.longOrNull) {
        4618010L -> ProvisionFailure.Defective
        3335018L -> ProvisionFailure.ActivationLock
        2699019L, 3335008L -> ProvisionFailure.Banned
        else -> when (title) {
            "Device in Activation Lock Session" -> ProvisionFailure.ActivationLock
            "Denylisted Serial", "Device Banned From Authentication" -> ProvisionFailure.Banned
            else -> null
        }
    }
}

/** What a receipt says, or nothing when it is not JSON. */
internal fun StartChangeOwnerRequest.receiptInfo(): JsonObject = try {
    Json.parseToJsonElement(this.pendingReceipt).jsonObject
} catch (error: Exception) {
    JsonObject(emptyMap())
}

/** An owner key in the two forms the flow and the store need. */
class OwnerKey(val pem: ByteArray, val publicKey64: ByteArray)
 {
    companion object {
        /** A fresh EC P-256 owner key, as a PKCS#8 PEM. */
        fun generate(): OwnerKey {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"))
            val pair = generator.generateKeyPair()
            val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded)
            val pem = "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----\n".toByteArray(Charsets.US_ASCII)
            return OwnerKey(pem, (pair.public as ECPublicKey).point64())
        }

        /** Load an existing owner key in the same shape [generateOwnerKey] returns. */
        fun fromPem(pem: ByteArray): OwnerKey = OwnerKey(pem, pem.pemToPrivateKey().publicKey64())
    }
}

/** pair_request then pair. */
class PairingBackend(private val token: String, private val meta: MetaPost) {

    private fun common(): LinkedHashMap<String, String> = linkedMapOf(
        "access_token" to hwAppToken(),
        "user_access_token" to token,
        "user_token_universe" to "ar",
        "pair_protocol_version" to PAIR_PROTOCOL_VERSION,
    )

    private suspend fun post(method: String, fields: Map<String, String>, receiptKey: String): StartChangeOwnerRequest {
        val form = gzip(fields.pyUrlencode().toByteArray(Charsets.US_ASCII))
        val reply = try {
            meta.post(
                "$GRAPH_BASE/$method",
                mapOf(
                    "Content-Type" to "application/x-www-form-urlencoded",
                    "Content-Encoding" to "gzip",
                ),
                form,
            )
        } catch (error: Exception) {
            throw ProvisioningError("$method: Meta could not be reached: ${error.message}")
        }
        val text = String(reply.body, Charsets.UTF_8)
        val payload = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw ProvisioningError("$method: HTTP ${reply.status} ${text.take(300)}")
        payload.checkSession()
        payload.errorMessage()?.let { throw ProvisioningError("$method: $it", payload.pairingFailure() ?: ProvisionFailure.Stopped) }
        if (reply.status >= 400) throw ProvisioningError("$method: HTTP ${reply.status} ${text.take(300)}")
        val value = payload[receiptKey] ?: throw ProvisioningError("$method: no $receiptKey in the response")
        val signature = (payload["receipt_signature"] as? JsonPrimitive)?.content
            ?: throw ProvisioningError("$method: no receipt_signature in the response")
        val json = if (value is JsonPrimitive && value.isString) value.content else value.pyJsonDumps()
        return startChangeOwnerRequest {
            // The MIME decoder skips characters outside the base64 alphabet.
            this.pendingReceiptSignature = Base64.getMimeDecoder().decode(signature).toByteString()
            pendingReceipt = json
        }
    }

    suspend fun pairRequest(identity: IdentityResponse, deviceNonce: ByteString, appPubkey: ByteArray): StartChangeOwnerRequest {
        val fields = common()
        fields["device_cert"] = Base64.getEncoder().encodeToString(identity.certificate.toByteArray())
        fields["serial_number"] = identity.serial
        fields["additional_data"] = (buildJsonObject {
                put("device_nonce", Base64.getEncoder().encodeToString(deviceNonce.toByteArray()))
                put("app_pubkey", Base64.getEncoder().encodeToString(appPubkey))
                // As the Meta app sends it, empty or not.
                put("secondary_cert", Base64.getEncoder().encodeToString(identity.secondaryCertificate.toByteArray()))
            }).pyJsonDumps()
        return post("pair_request", fields, "pending_ownership_receipt")
    }

    suspend fun pair(devicePendingReceipt: StartChangeOwnerRequest): StartChangeOwnerRequest {
        val fields = common()
        fields["device_pending_ownership_receipt"] = devicePendingReceipt.pendingReceipt
        fields["device_pending_ownership_receipt_signature"] =
            Base64.getEncoder().encodeToString(devicePendingReceipt.pendingReceiptSignature.toByteArray())
        // A normal pairing leaves ephemeral_pairing_flag out.
        return post("pair", fields, "final_ownership_receipt")
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }
}

/** Meta's final receipt, and the glasses' identity the change of owner ran with. */
internal class Changed(val receipt: StartChangeOwnerRequest, val identity: IdentityResponse)

/** Change owner: four svc36 exchanges around Meta's pair_request and pair. */
internal class ProvisioningFlow(
    private val connection: DataXConnection,
    private val backend: PairingBackend,
    private val appPubkey: ByteArray,
    private val onStep: (ProvisionStep) -> Unit,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private val channel = connection.openChannel(ServiceId.IDENTITY.value)
    private var first = true

    private suspend fun send(messageType: IdentityMsgType, payload: ByteArray = ByteArray(0)) {
        // A peer names a channel's service only on that channel's first message; later ones
        // carry service_id 0.
        connection.send(
            channel,
            payload,
            messageType = messageType.value,
            serviceId = if (first) ServiceId.IDENTITY.value else null,
        )
        first = false
    }

    /** Wait for one message type for [millis]; [slow] runs once if nothing came within [SLOW_MILLIS]. */
    private suspend fun await(messageType: IdentityMsgType, millis: Long = STEP_TIMEOUT_MILLIS, slow: (() -> Unit)? = null): ByteArray {
        val start = System.nanoTime()
        val deadline = start + millis * 1_000_000
        var waitingForSlow = slow != null
        val mirror = DataXConnection.mirror(channel)
        while (true) {
            val now = System.nanoTime()
            val remaining = (deadline - now) / 1_000_000
            if (remaining <= 0) break
            val untilSlow = (start + SLOW_MILLIS * 1_000_000 - now) / 1_000_000
            if (waitingForSlow && untilSlow <= 0) {
                waitingForSlow = false
                slow?.invoke()
            }
            val message = withTimeoutOrNull(if (waitingForSlow) minOf(remaining, untilSlow) else remaining) { connection.receive() } ?: continue
            val info = message.info
            if (DataXConnection.hasOriginatorBit(info.channelId) && info.serviceId == ServiceId.IDENTITY.value &&
                info.messageType in TRUST_PUSHES
            ) {
                // No trust while the owner changes: the Meta app answers the glasses' push so, not with silence.
                val status = if (info.messageType == IdentityMsgType.ENABLE_TRUST.value) IdentityStatus.INVALID_APP_IDENTITY else IdentityStatus.KEY_NOT_FOUND
                connection.sendStatus(DataXConnection.mirror(info.channelId), status.value)
                continue
            }
            if (info.messageType == messageType.value) return message.payload
            if (info.flags.hasError && info.channelId == mirror) {
                if (info.errorId == IdentityStatus.INVALID_USER_ID.value) throw WrongOwnerError()
                throw ProvisioningError(
                    "glasses answered status 0x%04x while awaiting %s".format(info.errorId, messageType.name),
                    provisionFailureOf(info.errorId),
                )
            }
        }
        throw ProvisioningError("timed out awaiting ${messageType.name}")
    }

    suspend fun run(): Changed {
        onStep(ProvisionStep.IDENTITY)
        send(IdentityMsgType.IDENTITY_REQUEST)
        val identity = IdentityResponse.parseFrom(await(IdentityMsgType.IDENTITY_RESPONSE))
        // Meta's pair_request needs the certificate; glasses Meta never registered may send only field 3 (#118).
        if (identity.certificate.isEmpty) {
            throw ProvisioningError("the glasses sent no device certificate, and a registration package of ${identity.registrationChallengeRequestPackage.length} characters")
        }

        onStep(ProvisionStep.SKIP_CHALLENGE)
        send(IdentityMsgType.SKIP_CHALLENGE)
        val nonce = SkipChallengeResponse.parseFrom(await(IdentityMsgType.SKIP_CHALLENGE_ACK)).pendingOwnershipChangeNonce

        onStep(ProvisionStep.PAIR_REQUEST)
        val pending = withContext(ioDispatcher) {
            backend.pairRequest(identity, deviceNonce = nonce, appPubkey = appPubkey)
        }

        onStep(ProvisionStep.START_CHANGE_OWNER)
        send(IdentityMsgType.START_CHANGE_OWNER_REQ, pending.toByteArray())
        // Some glasses ack the skip and still answer only after a press of their button (#80).
        val devicePending = StartChangeOwnerRequest.parseFrom(
            await(IdentityMsgType.START_CHANGE_OWNER_RESP, PRESS_TIMEOUT_MILLIS) { onStep(ProvisionStep.PRESS_BUTTON) },
        )

        onStep(ProvisionStep.PAIR)
        val final = withContext(ioDispatcher) { backend.pair(devicePendingReceipt = devicePending) }

        onStep(ProvisionStep.FINISH_CHANGE_OWNER)
        send(IdentityMsgType.FINISH_CHANGE_OWNER_REQ, final.toByteArray())
        await(IdentityMsgType.FINISH_CHANGE_OWNER_RESP)
        return Changed(final, identity)
    }
}
