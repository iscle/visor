package com.macedonga.visor.data.assistant.svc15

import com.google.protobuf.ByteString
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.EV_FINAL_TRANSCRIPTION
import com.macedonga.visor.data.assistant.EV_KEEP_AIR_SESSION_ALIVE
import com.macedonga.visor.data.assistant.EV_LIVE_AI_CLIENT_RECEIVED_FIRST_FRAME
import com.macedonga.visor.data.assistant.EV_MWA_VOICE_INTERACTION_COMPLETE
import com.macedonga.visor.data.assistant.EV_ON_PHONE_UNDERSTANDING
import com.macedonga.visor.data.assistant.EV_PARTIAL_VOICE_INTERACTION_FULFILLMENT_RESPONSE
import com.macedonga.visor.data.assistant.EV_SESSION_STATE_BROADCAST
import com.macedonga.visor.data.assistant.EV_START_OF_USER_SPEECH
import com.macedonga.visor.data.assistant.EV_TTS_END_INFO
import com.macedonga.visor.data.assistant.EV_TTS_START_INFO
import com.macedonga.visor.data.assistant.EV_VOICE_ACTION_RESPONSE
import com.macedonga.visor.data.assistant.MT_NET_EVENT
import com.macedonga.visor.data.assistant.MT_SEGMENTED_BUFFER
import com.macedonga.visor.data.assistant.MT_SEGMENTED_HEADER
import com.macedonga.visor.data.assistant.MT_STREAM_AUDIO
import com.macedonga.visor.data.assistant.MT_STREAM_END
import com.macedonga.visor.data.assistant.MT_STREAM_HEADER
import com.macedonga.visor.data.assistant.OpusPacket
import com.macedonga.visor.data.assistant.REPLY_INTENT
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.meta.assistant.segmentedMessageBuffer
import com.macedonga.visor.data.proto.meta.assistant.segmentedMessageHeader
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.util.runSuspendCatching
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.delay

/** An answer that ends on a question. */
internal val ASKS = Regex("""[?？؟][\s"'”’»)]*$""")

/** What the phone sends the glasses on m0 and s0: the session's announcement, an answer's events, VARM and audio. */
internal class Svc15Wire(
    private val oxide: Svc15Codec,
    private val thrift: Thrift,
    private val session: Svc15Session,
    /** The connected glasses have a display: each answer then comes with a card for it. */
    private val display: () -> Boolean,
    /** The voice the glasses speak in (assistant_voice_id), for answers in their own voice. */
    private val glassesVoice: () -> String?,
    private val say: (String) -> Unit,
) {
    /**
     * A NetEvent onto the session, at [type]. As the Meta app sends them: over 1 KB, to glasses of assistant protocol 1
     * or later, as a segmented message.
     */
    suspend fun sendNetEvent(l: Svc15Link, m0: Int, event: ByteArray, type: Int = MT_NET_EVENT) {
        if (event.size <= SEGMENT_BYTES || l.protocol == 0) return l.mux.send(
            m0,
            event,
            messageType = type
        )
        val id = UUID.randomUUID().toString()
        l.mux.send(m0, segmentedMessageHeader {
            this.type = MT_NET_EVENT
            totalSize = event.size
            this.messageId = id
        }.toByteArray(), messageType = MT_SEGMENTED_HEADER)
        var at = 0
        while (at < event.size) {
            val end = minOf(event.size, at + SEGMENT_BYTES)
            val piece = segmentedMessageBuffer {
                buffer = ByteString.copyFrom(event, at, end - at); this.messageId = id; eom =
                end == event.size
            }.toByteArray()
            l.mux.send(m0, piece, messageType = MT_SEGMENTED_BUFFER)
            at = end
        }
    }

    /** Four events that tell the glasses a working assistant backend is behind this client. */
    suspend fun announceSession(mux: DataXConnection, m0: Int) {
        val sid = UUID.randomUUID().toString()
        val firstFrame = ThriftWriter().str(1, sid).i32(2, 1).i32(3, 0).done()
        for ((event, body) in oxide.serverHello(sid) + (EV_LIVE_AI_CLIENT_RECEIVED_FIRST_FRAME to firstFrame)) {
            mux.send(m0, oxide.netEvent(event, body), messageType = MT_NET_EVENT)
            delay(20)
        }
    }

    /** ev339 echoed straight back as ev333, field for field. */
    suspend fun mirrorState(l: Svc15Link, m0: Int, body: ByteArray) {
        val state = runCatching { thrift.loads(body) }.getOrNull() ?: return
        val w = ThriftWriter()
        for (f in state.keys.sorted()) {
            val v = state[f]
            if (v is Long) w.i32(f, v.toInt())
        }
        l.mux.send(m0, oxide.netEvent(EV_SESSION_STATE_BROADCAST, w.done()), messageType = MT_NET_EVENT)
    }

    /**
     * Keep a partner turn open through response generation and TTS; other turns retain their ev392 keepalive.
     */
    suspend fun holdOn(l: Svc15Link, interaction: String) {
        val partner = interaction in l.partnerTurns
        var seq = 1
        if (partner) say("3p: keeping $interaction open with ev61") else delay(HOLD_ON_MS)
        while (session.link === l && interaction !in l.closed) {
            val m0 = l.m0 ?: return
            val keep = if (partner) {
                oxide.netEvent(
                    EV_PARTIAL_VOICE_INTERACTION_FULFILLMENT_RESPONSE,
                    ThriftWriter().str(2, interaction).bool(3, false).done()
                )
            } else {
                oxide.netEvent(
                    EV_KEEP_AIR_SESSION_ALIVE,
                    ThriftWriter().str(1, "AwaitingResponse").i32(2, KEEP_ALIVE_MS).i32(3, seq++)
                        .str(4, interaction).done()
                )
            }
            // m0 closed or the link gone: nothing is waiting any more.
            if (runSuspendCatching { l.mux.send(m0, keep, messageType = MT_NET_EVENT) }.isFailure) return
            delay(HOLD_ON_MS)
        }
    }

    /** ev71, ev52 and ev342, with explicit NetEvent types for partner turns and tagged type 0 otherwise. */
    suspend fun preamble(l: Svc15Link, interaction: String, transcript: String, text: String) {
        val m0 = checkNotNull(l.m0)
        val responseType = if (interaction in l.partnerTurns) MT_NET_EVENT else 0
        val e71 = ThriftWriter().str(1, interaction).done()
        val e52 =
            ThriftWriter().str(1, transcript.ifEmpty { text }).i32(2, 0).str(4, "").bool(7, false)
                .str(8, interaction).done()
        val e342 =
            ThriftWriter().str(1, interaction).bool(2, false).str(3, REPLY_INTENT).bool(4, false)
                .done()
        for ((type, event, body) in listOf(
            Triple(MT_NET_EVENT, EV_START_OF_USER_SPEECH, e71),
            Triple(responseType, EV_FINAL_TRANSCRIPTION, e52),
            Triple(responseType, EV_ON_PHONE_UNDERSTANDING, e342),
        )) {
            if (event == EV_START_OF_USER_SPEECH && interaction in l.partnerTurns) continue
            sendNetEvent(l, m0, oxide.netEvent(event, body), type)
            delay(20)
        }
    }

    /**
     * The answer in the glasses' own voice: a VARM that streams nothing, then ev60 with the text, which is what makes
     * them speak it with their own TTS. [speaking] runs just before the answer goes.
     */
    suspend fun speakOnGlasses(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        text: String,
        listen: Boolean = true,
        speaking: () -> Unit = {},
    ) {
        val m0 = checkNotNull(l.m0)
        val partner = interaction in l.partnerTurns
        check(!partner || (session.link === l && l.partnerCanAnswer(interaction))) { "The glasses closed this 3p turn before the answer" }
        if (!partner) preamble(l, interaction, transcript, text)
        session.show(l, AssistantPhase.SPEAKING)
        val voiceId = glassesVoice()
        val card = if (display() && text.isNotEmpty()) oxide.answerCard(text) else null
        val end = TurnEnd(text, listen)
        val answer = oxide.netEvent(
            EV_VOICE_ACTION_RESPONSE,
            oxide.varm(
                interaction,
                transcript,
                text,
                onGlasses = true,
                voiceId = voiceId,
                card = card != null,
                requiresAnswer = end.requiresAnswer,
                followUp = end.followUp,
                endSession = end.endSession,
            )
        )
        val complete = voiceComplete(interaction, text, listen, card)
        // Without simplified forwarding the VARM is acted on as it lands, so the text must be there before it.
        val events = when {
            partner -> listOf(answer)
            l.simplified -> listOf(answer, complete)
            else -> listOf(complete, answer)
        }
        speaking()
        for (event in events) {
            sendNetEvent(l, m0, event)
            delay(20)
        }
        l.mux.send(m0, answerAlive(interaction), messageType = MT_NET_EVENT)
        say(
            if (text.isEmpty()) "Ended the turn without a word: every tool did what was asked" else "Answered in the glasses' voice${
                voiceId?.let { " ($it)" }.orEmpty()
            }: \"$text\""
        )
    }

    /**
     * Stream phone speech; partner turns with simplified forwarding send the VARM before audio. [speaking] runs just
     * before ev388, as the audio starts.
     */
    suspend fun stream(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        text: String,
        packets: List<OpusPacket>,
        complete: Boolean,
        listen: Boolean,
        card: String? = null,
        speaking: () -> Unit = {},
    ) {
        val mux = l.mux
        val m0 = checkNotNull(l.m0)
        val s0 = checkNotNull(l.s0)
        check(interaction !in l.partnerTurns || (session.link === l && l.partnerCanAnswer(interaction))) { "The glasses closed this 3p turn before playback" }
        if (interaction !in l.partnerTurns) preamble(l, interaction, transcript, text)
        val end = TurnEnd(text, listen)
        val answer = oxide.netEvent(
            EV_VOICE_ACTION_RESPONSE,
            oxide.varm(
                interaction, transcript, text, card = card != null,
                requiresAnswer = end.requiresAnswer, followUp = end.followUp, endSession = end.endSession,
            )
        )
        val answerBeforeAudio = l.simplified && interaction in l.partnerTurns
        if (answerBeforeAudio) sendNetEvent(l, m0, answer)
        val mono = System.nanoTime() / 1_000_000
        speaking()
        val e388 =
            ThriftWriter().i64(1, System.currentTimeMillis()).i64(2, mono).str(3, interaction)
                .done()
        mux.send(m0, oxide.netEvent(EV_TTS_START_INFO, e388), messageType = MT_NET_EVENT)
        delay(20)

        // Field 1 is the stream the glasses allocated. Without it they drop the stream silently.
        val streamInteraction =
            if (interaction in l.partnerTurns) l.sessionOf.getValue(interaction) else interaction
        val streamId = l.streamIds[interaction] ?: l.streamIds[streamInteraction] ?: l.latestStream
        val header = DefaultAssistantRepository.streamHeader(streamId, interaction)
        if (streamId.isEmpty()) say("No stream id from the glasses for this answer; it may not play")
        mux.send(s0, header, messageType = MT_STREAM_HEADER)

        session.show(l, AssistantPhase.SPEAKING)
        val start = System.nanoTime()
        var dueUs = 0L
        for ((i, chunk) in packets.chunked(2).withIndex()) {
            check(interaction !in l.partnerTurns || (session.link === l && l.partnerCanAnswer(interaction))) { "The glasses closed this 3p turn during playback" }
            val frame = chunk.fold(ByteArray(0)) { acc, p ->
                acc + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(p.data.size)
                    .array() + p.data
            }
            // As the Meta app sends its answers: every piece tagged STREAM_AUDIO, at most 4060 bytes each.
            for (at in frame.indices step AUDIO_PIECE_BYTES) {
                mux.send(s0, frame.copyOfRange(at, minOf(at + AUDIO_PIECE_BYTES, frame.size)), messageType = MT_STREAM_AUDIO)
            }
            if (i == 0 && l.simplified && !answerBeforeAudio) sendNetEvent(l, m0, answer)
            dueUs += chunk.sumOf { it.durationUs }
            val wait = dueUs / 1000 - (System.nanoTime() - start) / 1_000_000
            if (wait > 0) delay(wait)
        }
        mux.send(s0, ByteArray(0), messageType = MT_STREAM_END)
        if (!l.simplified) sendNetEvent(l, m0, answer)
        // Without it the glasses stay in their answering state with the mic on, and never offer a follow-up.
        if (complete) sendNetEvent(
            l,
            m0,
            voiceComplete(interaction, text, listen, card, streamed = true)
        )

        val e389 = ttsEnd(interaction, mono, packets.sumOf { it.durationUs } / 1000)
        for (event in listOf(oxide.netEvent(EV_TTS_END_INFO, e389), answerAlive(interaction))) {
            mux.send(m0, event, messageType = MT_NET_EVENT)
            delay(20)
        }
        say("Answered: \"$text\"")
    }

    /**
     * ev60. An answer that asks something has the glasses listen for the reply, without the wake word; any other answer
     * offers a follow-up, as the VARM's own shouldSmartFollowUp does.
     */
    private fun voiceComplete(
        interaction: String,
        text: String,
        listen: Boolean,
        card: String?,
        streamed: Boolean = false
    ) = TurnEnd(text, listen).let { end ->
        oxide.netEvent(
            EV_MWA_VOICE_INTERACTION_COMPLETE,
            oxide.interactionComplete(
                interaction,
                text,
                expectsAnswer = end.requiresAnswer,
                followUp = end.followUp,
                card = card,
                streamed = streamed,
            ),
        )
    }

    /** ev389 TtsEndInfo {1 serverTsMs, 2 lastFrameTs, 3 ttsDurationMs, 4 interactionId}: [ms] of audio played. */
    fun ttsEnd(interaction: String, mono: Long, ms: Long): ByteArray =
        ThriftWriter().i64(1, System.currentTimeMillis()).i64(2, mono).i64(3, ms).str(4, interaction).done()

    /**
     * ev392 KeepWearableAirSessionAlive {1 reason, 2 durationMs, 3 sequenceNumber, 4 interactionId}: the answer has
     * gone; the glasses wait as long again as while it was made.
     */
    fun answerAlive(interaction: String) =
        oxide.netEvent(
            EV_KEEP_AIR_SESSION_ALIVE,
            ThriftWriter().str(1, "VoiceActionResponseMessage").i32(2, KEEP_ALIVE_MS)
                .i32(3, 1).str(4, interaction).done()
        )

    /**
     * How a turn ends, said alike in ev60 and in the VARM's CuResponseHeader. An answer that asks something has the
     * glasses listen for the reply; any other offers a follow-up; one that may not listen ends the session.
     */
    internal class TurnEnd(text: String, listen: Boolean) {
        val requiresAnswer = listen && ASKS.containsMatchIn(text)
        val followUp = listen && text.isNotEmpty()
        val endSession = !listen
    }

    companion object {
        private const val HOLD_ON_MS = 3_000L

        // ev392's durationMs: how much longer the glasses wait, each time it is sent.
        private const val KEEP_ALIVE_MS = 20_000

        /** The most a NetEvent goes as in one piece, and the size of each piece of a bigger one, as the Meta app sends them. */
        private const val SEGMENT_BYTES = 1_024

        // The most audio one STREAM_AUDIO carries, as the Meta app cuts it.
        private const val AUDIO_PIECE_BYTES = 4_060
    }
}
