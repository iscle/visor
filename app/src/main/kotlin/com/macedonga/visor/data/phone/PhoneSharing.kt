package com.macedonga.visor.data.phone

import android.Manifest
import android.content.Context
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.protocol.uuidText
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.link.DefaultLinkKindRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.ExtraFiles
import com.macedonga.visor.data.media.NAMESPACE_SHARING
import com.macedonga.visor.data.media.Offer
import com.macedonga.visor.data.media.Received
import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.data.proto.meta.assistant_offload.assistantOffloadIntentResponse
import com.macedonga.visor.data.proto.meta.mediashare.MediaIntent
import com.macedonga.visor.data.proto.meta.mediashare.MediaOffer
import com.macedonga.visor.data.proto.meta.mediashare.MediaOfferResponse
import com.macedonga.visor.data.proto.meta.mediashare.ShareIntent
import com.macedonga.visor.data.proto.meta.mediashare.linkUpdateEvent
import com.macedonga.visor.data.proto.meta.mediashare.mediaIntentResponse
import com.macedonga.visor.data.proto.meta.mediashare.mediaOfferResponse
import com.macedonga.visor.data.proto.meta.mediashare.shareIntentResponse
import com.macedonga.visor.data.proto.meta.mediashare.version
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.model.settings.parseProto
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * svc26, smartglasses_sharing: the glasses share a capture through the phone. Visor opens the channel on connect with
 * an empty enumerate request (3), as the Meta app does; the glasses' sharing service refuses to start without it. A
 * photo comes as an offer (7, or 11 for the last capture) that Visor accepts (8), then over airship "Sharing" under the
 * offer's uuid, then a media intent (5) naming where it goes. A share to the phone's own texts (provider 3) goes out
 * as an MMS and is answered (6) with the result; other destinations are the Meta app's and are turned down. The
 * assistant's photo comes the same way and still reaches the assistant.
 */
@Singleton
class PhoneSharing @Inject constructor(
    @ApplicationContext private val context: Context,
    private val glasses: Provider<DefaultGlassesRepository>,
    private val airship: AirshipReceiver,
    private val messages: PhoneMessages,
    private val kind: DefaultLinkKindRepository,
    private val requests: DefaultRequestLogRepository,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
    private val mms: Mms,
) : Responder, ExtraFiles, SessionWatcher {
    private val scope = scopes.io("Sharing") { log.add("Sharing: failed: $it") }
    private val files = ConcurrentHashMap<String, CompletableDeferred<File>>()

    // Photos an earlier run kept for a media intent that never came.
    init {
        scope.launch { File(context.cacheDir, SHARE_DIR).deleteRecursively() }
    }

    override fun start(owner: CoroutineScope) {
        owner.launch {
            glasses.get().state.map { it.link == LinkState.READY }.distinctUntilChanged()
                .collect { ready ->
                    // Only the Display's sharing is used; other glasses keep their own.
                    if (!ready || !(glasses.get().state.value.buildInfo?.build).isDisplayBuild()) return@collect
                    if (this@PhoneSharing !in airship.extras) airship.extras.add(
                        0,
                        this@PhoneSharing
                    )
                    // The Meta app's sharing version, 2.0; attachment import it claims only behind a flag, and Visor has none.
                    glasses.get()
                        .submit { it.sendOnService(SVC, MT_ENUMERATE_REQUEST, version { major = 2 }.toByteArray()) }
                }
        }
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.payload.isEmpty() && message.info.flags.isClosed) return
        val type = message.info.messageType
        val reply = DataXConnection.own(message.info.channelId)
        when (type) {
            MT_MEDIA_OFFER, MT_MEDIA_OFFER_LAST -> {
                val offer =
                    runCatching { MediaOffer.parseFrom(message.payload) }.getOrNull() ?: return
                files.getOrPut(offer.uuid.toByteArray().uuidText()) { CompletableDeferred() }
                val response = mediaOfferResponse {
                    uuid = offer.uuid
                    response = MediaOfferResponse.Response.ACCEPT
                }
                connection.send(
                    reply,
                    response.toByteArray(),
                    messageType = MT_MEDIA_OFFER_RESPONSE
                )
            }
            // The phone keeps the link it has: the glasses are told which one that is.
            MT_LINK_SWITCH -> {
                val update = linkUpdateEvent {
                    linkTypeValue = if (kind.overLe.value) LINK_BLE else LINK_BTC
                }
                connection.send(reply, update.toByteArray(), messageType = MT_LINK_UPDATE)
            }

            MT_MEDIA_INTENT -> {
                val asked =
                    runCatching { MediaIntent.parseFrom(message.payload) }.getOrNull() ?: return
                scope.launch { intent(asked, message.payload, reply, connection) }
            }
        }
    }

    override fun wants(offer: Offer): Boolean =
        offer.namespace == NAMESPACE_SHARING && files.containsKey(offer.uuid)

    // The receiver deletes its file afterwards, so the photo is copied.
    override fun take(received: Received) {
        val kept = File(File(context.cacheDir, SHARE_DIR).apply { mkdirs() }, received.offer.uuid)
        received.file.copyTo(kept, overwrite = true)
        files[received.offer.uuid]?.complete(kept)
    }

    /** Answered with a MediaIntentResponse. */
    private suspend fun intent(
        intent: MediaIntent,
        payload: ByteArray,
        reply: Int,
        mux: DataXConnection
    ) {
        // A share of a photo just offered names no media uuid: the intent's own uuid is the offer's.
        val media =
            ((if (intent.hasMediaUuid()) intent.mediaUuid else intent.uuid).toByteArray()).uuidText()
        try {
            when {
                intent.hasShare() -> {
                    val (result, error) = try {
                        share(intent.share, media)
                    } catch (e: Exception) {
                        SHARE_ERROR_APP to (e.message ?: e.toString())
                    }
                    val response = mediaIntentResponse {
                        uuid = intent.uuid
                        share = shareIntentResponse {
                            error?.let { this.errorReason = it }
                            this.resultValue = result
                            if (result == SHARE_SUCCESS) intentSentToProviderTimestampMs =
                                System.currentTimeMillis()
                        }
                    }
                    mux.send(reply, response.toByteArray(), messageType = MT_MEDIA_INTENT_RESPONSE)
                }
                // The assistant has the photo from the airship transfer.
                intent.hasAssistantOffload() -> {
                    val response = mediaIntentResponse {
                        uuid = intent.uuid
                        assistantOffload =
                            assistantOffloadIntentResponse { resultValue = OFFLOAD_SUCCESS }
                    }
                    mux.send(reply, response.toByteArray(), messageType = MT_MEDIA_INTENT_RESPONSE)
                }
                // Another kind has no name here, so its field numbers are told.
                else -> log.add("Sharing: intent ${payload.parseProto()?.map { it.number }} not served")
            }
        } finally {
            files.remove(media)
                ?.let { d -> if (d.isCompleted) runCatching { d.getCompleted().delete() } }
        }
    }

    /** The result and why not. */
    private suspend fun share(share: ShareIntent, media: String): Pair<Int, String?> {
        val destination = share.destination
        val id = requests.start("mms://share/${share.shareId}", GlassesRequest.FROM_SMS)
        val outcome: Pair<Int, String?> =
            if (destination.provider != GlassesNotification.PROVIDER_NATIVE) {
                SHARE_ERROR_APP to "Only the phone's texts can be sent through Visor"
            } else {
                val numbers = destination.numbersList.map { it.number }.filter { it.isNotBlank() }
                val to = numbers.ifEmpty { messages.addressesOf(destination.threadID) }
                val file = files[media]?.let { withTimeoutOrNull(FILE_WAIT_MS) { it.await() } }
                when {
                    !context.allows(Manifest.permission.SEND_SMS) -> SHARE_ERROR_NATIVE_DISABLED to "SMS not allowed in Visor"
                    to.isEmpty() -> SHARE_ERROR_APP to "No recipient"
                    to.size > 1 -> SHARE_ERROR_APP to "Group messages are not supported"
                    file == null -> SHARE_ERROR_MEDIA_PROCESSING to "The picture did not arrive"
                    else -> mms.send(context, to.single(), file.readBytes(), share.text)
                        ?.let { SHARE_ERROR_APP to it } ?: (SHARE_SUCCESS to null)
                }
            }
        requests.finish(id, outcome.second ?: "sent as MMS", failed = outcome.second != null)
        return outcome
    }

    companion object {
        const val SVC = 26
        private const val MT_ENUMERATE_REQUEST = 3
        private const val MT_MEDIA_INTENT = 5
        private const val MT_MEDIA_INTENT_RESPONSE = 6
        private const val MT_MEDIA_OFFER = 7
        private const val MT_MEDIA_OFFER_RESPONSE = 8
        private const val MT_MEDIA_OFFER_LAST = 11
        private const val MT_LINK_SWITCH = 12
        private const val MT_LINK_UPDATE = 13
        private const val LINK_BLE = 1
        private const val LINK_BTC = 2
        private const val OFFLOAD_SUCCESS = 1
        private const val SHARE_SUCCESS = 1
        private const val SHARE_ERROR_MEDIA_PROCESSING = 2
        private const val SHARE_ERROR_APP = 5
        private const val SHARE_ERROR_NATIVE_DISABLED = 8
        private const val FILE_WAIT_MS = 90_000L
        private const val SHARE_DIR = "share"
    }
}
