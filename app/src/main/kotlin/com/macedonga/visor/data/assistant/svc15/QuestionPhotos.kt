package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.EV_REMOTE_IMAGE_CAPTURE_REQUEST
import com.macedonga.visor.data.assistant.GlassesPhotos
import com.macedonga.visor.data.assistant.MT_NET_EVENT
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.Visual
import com.macedonga.visor.data.assistant.hexHead
import com.macedonga.visor.data.assistant.toModelJpeg
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.media.ExtraFiles
import com.macedonga.visor.data.media.NAMESPACE_SHARING
import com.macedonga.visor.data.media.Offer
import com.macedonga.visor.data.media.Received
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The photo for a visual question: inline, on svc53, over airship, or asked for with ev73. */
internal class QuestionPhotos(
    private val store: DefaultAssistantConfigRepository,
    /** The photos the glasses take for questions, on svc53. */
    private val glassesPhotos: GlassesPhotos,
    private val oxide: Svc15Codec,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    /** A photo this side is waiting for, for one interaction. */
    private class PendingImage(val interaction: String, clock: Long) {
        val image = CompletableDeferred<ByteArray>()

        // When the wait began, or began again on the glasses' ev74.
        @Volatile
        var since = clock

        // The photo's id, from the question or the ev74 for it: a photo with another is not this one.
        @Volatile
        var uuid = ""

        // What came while the photo was awaited, by source, for the log when none did.
        private val seen = ConcurrentHashMap<String, Int>()
        fun saw(source: String) {
            seen.merge(source, 1) { a, b -> a + b }
        }

        fun count(source: String): Int = seen[source] ?: 0
    }

    @Volatile
    private var pending: PendingImage? = null

    /** A photo that came over airship with no question waiting: some pairs send it just before the question. */
    private class EarlyImage(val bytes: ByteArray, val from: String)

    @Volatile
    private var early: EarlyImage? = null

    /** The assistant's photo comes over airship, in a namespace the media import refuses. */
    val extras = object : ExtraFiles {
        override fun wants(offer: Offer): Boolean {
            val namespace = offer.namespace
            val size = offer.size
            pending?.saw("airship")
            val waiting = (pending != null && size < PHOTO_MAX_BYTES) ||
                    (namespace == NAMESPACE_SHARING && store.config.value.enabled && size < EARLY_MAX_BYTES)
            if (waiting) say("Taking ${size / 1000} KB in namespace \"$namespace\" for the photo")
            return waiting
        }

        // Read here, because the receiver deletes the file; decoded off the reader.
        override fun take(received: Received) {
            val got =
                EarlyImage(received.file.readBytes(), "airship \"${received.offer.namespace}\"")
            early = got
            scope.launch { offerEarly(got) }
            scope.launch {
                delay(EARLY_IMAGE_MS)
                if (early === got) early = null
            }
        }

        override fun peek(received: Received) {
            if (pending == null || received.offer.size >= PHOTO_MAX_BYTES) return
            val bytes = received.file.readBytes()
            scope.launch { offerImage(bytes, "the media namespace") }
        }
    }

    /** A message that came while a photo is awaited, by [source], for the log. */
    fun saw(source: String) {
        pending?.saw(source)
    }

    /** A photo [id] on svc53. */
    fun arrived(id: String, bytes: ByteArray) {
        val waiting = pending ?: return
        waiting.saw("svc53")
        if (!waiting.matches(id)) return say("svc53 photo $id is not ${waiting.uuid}, the one awaited")
        if (offerImage(bytes, "svc53 photo $id")) glassesPhotos.take(id)
    }

    /**
     * ev74 for [interaction]: the glasses took photo [uuid] and send it next. The wait for it starts again, and a photo
     * with another id is no longer taken for it.
     */
    fun captured(interaction: String, uuid: String) {
        val waiting = pending ?: return
        waiting.saw("ev74")
        if (interaction.isNotEmpty() && interaction != waiting.interaction) return
        waiting.since = System.currentTimeMillis()
        if (uuid.isEmpty()) return
        waiting.uuid = uuid
        glassesPhotos.take(uuid)?.let { offerImage(it, "svc53 photo $uuid") }
    }

    private fun PendingImage.matches(id: String) = uuid.isEmpty() || id.isEmpty() || id.equals(uuid, ignoreCase = true)

    /**
     * The photo for a visual question: inline in the request, or the file the glasses send over
     * airship. If they did not take one, ask with RemoteImageCaptureRequest (73); they answer 74
     * with the image's id and then send the file.
     */
    suspend fun photo(l: Svc15Link, interaction: String, visual: Visual): ByteArray? {
        // Enabled, the flag may keep the glasses from taking the photo; the log reports it as a possible cause, not a
        // proven one.
        val killswitch = l.onFrameKillswitch[interaction]?.toString() ?: "absent"
        say(
            "Photo for the question: imageUuid ${present(visual.imageUuid)}, captureHandle ${
            present(
                visual.captureHandle
            )
        }, " +
                "inline ${visual.inline?.let { "${it.size} bytes" } ?: "none"}, MMAI_ONFRAME_KILLSWITCH $killswitch")
        glassesPhotos.take(visual.imageUuid)?.let { bytes ->
            bytes.toModelJpeg()?.let {
                say("The photo had come already on svc53, ${bytes.size / 1000} KB")
                return it
            }
        }
        visual.inline?.let { bytes ->
            bytes.toModelJpeg()?.let {
                say("The photo came inside the request, ${bytes.size / 1000} KB")
                return it
            }
        }
        val waiting = PendingImage(interaction, System.currentTimeMillis())
        waiting.uuid = visual.imageUuid
        pending = waiting
        try {
            early?.let { offerEarly(it) }
            if (waiting.image.isCompleted) return waiting.image.await()
            if (!visual.glassesCaptured) {
                val m0 = l.m0 ?: return null
                val request =
                    ThriftWriter().bool(1, false).bool(2, true).bool(3, false).str(4, interaction)
                        .done()
                val failed = runSuspendCatching {
                    l.mux.send(
                        m0,
                        oxide.netEvent(EV_REMOTE_IMAGE_CAPTURE_REQUEST, request),
                        messageType = MT_NET_EVENT
                    )
                }.exceptionOrNull()
                if (failed != null) {
                    say("Could not ask the glasses for a photo: ${failed.message}")
                    return null
                }
                say("Asked the glasses for a photo with ev73 ${request.toHexString()}")
            } else {
                say("The glasses took a photo (${visual.imageUuid.ifEmpty { visual.captureHandle }}); waiting for it")
            }
            val image = awaitPhoto(waiting)
            if (image == null) {
                // The flag may block the photo, but it is no proof: say so on the line that reports the miss, not only
                // in the code.
                val mayBlock = if (killswitch == "true") {
                    ". MMAI_ONFRAME_KILLSWITCH is true, which may block assistant photos: assistant_on_sn.mmai_onframe_killswitch in Settings > Advanced > Feature flags"
                } else {
                    ""
                }
                say(
                    "No photo arrived in ${PHOTO_WAIT_MS / 1000} s; during the wait svc53 ${
                        waiting.count(
                            "svc53"
                        )
                    }, " +
                            "airship ${waiting.count("airship")}, ev74 ${waiting.count("ev74")}, ev65 ${
                                waiting.count(
                                    "ev65"
                                )
                            }$mayBlock"
                )
            }
            return image
        } finally {
            if (pending === waiting) pending = null
        }
    }

    /** The photo, or null once [PHOTO_WAIT_MS] have gone by since the wait began or last began again. */
    private suspend fun awaitPhoto(waiting: PendingImage): ByteArray? {
        while (true) {
            val left = waiting.since + PHOTO_WAIT_MS - System.currentTimeMillis()
            if (left <= 0) return null
            withTimeoutOrNull(left) { waiting.image.await() }?.let { return it }
        }
    }

    /** Hand [bytes] to the question waiting for a photo; true once it has one. */
    private fun offerImage(bytes: ByteArray, from: String): Boolean {
        val waiting = pending ?: return false
        if (waiting.image.isCompleted) return true
        val jpeg = bytes.toModelJpeg()
        if (jpeg == null) {
            say(
                "A file of ${bytes.size / 1000} KB from $from is not an image I can read: ${
                    bytes.hexHead()
                }"
            )
            return false
        }
        if (waiting.image.complete(jpeg)) say("Got the photo from $from, ${bytes.size / 1000} KB")
        return true
    }

    // Used once: a later question must not get it.
    private fun offerEarly(got: EarlyImage) {
        if (offerImage(got.bytes, got.from) && early === got) early = null
    }

    private fun present(s: String) = if (s.isEmpty()) "empty" else "present"

    companion object {
        private const val PHOTO_WAIT_MS = 8_000L
        private const val PHOTO_MAX_BYTES = 20_000_000L

        // Some pairs send the question's photo on "Sharing" just before it; a low-res one is about 13 KB.
        private const val EARLY_IMAGE_MS = 10_000L
        private const val EARLY_MAX_BYTES = 2_000_000L
    }
}
