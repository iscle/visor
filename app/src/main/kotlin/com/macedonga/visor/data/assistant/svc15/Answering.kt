package com.macedonga.visor.data.assistant.svc15

import android.content.Context
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import com.macedonga.visor.data.assistant.CloudSpeech
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.GlassesToolbox
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.OpusPacket
import com.macedonga.visor.data.assistant.Reply
import com.macedonga.visor.data.assistant.SpeechError
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.Visual
import com.macedonga.visor.data.assistant.Voice
import com.macedonga.visor.data.assistant.soundsVisual
import com.macedonga.visor.data.assistant.toModelJpeg
import com.macedonga.visor.data.assistant.why
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.asAnswer
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** One turn answered: the photo, the model, and the answer spoken in the voice chosen. */
internal class Answering(
    private val context: Context,
    private val store: DefaultAssistantConfigRepository,
    private val brain: ModelConversation,
    private val session: Svc15Session,
    private val wire: Svc15Wire,
    private val photos: QuestionPhotos,
    private val turns: TurnBook,
    private val language: AssistantLanguage,
    private val wake: WakePhrase,
    private val voice: Voice,
    private val oxide: Svc15Codec,
    /** The cloud voice, when the wearer chose one. */
    private val speech: CloudSpeech,
    /** The Live view's picture now, when one runs: the image for every question asked meanwhile. */
    private val liveFrame: suspend () -> ByteArray?,
    private val cameraAction: suspend (CameraAction) -> Boolean,
    /** The connected glasses have a display: each answer then comes with a card for it. */
    private val display: () -> Boolean,
    private val scope: CoroutineScope,
    private val defaultDispatcher: CoroutineDispatcher,
    private val say: (String) -> Unit,
) {
    /** The model hears the question's audio. */
    fun wantAudio(): Boolean {
        val c = store.config.value
        return c.audioInput && c.provider.audio && !store.cannotHear(c)
    }

    suspend fun awaitPartnerWake(l: Svc15Link, interaction: String): Boolean {
        val partner = l.partnerSession(interaction) ?: return interaction !in l.partnerTurns
        if (session.link !== l || l.ended(partner) || interaction in l.closed) return false
        val verified = withTimeoutOrNull(WAKE_VERIFICATION_WAIT_MS) { partner.wake.await() }
        if (verified != true) {
            l.end(partner)
            say("3p: wake was not verified for session ${partner.id}; dropped")
            return false
        }
        return session.link === l && l.partnerCanAnswer(interaction)
    }

    /** Speak, as this interaction's answer, a sentence the model writes from [what] in the glasses' language. */
    suspend fun speakTurn(l: Svc15Link, interaction: String, transcript: String, what: String) {
        if (!awaitPartnerWake(
                l,
                interaction
            )
        ) return turns.update(interaction) { it.copy(problem = TurnProblem.Failed("the glasses closed this question")) }
        session.show(l, AssistantPhase.THINKING)
        try {
            val text = brain.phrase(what, language.spoken(l))
            turns.update(interaction) { it.copy(answer = text) }
            deliver(l, interaction, transcript, text)
        } catch (error: Exception) {
            say("Could not answer: ${error.message}")
            turns.update(interaction) { it.copy(problem = TurnProblem.Failed(error.why())) }
        } finally {
            session.show(l, AssistantPhase.LISTENING)
        }
    }

    /** [turn] is the diary's turn for it: the interaction's own, or the app's for a question typed there. */
    suspend fun answer(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        visual: Visual,
        glasses: GlassesToolbox? = null,
        turn: String = interaction,
        audio: ByteArray? = null,
        fallbackTranscript: String = "",
    ) {
        if (!awaitPartnerWake(l, interaction)) return
        val started = System.currentTimeMillis()
        if (turn == interaction) turns.record(TurnRecord(interaction, started, transcript))
        if (audio != null) turns.keepAudio(turn, audio)
        if (interaction in l.partnerTurns) {
            try {
                val words = transcript.ifEmpty { fallbackTranscript }
                wire.preamble(l, interaction, words, words)
                say("3p: sent final transcription for $interaction")
            } catch (error: Exception) {
                l.partnerSession(interaction)?.let(l::end)
                say("Could not finish the 3p question: ${error.message}")
                turns.update(turn) { it.copy(problem = TurnProblem.Failed(error.why())) }
                return
            }
        }
        session.show(l, AssistantPhase.THINKING)
        var problem: TurnProblem = TurnProblem.None
        // During the Live every question comes with the picture: the wearer is showing it.
        val live = if (store.config.value.vision) runSuspendCatching { liveFrame() }.getOrNull()
            ?.let { it.toModelJpeg() } else null
        if (live != null) say("Answering with the Live view's picture")
        val partner = interaction in l.partnerTurns
        val alwaysPhoto = store.config.value.alwaysPhoto
        val visualQuestion = live != null || (store.config.value.vision &&
                (alwaysPhoto || visual.glassesCaptured || visual.glassesWantImage || (!partner && audio == null && transcript.soundsVisual())))
        val image = live ?: if (visualQuestion) photos.photo(l, interaction, visual) else null
        if (image != null) turns.keepPhoto(turn, image)
        fun checkCameraTurn(needsCamera: Boolean = true) {
            check(!needsCamera || store.config.value.vision) { "camera use is disabled" }
            check(session.link === l && interaction !in l.closed && l.partnerCanAnswer(interaction)) { "the glasses closed this question" }
        }

        val capturePhoto: (suspend () -> ByteArray?)? =
            if ((partner || audio != null) && store.config.value.vision && !visualQuestion) {
                {
                    checkCameraTurn()
                    photos.photo(l, interaction, visual).also { captured ->
                        checkCameraTurn()
                        if (captured != null) turns.keepPhoto(turn, captured)
                    }
                }
            } else null
        val cameraForTurn: (suspend (CameraAction) -> Boolean)? = if (partner && !visualQuestion) {
            { action ->
                checkCameraTurn(action != CameraAction.STOP_RECORDING)
                // Once sent, what the glasses did is the result, even if they closed the turn meanwhile.
                cameraAction(action)
            }
        } else null
        // The glasses' OCR of the photo: in the question itself, or in an ev65 just after it when the question or ev74
        // says one is coming. A model without vision has only this.
        val ocr = l.ocrOf(interaction)
        val read = when {
            visual.ocrText.isNotBlank() -> visual.ocrText
            ocr.isCompleted -> ocr.await()
            visual.glassesCaptured && (visual.ocrComing || interaction in l.ocrComing) ->
                withTimeoutOrNull(OCR_WAIT_MS) { ocr.await() }

            else -> null
        }
        val note = listOfNotNull(
            (if (alwaysPhoto && !visual.glassesCaptured && !visual.glassesWantImage) {
                "A photo from the glasses was requested with this question, but it did not arrive; mention that only if the question needs what the wearer sees."
            } else if (l.onFrameKillswitch[interaction] == true) {
                // Otherwise the wearer never learns where the switch is (#180).
                "The wearer seems to ask about what they see, but the photo from the glasses did not arrive. The glasses have a camera killswitch on that may block it: say so briefly, and that it can be turned off in Visor, under Settings, Advanced, Feature flags."
            } else {
                "The wearer seems to ask about what they see, but the photo from the glasses did not arrive; say so briefly."
            }).takeIf { visualQuestion && image == null && read.isNullOrBlank() },
            read?.takeIf { it.isNotBlank() }?.let {
                "The glasses' OCR read this text in what the wearer sees, line by line, with errors: ${
                    it.take(MAX_OCR)
                }"
            },
            "The phone heard this question, wake word and all: its first words may be ${wake.phrase?.let { "\"Hey Meta\" or \"$it\"" } ?: "\"Hey Meta\""} misheard, even as a number. Leave them out."
                .takeIf { l.foreign && audio == null },
        ).joinToString(" ")
        // The phrase server takes the question when the glasses say their own phrase woke them, or when the question
        // starts with the phrase enrolled on them (#100).
        val byPhrase = store.config.value.phraseConfig != null &&
                (l.byPhrase.containsKey(interaction) || wake.customStart?.containsMatchIn(transcript.trim()) == true)
        if (byPhrase && !l.byPhrase.containsKey(interaction)) say("The question starts with \"${wake.phrase}\": it goes to ${store.config.value.phraseBaseUrl}")
        val waiting = scope.launch { wire.holdOn(l, interaction) }
        // With simplified forwarding the VARM goes with the first audio: the keep-alive runs until then.
        val speaking = { if (l.simplified && interaction !in l.partnerTurns) waiting.cancel() }
        val reply = try {
            // The glasses give up after their processing timeout; speech and streaming need the last seconds of it.
            val budget = turns.budgetMs()
            val left = (budget - (System.currentTimeMillis() - started)).coerceAtLeast(MIN_MODEL_MS)
            withTimeout(left) {
                brain.answer(
                    wake.withoutCustomWake(transcript),
                    language.spoken(l),
                    turns.pastOf(turn),
                    image,
                    note,
                    glasses = glasses,
                    canEnd = interaction !in l.partnerTurns,
                    capturePhoto = capturePhoto,
                    cameraAction = cameraForTurn,
                    audio = audio,
                    fallbackQuestion = fallbackTranscript,
                    byPhrase = byPhrase
                )
            }
        } catch (error: Exception) {
            problem = TurnProblem.Failed(error.why() + turns.lanHint(error))
            Reply(turns.fallback(language.spoken(l)))
        }
        val text = reply.text
        val diaryText = text.ifEmpty { reply.actions.asAnswer() }
        val shownQuestion =
            if (audio != null && !reply.heardAudio && fallbackTranscript.isNotBlank()) fallbackTranscript else transcript
        if (audio != null && !reply.heardAudio && problem == TurnProblem.None) say("This model refused audio; answered from the transcript")
        val modelMs = System.currentTimeMillis() - started
        if (problem != TurnProblem.None) say("The model did not answer: ${problem.text}")
        if (interaction in l.closed || (interaction in l.partnerTurns && (session.link !== l || !l.partnerCanAnswer(
                interaction
            )))
        ) {
            waiting.cancel()
            say("The glasses closed this turn before the answer was ready (${modelMs / 1000} s); not sending it")
            // A turn whose every action worked and that has nothing to say lost nothing to the close.
            val done =
                text.isEmpty() && problem == TurnProblem.None && reply.actions.isNotEmpty() && reply.actions.all { it.ok }
            turns.update(turn) {
                it.copy(
                    question = shownQuestion.ifEmpty { it.question },
                    answer = diaryText,
                    problem = if (done) TurnProblem.None else TurnProblem.TooLate,
                    modelMs = modelMs,
                    remembered = reply.remembered,
                    actions = reply.actions
                )
            }
            session.show(l, AssistantPhase.LISTENING)
            return
        }
        turns.update(turn) {
            it.copy(
                question = shownQuestion.ifEmpty { it.question },
                answer = diaryText,
                problem = problem,
                modelMs = modelMs,
                remembered = reply.remembered,
                actions = reply.actions
            )
        }
        if (reply.ends) say("The model ended the conversation: the glasses stop listening after this answer")
        // Every tool did what was asked and that is the answer, such as music that now plays: the turn ends without a word.
        val quiet =
            store.config.value.quietAfterActions && problem == TurnProblem.None && (!l.sessionTurn || interaction in l.partnerTurns) &&
                    reply.actions.isNotEmpty() && reply.actions.all { it.ok } && !ASKS.containsMatchIn(
                text
            )
        try {
            val sentMs = if (quiet) {
                wire.speakOnGlasses(l, interaction, shownQuestion, "", speaking = speaking)
                0L
            } else {
                deliver(
                    l,
                    interaction,
                    shownQuestion,
                    text,
                    listen = !reply.ends,
                    heardAudio = reply.heardAudio,
                    speaking = speaking,
                )
            }
            l.answered.add(interaction)
            l.sessionOf[interaction]?.let { l.answered.add(it) }
            turns.update(turn) { it.copy(sentMs = sentMs) }
        } catch (error: Exception) {
            l.partnerSession(interaction)?.let(l::end)
            say("The answer did not reach the glasses: ${error.message}")
            turns.update(turn) { it.copy(problem = TurnProblem.Failed(error.why())) }
        } finally {
            waiting.cancel()
            session.show(l, AssistantPhase.LISTENING)
        }
    }

    /**
     * Speak [text] as [interaction]'s answer in the voice chosen; with [listen] false the glasses stop listening after
     * it. The milliseconds of audio sent, 0 in the glasses' voice. [speaking] runs as the answer starts to go.
     */
    suspend fun deliver(
        l: Svc15Link,
        interaction: String,
        transcript: String,
        text: String,
        listen: Boolean = true,
        live: Boolean = false,
        heardAudio: Boolean = false,
        speaking: () -> Unit = {},
    ): Long {
        // A typed or handwritten question has no stream id for the phone's voice. The glasses' own voice speaks only their language.
        val written = l.typedOf.containsKey(interaction) || interaction in l.written
        val c = store.config.value
        val partner = interaction in l.partnerTurns
        val answerLocale = if (heardAudio) detectedLocale(text, language.spoken(l)) else language.spoken(l)
        val sameLanguage = answerLocale.language == l.glassesLocale.language
        val ownVoice =
            c.tts == TtsPath.GLASSES && !l.foreign && c.speechLanguage.isEmpty() && sameLanguage
        if ((text.isEmpty() && partner) || (!l.sessionTurn && (written || ownVoice))) {
            wire.speakOnGlasses(l, interaction, transcript, text, listen, speaking)
            return 0
        }
        val packets = synthesise(text, answerLocale)
        // A session turn ends on the VARM; there, and in Live AI, ev60 would end the whole session. A typed one ends on its card.
        val card = if (written && display() && text.isNotEmpty()) oxide.answerCard(text) else null
        wire.stream(
            l,
            interaction,
            transcript,
            text,
            packets,
            complete = written || (!l.sessionTurn && !live && !partner),
            listen = listen,
            card = card,
            speaking = speaking,
        )
        return packets.sumOf { it.durationUs } / 1000
    }

    /** The language [text] is written in when it clearly differs from [fallback], so a multilingual reply speaks in its own tongue. */
    private suspend fun detectedLocale(text: String, fallback: Locale): Locale =
        withContext(defaultDispatcher) {
            if (text.isBlank()) return@withContext fallback
            val scripts = text.codePoints().mapToObj(Character.UnicodeScript::of).toArray()
            when {
                scripts.any { it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA } ->
                    return@withContext if (fallback.language == "ja") fallback else Locale.JAPANESE

                scripts.any { it == Character.UnicodeScript.HANGUL } ->
                    return@withContext if (fallback.language == "ko") fallback else Locale.KOREAN

                scripts.any { it == Character.UnicodeScript.HAN } ->
                    return@withContext if (fallback.language == "zh") fallback else Locale.SIMPLIFIED_CHINESE

                scripts.any { it == Character.UnicodeScript.CYRILLIC } ->
                    if (fallback.language !in setOf(
                            "ru",
                            "uk"
                        )
                    ) return@withContext Locale.forLanguageTag("ru-RU")

                scripts.any { it == Character.UnicodeScript.ARABIC } ->
                    return@withContext if (fallback.language == "ar") fallback else Locale.forLanguageTag(
                        "ar-SA"
                    )

                scripts.any { it == Character.UnicodeScript.HEBREW } ->
                    return@withContext if (fallback.language == "he") fallback else Locale.forLanguageTag(
                        "he-IL"
                    )

                scripts.any { it == Character.UnicodeScript.DEVANAGARI } ->
                    return@withContext if (fallback.language == "hi") fallback else Locale.forLanguageTag(
                        "hi-IN"
                    )

                scripts.any { it == Character.UnicodeScript.THAI } ->
                    return@withContext if (fallback.language == "th") fallback else Locale.forLanguageTag(
                        "th-TH"
                    )

                scripts.any { it == Character.UnicodeScript.GREEK } ->
                    return@withContext if (fallback.language == "el") fallback else Locale.forLanguageTag(
                        "el-GR"
                    )
            }
            if (text.length < 12) return@withContext fallback
            runCatching {
                val detected =
                    context.getSystemService(TextClassificationManager::class.java)?.textClassifier
                        ?.detectLanguage(TextLanguage.Request.Builder(text).build())
                        ?: return@withContext fallback
                if (detected.localeHypothesisCount == 0) return@withContext fallback
                val top = detected.getLocale(0)
                if (detected.getConfidenceScore(top) >= 0.75f) top.toLocale() else fallback
            }.getOrDefault(fallback)
        }

    /** The answer as audio: the cloud voice when chosen, and the phone's engine when it fails, never silence. */
    private suspend fun synthesise(text: String, locale: Locale): List<OpusPacket> {
        val c = store.config.value
        if (c.tts == TtsPath.CLOUD) {
            try {
                val audio = withTimeoutOrNull(CLOUD_SPEECH_WAIT_MS) { speech.speak(c, text) }
                    ?: throw SpeechError("no answer in ${CLOUD_SPEECH_WAIT_MS / 1000} s")
                say("Speech: ${text.length} characters from ${c.ttsModel}")
                return voice.encode(audio)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                say("Speech: the service failed (${error.message}); the phone speaks instead")
            }
        }
        return voice.speak(text, locale)
    }

    companion object {
        private const val WAKE_VERIFICATION_WAIT_MS = 5_000L
        private const val MIN_MODEL_MS = 6_000L

        // Then the phone's engine speaks instead.
        private const val CLOUD_SPEECH_WAIT_MS = 20_000L

        // The glasses' OCR (ev65), when one is coming, follows the question within about 1.2 s.
        private const val OCR_WAIT_MS = 2_500L
        private const val MAX_OCR = 4_000
    }
}
