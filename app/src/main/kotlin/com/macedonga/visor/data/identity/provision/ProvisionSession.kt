package com.macedonga.visor.data.identity.provision

import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.GlassesSession
import com.macedonga.visor.data.glasses.session.SecureLink
import com.macedonga.visor.data.glasses.session.withLinkDeadline
import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.data.identity.MetaPost
import com.macedonga.visor.data.identity.rawPublicKey
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.data.identity.token.SessionEnded
import com.macedonga.visor.data.identity.token.WebLoginSource
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.setup.ProvisionStep
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** What a change of owner leaves: the pair's serial, the key and the device's keys. */
class ProvisioningResult(
    val serial: String,
    val keyPem: ByteArray,
    val reusedKey: Boolean,
    val deviceCert: ByteArray,
    /** additional_data.device_ec_public_key in Meta's final receipt, as the Meta app stores it; lease hints name it. */
    val deviceEcPublicKey: ByteArray?,
    /** additional_data.device_ec_kdk, as Meta sends it; the Meta app keeps it beside the key. */
    val deviceEcKdk: String? = null,
)

/** Change owner: the glasses take a new owner key, which Meta signs for the logged-in account. */
@Singleton
class ChangeOwner @Inject constructor(private val meta: MetaPost, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) {
    /** Run change owner over [transport] and return the key it installed. */
    suspend fun run(
        transport: Transport,
        source: WebLoginSource,
        existingKeyPem: ByteArray? = null,
        onLink: (String) -> Unit = {},
        onStep: (ProvisionStep) -> Unit = {},
    ): ProvisioningResult {
        val key = if (existingKeyPem != null) OwnerKey.fromPem(existingKeyPem) else OwnerKey.generate()
        onStep(ProvisionStep.TOKEN)
        val token = withContext(ioDispatcher) { source.get() }
        val backend = PairingBackend(token.value, meta)
        try {
            onStep(ProvisionStep.CONNECT)
            val changed = try {
                transport.connect()
                coroutineScope {
                    onStep(ProvisionStep.SECURE_LINK)
                    val link = SecureLink(transport)
                    transport.withLinkDeadline(GlassesSession.LINK_SETUP_READ_TIMEOUT_MILLIS,
                        "the glasses stopped answering during link setup") { link.open() }
                    onLink(link.handshake)
                    val connection = DataXConnection(link, ChannelRegistry())
                    val reader = connection.startReader(this)
                    try {
                        ProvisioningFlow(connection, backend, key.publicKey64, onStep, ioDispatcher = ioDispatcher).run()
                    } finally {
                        // Close first: a read blocked on the socket does not answer cancellation, and
                        // the reader would hold this scope open until it did.
                        transport.close()
                        reader.cancel()
                    }
                }
            } finally {
                transport.close()
            }

            val info = changed.receipt.receiptInfo()
            // The Meta app reads it with getString, which takes a string or an object.
            val extra = runCatching {
                (info["additional_data"] as? JsonObject) ?: Json.parseToJsonElement(info.text("additional_data").orEmpty()).jsonObject
            }.getOrNull()
            return ProvisioningResult(
                serial = info.text("serial").orEmpty().ifEmpty { changed.identity.serial },
                keyPem = key.pem,
                reusedKey = existingKeyPem != null,
                deviceCert = changed.identity.certificate.toByteArray(),
                deviceEcPublicKey = runCatching {
                    Base64.getDecoder().decode(extra?.text("device_ec_public_key").orEmpty()).rawPublicKey()
                }.getOrNull(),
                deviceEcKdk = extra?.text("device_ec_kdk")?.takeIf { it.isNotEmpty() },
            )
        } catch (ended: SessionEnded) {
            // The next setup logs in for a fresh token.
            source.forget(token)
            throw ended
        }
    }
}
