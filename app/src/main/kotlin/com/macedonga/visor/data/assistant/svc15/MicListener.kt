package com.macedonga.visor.data.assistant.svc15

import android.content.Context
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.EV_START_OF_USER_SPEECH
import com.macedonga.visor.data.assistant.EV_START_REMOTE_INTERACTION
import com.macedonga.visor.data.assistant.GlassesMicRecognizer
import com.macedonga.visor.data.assistant.MT_NET_EVENT
import com.macedonga.visor.data.assistant.SpeechModels
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.Visual
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The glasses' microphone as the phone hears it: a question the glasses left to the server, a follow-up, a 3p turn. */
internal class MicListener(
    private val context: Context,
    private val store: DefaultAssistantConfigRepository,
    /** The phone's speech models, which hear the glasses. */
    private val models: SpeechModels,
    private val session: Svc15Session,
    private val answering: Answering,
    private val language: AssistantLanguage,
    private val wake: WakePhrase,
    private val oxide: Svc15Codec,
    private val scopes: CoroutineScopes,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    /**
     * The glasses opened their microphone for [micInteraction]. They recognise a "Hey Meta" question themselves and
     * send it as ev57; a follow-up after an answer they leave to the server. Both are heard here, and an utterance
     * is answered only if no ev57 for it has come a moment after it ended.
     */
    suspend fun listen(l: Svc15Link, micInteraction: String) {
        lateinit var turnEars: GlassesMicRecognizer
        lateinit var asked: () -> String
        val ended = session.listen(l, micInteraction) make@{ ended, heard ->
            if (micInteraction.isEmpty() || !store.config.value.enabled) return@make null
            say("Listening to the microphone for $micInteraction")
            // The question as the phone hears it, every utterance before the answer: the recogniser can split it, and its
            // first piece can be the wake word heard as words of the wearer's language.
            val words = CopyOnWriteArrayList<String>().also { l.words[micInteraction] = it }
            asked = { words.joinToString(" ").trim() }
            turnEars = GlassesMicRecognizer(
                context, models, language.spoken(l),
                onUtterance = utterance@{ text, startMs, endMs ->
                    val partner = l.partnerSessions[micInteraction]
                    if (partner != null) {
                        partnerUtterance(l, partner, turnEars, text, startMs, endMs)
                        return@utterance
                    }
                    if ((l.foreign || micInteraction !in l.answered) && !wake.isWakeWordOnly(text.trim())) words += text
                    scope.launch {
                        val interaction = l.partnerInteraction(micInteraction)
                        if (interaction !in l.partnerTurns) delay(OWN_RECOGNITION_GRACE_MS)
                        if (interaction in l.closed) return@launch
                        when {
                            // The question itself, which the glasses recognised and sent as ev57.
                            interaction in l.claimed && interaction !in l.answered -> Unit
                            // After an answer: a follow-up, a sub-interaction of its own as the server opens one.
                            interaction in l.answered -> {
                                val sub = UUID.randomUUID().toString()
                                val audio = if (answering.wantAudio()) turnEars.wav(startMs, endMs) else null
                                say("Heard \"$text\" myself: a follow-up, answered as $sub")
                                val start = oxide.netEvent(
                                    EV_START_OF_USER_SPEECH,
                                    ThriftWriter().str(1, sub).i64(2, startMs).done()
                                )
                                runSuspendCatching {
                                    l.mux.send(
                                        checkNotNull(l.m0),
                                        start,
                                        messageType = MT_NET_EVENT
                                    )
                                }
                                    .onFailure { return@launch say("The follow-up did not reach the glasses: ${it.message}") }
                                l.claimed.add(sub)
                                answering.answer(
                                    l,
                                    sub,
                                    if (audio != null) "" else text,
                                    Visual.NONE,
                                    audio = audio,
                                    fallbackTranscript = text
                                )
                            }
                            // Nothing came from the glasses: the whole question was left to the server. Their own
                            // transcript comes only after their stream ends, so wait for that, and never answer the wake word.
                            else -> {
                                if (wake.isWakeWordOnly(text.trim())) return@launch
                                if (interaction !in l.partnerTurns) {
                                    // Glasses that leave every question to the server keep the microphone open (#170): no transcript of theirs is coming.
                                    if (withTimeoutOrNull(MIC_END_WAIT_MS) { ended.await() } != null) delay(
                                        QUESTION_GRACE_MS
                                    )
                                    else say("The glasses kept their microphone open: answering without waiting for it")
                                }
                                if (session.link !== l || interaction in l.closed || !l.claimed.add(interaction)) return@launch
                                l.fresh.add(interaction)
                                val question = asked().ifEmpty { text }
                                val audio = if (answering.wantAudio()) turnEars.wav() else null
                                l.words.remove(micInteraction)
                                say("Heard \"$question\" myself: the glasses left this question to the server")
                                answering.answer(
                                    l,
                                    interaction,
                                    if (audio != null) "" else question,
                                    Visual.NONE,
                                    audio = audio,
                                    fallbackTranscript = question
                                )
                            }
                        }
                    }
                },
                onProblem = say,
                onDone = {
                    heard.complete(Unit)
                    // With a speech language set, the question waits for these words instead of the glasses'.
                    if (store.config.value.speechLanguage.isNotEmpty() && language.chosenLocale() == null) {
                        l.heard.getOrPut(micInteraction) { CompletableDeferred() }.complete(asked())
                    }
                },
                keepAudio = answering.wantAudio(),
                scopes = scopes,
            )
            turnEars
        } ?: return
        // With direct audio on, a question neither the glasses nor the phone's recogniser transcribed still has its audio.
        if (answering.wantAudio()) scope.launch {
            // Glasses that keep the microphone open (#196): the audio goes once the speech has ended a while, or at a cap.
            val closed = withTimeoutOrNull(MIC_OPEN_CAP_MS) {
                while (!ended.isCompleted && (turnEars.quietMs() ?: 0L) < MIC_END_WAIT_MS) delay(
                    QUIET_POLL_MS
                )
                ended.isCompleted
            }
            if (closed == true) delay(QUESTION_GRACE_MS)
            val interaction = l.partnerInteraction(micInteraction)
            if (session.link !== l || interaction in l.closed || interaction in l.partnerTurns || interaction in l.claimed) return@launch
            val audio = turnEars.wav(minMs = UNCLAIMED_AUDIO_MS) ?: return@launch
            if (!l.claimed.add(interaction)) return@launch
            l.fresh.add(interaction)
            val question = asked()
            l.words.remove(micInteraction)
            say("Sending ${audio.size / 1000} KB of audio: the glasses left this question to the server")
            answering.answer(l, interaction, "", Visual.NONE, audio = audio, fallbackTranscript = question)
        }
    }

    private fun partnerUtterance(
        l: Svc15Link,
        partner: PartnerSession,
        turnEars: GlassesMicRecognizer,
        text: String,
        startMs: Long,
        endMs: Long
    ) {
        if (session.link !== l || wake.isWakeWordOnly(text.trim())) return
        val words = wake.withoutWakeWord(text)
        if (words.isEmpty()) return
        // A turn still waiting for its last segments takes this one too.
        synchronized(partner) {
            partner.joining?.let { held ->
                held += words
                partner.lastSpeechEnd = endMs
                return
            }
        }
        val interaction = l.claim(partner, endMs) ?: return say("Dropped while answering: $text")
        l.sessionOf[interaction] = partner.id
        l.partnerTurns.add(interaction)
        if (interaction == partner.initialInteraction) l.fresh.add(interaction)
        val held = mutableListOf(words)
        synchronized(partner) { partner.joining = held }
        scope.launch {
            try {
                // The question's other segments come within this grace; they are joined into it.
                delay(PARTNER_JOIN_MS)
                // The first piece of the first turn can be the wake word heard as a word of the wearer's language
                // ("хайнета", "примета"): a lone word waits longer for the rest, and is left out once the rest comes.
                val lone = interaction == partner.initialInteraction && words.trim()
                    .split(Regex("\\s+")).size == 1
                if (lone) {
                    var waited = 0L
                    while (waited < LONE_WORD_WAIT_MS && synchronized(partner) { held.size == 1 } && !partner.microphoneEnded) {
                        delay(LONE_WORD_POLL_MS)
                        waited += LONE_WORD_POLL_MS
                    }
                }
                val (question, speechEnd) = synchronized(partner) {
                    partner.joining = null
                    val parts = if (lone && held.size > 1) held.drop(1) else held
                    parts.joinToString(" ") to partner.lastSpeechEnd.coerceAtLeast(endMs)
                }
                val audio = if (answering.wantAudio()) turnEars.wav(startMs, speechEnd) else null
                if (!answering.awaitPartnerWake(l, interaction)) return@launch
                if (interaction != partner.initialInteraction) {
                    if (partner.microphoneEnded) return@launch
                    val m0 = l.m0 ?: return@launch
                    l.mux.send(
                        m0,
                        oxide.netEvent(
                            EV_START_REMOTE_INTERACTION,
                            ThriftWriter().str(1, interaction).done()
                        ),
                        messageType = MT_NET_EVENT
                    )
                    l.mux.send(
                        m0,
                        oxide.netEvent(
                            EV_START_OF_USER_SPEECH,
                            ThriftWriter().str(1, interaction).i64(2, startMs).done()
                        ),
                        messageType = MT_NET_EVENT
                    )
                    l.speechStarted.add(interaction)
                }
                say("Heard \"$question\" myself in verified 3p session ${partner.id}, turn $interaction")
                answering.answer(
                    l,
                    interaction,
                    if (audio != null) "" else question,
                    Visual.NONE,
                    audio = audio,
                    fallbackTranscript = question
                )
            } catch (cancel: CancellationException) {
                synchronized(partner) { if (partner.joining === held) partner.joining = null }
                l.end(partner)
                throw cancel
            } catch (error: Exception) {
                l.end(partner)
                say("3p: could not handle turn $interaction: ${error.message}")
            }
        }
    }

    companion object {
        /** How long the glasses' own recognition gets to send its ev57 before the server's answer goes instead. */
        private const val OWN_RECOGNITION_GRACE_MS = 1_200L

        // Glasses that never close their microphone time out on a longer wait (#170).
        private const val MIC_END_WAIT_MS = 4_000L

        // The longest direct audio question while the glasses keep the microphone open.
        private const val MIC_OPEN_CAP_MS = 12_000L
        private const val QUIET_POLL_MS = 250L
        private const val QUESTION_GRACE_MS = 3_000L
        private const val UNCLAIMED_AUDIO_MS = 900L

        // How long a 3p turn waits for the rest of its question before it is answered.
        private const val PARTNER_JOIN_MS = 1_500L

        // How much longer a 3p question that is so far one word (often the wake word misheard) waits for the rest.
        private const val LONE_WORD_WAIT_MS = 6_000L
        private const val LONE_WORD_POLL_MS = 200L
    }
}
