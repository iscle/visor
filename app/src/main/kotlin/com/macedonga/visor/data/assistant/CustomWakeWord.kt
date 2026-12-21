package com.macedonga.visor.data.assistant

import android.media.MediaCodec
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.proto.meta.assistant.CustomWakewordEnrollmentStreamHeader
import com.macedonga.visor.domain.model.assistant.WakeWordResult
import com.macedonga.visor.domain.repository.assistant.WakeWordRepository
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The glasses' own custom wake word enrolment, as the Meta app runs it when it enrols on the device: the phone opens a
 * session (390) that keeps the glasses from waking on the phrase, asks for each recording (394), sends the phrase and
 * the recordings in one batch (386), and closes the session (391). The glasses build the model themselves and answer
 * with a result (368); there is no server in it. Thrift fields from the Meta app's schema, 1-based.
 */
class CustomWakeWord internal constructor(
    private val send: suspend (Int, ByteArray) -> Boolean,
    // The glasses' mic as a Bluetooth headset, for when they send no audio over the link.
    private val headset: suspend (Long, (String) -> Unit, (Int) -> Unit) -> ByteArray?,
    // How long the glasses' result is waited for, after the batch and after it is sent again.
    private val firstReplyMs: Long = FIRST_REPLY_MS,
    private val resentReplyMs: Long = RESENT_REPLY_MS,
) : WakeWordRepository {
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private val _results = MutableSharedFlow<WakeWordResult>(extraBufferCapacity = 4)

    override val results: SharedFlow<WakeWordResult> = _results.asSharedFlow()

    @Volatile
    private var answer: CompletableDeferred<WakeWordResult>? = null

    // Set when the glasses' own stream brought next to no audio in this session.
    @Volatile
    private var starved = false

    override suspend fun begin(phrase: String): String? {
        starved = false
        val session = UUID.randomUUID().toString()
        return session.takeIf {
            send(
                EV_SESSION_BEGIN,
                ThriftWriter().str(1, it).str(2, phrase).done()
            )
        }
    }

    /** Ask the glasses to start or stop recording one sample. */
    private suspend fun capture(start: Boolean, request: String): Boolean =
        send(EV_CAPTURE_CONTROL, ThriftWriter().bool(1, start).str(2, request).done())

    @Volatile
    private var take: Take? = null

    private val _level = MutableStateFlow(0f)

    override val level: StateFlow<Float> = _level.asStateFlow()

    override suspend fun record(ms: Long): ByteArray? {
        if (starved) headsetTake(ms)?.let { return speechOf(it) }
        return ownTake(ms)
    }

    private suspend fun headsetTake(ms: Long): ByteArray? = try {
        headset(ms, ::note) { peak -> _level.value = (peak / LOUD).coerceIn(0f, 1f) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        note("headset take failed: ${e.message}")
        null
    } finally {
        _level.value = 0f
    }

    /** One sample from the glasses' own stream on the assistant's channel (header 6106, data 6100, end 6101). */
    private suspend fun ownTake(ms: Long): ByteArray? {
        val request = UUID.randomUUID().toString()
        val t = Take(
            request,
            _level,
            runCatching { MicOpusDecoder.newCodec() }.getOrElse { note("no Opus decoder: ${it.message}"); return null })
        take = t
        val started = System.currentTimeMillis()
        var elapsed = 0L
        try {
            if (!capture(true, request)) return null
            withTimeoutOrNull(ms) { t.ended.await() }
            elapsed = System.currentTimeMillis() - started
            capture(false, request)
            withTimeoutOrNull(END_MS) { t.ended.await() }
        } finally {
            take = null
            _level.value = 0f
            t.close()
        }
        t.refused?.let {
            note("the glasses record $it; the decoder takes mono 16 kHz only")
            return null
        }
        note("recorded ${t.pcm.size() / BYTES_PER_MS} ms in ${t.packets} packets" + (t.header?.let { ", header $it" }
            ?: ""))
        // Under half its time in audio is a starved stream, as the Meta app counts it.
        if (!starved && t.pcm.size() / BYTES_PER_MS < elapsed / 2) {
            starved = true
            note("the glasses' stream brought next to no audio; the next takes try their headset mic")
        }
        return speechOf(t.pcm.toByteArray())
    }

    internal fun onStream(type: Int, payload: ByteArray) {
        val t = take ?: return
        when (type) {
            MT_ENROLLMENT_HEADER -> header(t, payload)
            MT_STREAMER_DATA -> if (t.refused == null) for (packet in payload.opusPackets()) t.decode(packet)
            // The glasses send an empty 6101 right after the header, as the stream opens: only one after audio ends the take.
            MT_STREAMER_END -> if (t.packets > 0) t.ended.complete(Unit)
        }
    }

    /**
     * 6106 CustomWakewordEnrollmentStreamHeader {1 request_id, 2 audio_streamer_spec}: one for another capture is not
     * this one's, and audio other than mono 16 kHz fails the take, as in the Meta app.
     */
    private fun header(t: Take, payload: ByteArray) {
        when (val read = readHeader(t.request, payload)) {
            is TakeHeader.Other -> note("a stream header for capture ${read.request}, not ${t.request}; ignored")
            is TakeHeader.Refused -> {
                t.header = payload.toHexString(0, minOf(48, payload.size))
                t.refused = read.why
                t.ended.complete(Unit)
            }

            TakeHeader.Fine -> t.header = payload.toHexString(0, minOf(48, payload.size))
        }
    }

    /** What a 6106 means for the take of [request]. */
    internal sealed interface TakeHeader {
        class Other(val request: String) : TakeHeader
        class Refused(val why: String) : TakeHeader
        data object Fine : TakeHeader
    }

    /** One recording on its way in: the decoder, and the 16 kHz PCM so far. */
    private class Take(val request: String, val level: MutableStateFlow<Float>, val codec: MediaCodec) {
        val pcm = ByteArrayOutputStream()
        val ended = CompletableDeferred<Unit>()
        var header: String? = null

        // What the header says the glasses record, when the decoder cannot take it.
        @Volatile
        var refused: String? = null
        var packets = 0
        private val info = MediaCodec.BufferInfo()

        @Synchronized
        fun decode(packet: ByteArray) {
            packets++
            runCatching {
                for (samples in codec.decode16k(packet, 0, info)) {
                    val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    samples.forEach { bytes.putShort(it) }
                    pcm.write(bytes.array())
                    val loud = samples.maxOfOrNull { abs(it.toInt()) } ?: 0
                    level.value = (loud / LOUD).coerceIn(0f, 1f)
                }
            }
        }

        @Synchronized
        fun close() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    override suspend fun enroll(phrase: String, clips: List<ByteArray>): WakeWordResult? {
        val id = UUID.randomUUID().toString()
        val waiting = CompletableDeferred<WakeWordResult>()
        answer = waiting
        val batch = ThriftWriter().str(1, phrase).listOfBinaries(2, clips).str(3, id).done()
        if (!send(EV_BATCH_ENROLLMENT, batch)) return null
        note("sent \"$phrase\" with ${clips.size} recordings (${clips.sumOf { it.size }} bytes)")
        withTimeoutOrNull(firstReplyMs) { waiting.await() }?.let { return it }
        // As the Meta app: no reply to the first send, so the same batch once more, with a longer wait.
        note("no reply in ${firstReplyMs / 1000} s; sending the recordings again")
        if (!send(EV_BATCH_ENROLLMENT, batch)) return null
        return withTimeoutOrNull(resentReplyMs) { waiting.await() }
    }

    /** Delete the enrolled phrase, as the Meta app does: an empty utterance under a new id. The glasses answer with a result. */
    suspend fun clear(): Boolean =
        send(
            EV_UTTERANCE,
            ThriftWriter().i32(1, 0).i32(2, 1).str(3, "").str(4, ByteArray(0))
                .str(5, UUID.randomUUID().toString()).done()
        )

    override suspend fun end(session: String): Boolean =
        send(EV_SESSION_END, ThriftWriter().str(1, session).i32(2, 0).done())

    internal fun onResult(fields: Map<Int, Any?>) {
        val result = WakeWordResult(
            success = fields[1] == true,
            error = fields[2].asText(),
            wakeword = fields[3].asText(),
            transcript = fields[4].asText(),
            enrollmentId = fields[5].asText(),
        )
        note("${if (result.success) "enrolled \"${result.wakeword}\"" else "refused: ${result.error}"} (heard \"${result.transcript}\")")
        answer?.complete(result)
        _results.tryEmit(result)
    }

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    companion object {
        /** The 6106 [payload] for the take of [request]; one that does not read is taken as fine, as before. */
        internal fun readHeader(request: String, payload: ByteArray): TakeHeader {
            val header = runCatching { CustomWakewordEnrollmentStreamHeader.parseFrom(payload) }.getOrNull()
                ?: return TakeHeader.Fine
            if (header.requestId.isNotEmpty() && header.requestId != request) return TakeHeader.Other(header.requestId)
            val spec = header.takeIf { it.hasAudioStreamerSpec() }?.audioStreamerSpec ?: return TakeHeader.Fine
            if (spec.channelCount != 1 || spec.audioSampleRate != SAMPLE_RATE) {
                return TakeHeader.Refused("${spec.channelCount} channels at ${spec.audioSampleRate} Hz")
            }
            return TakeHeader.Fine
        }

        internal const val MT_STREAMER_DATA = 6100
        internal const val MT_STREAMER_END = 6101
        internal const val MT_ENROLLMENT_HEADER = 6106
        internal const val EV_RESULT = 368
        private const val END_MS = 2_000L
        internal const val BYTES_PER_MS = 32

        // A voice near the glasses peaks around a third of full scale.
        private const val LOUD = 12_000f
        private const val EV_UTTERANCE = 365
        private const val EV_BATCH_ENROLLMENT = 386
        private const val EV_SESSION_BEGIN = 390
        private const val EV_SESSION_END = 391
        private const val EV_CAPTURE_CONTROL = 394

        // The Meta app waits 30 s for the glasses' result, then sends the batch again and waits 90 s.
        private const val FIRST_REPLY_MS = 30_000L
        private const val RESENT_REPLY_MS = 90_000L
        private const val SAMPLE_RATE = 16_000
    }
}

/**
 * The Opus packets in one stream chunk. The AudioStreamer spec names several framings; whichever reads the chunk to
 * its last byte is the one: a 4-byte little-endian length per packet, a big-endian one, the 16-byte record of the
 * assistant's own stream (see [GlassesMicRecognizer.hear]), or one bare packet.
 */
internal fun ByteArray.opusPackets(): List<ByteArray> {
    fun lengthPrefixed(order: ByteOrder): List<ByteArray>? {
        val b = ByteBuffer.wrap(this@opusPackets).order(order)
        val out = mutableListOf<ByteArray>()
        while (b.remaining() >= 5) {
            val n = b.int
            if (n <= 0 || n > b.remaining()) return null
            out += ByteArray(n).also { b.get(it) }
        }
        return out.takeIf { b.remaining() == 0 && it.isNotEmpty() }
    }

    fun records(): List<ByteArray>? {
        val b = ByteBuffer.wrap(this@opusPackets)
        val out = mutableListOf<ByteArray>()
        while (b.remaining() >= 16) {
            b.position(b.position() + 8)
            val n = b.order(ByteOrder.BIG_ENDIAN).int
            b.int
            if (n <= 0 || n > b.remaining()) return null
            out += ByteArray(n).also { b.get(it) }
        }
        return out.takeIf { b.remaining() == 0 && it.isNotEmpty() }
    }
    return lengthPrefixed(ByteOrder.LITTLE_ENDIAN) ?: lengthPrefixed(ByteOrder.BIG_ENDIAN)
    ?: records() ?: listOf(this)
}

/** [pcm] (16 kHz 16-bit LE) cut to where the voice is, with a little room each side; null when it never rises. */
private fun speechOf(pcm: ByteArray): ByteArray? {
    val frame = 320 // 10 ms
    val frames = pcm.size / frame
    if (frames == 0) return null
    val b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
    val levels = DoubleArray(frames) { f ->
        var sum = 0.0
        for (k in 0 until frame / 2) {
            val v = b.getShort(f * frame + k * 2).toDouble()
            sum += v * v
        }
        sqrt(sum / (frame / 2))
    }
    // The quiet tenth of the recording is the room; the voice stands well above it.
    val floor = levels.sorted()[frames / 10]
    val loud = maxOf(floor * 4, 300.0)
    val first = levels.indexOfFirst { it > loud }
    if (first < 0) return null
    val last = levels.indexOfLast { it > loud }
    val from = maxOf(0, first - 15) * frame
    val to = minOf(frames, last + 25) * frame
    return pcm.copyOfRange(from, to)
}
