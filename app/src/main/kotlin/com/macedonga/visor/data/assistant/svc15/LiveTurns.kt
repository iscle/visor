package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.LiveModelSession
import com.macedonga.visor.data.assistant.LiveProtocol
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.Reply
import com.macedonga.visor.data.assistant.liveProtocol
import com.macedonga.visor.data.assistant.toModelJpeg
import com.macedonga.visor.data.assistant.why
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.TurnSource
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient

/** Live AI's turns: each answered with the camera's picture now, or the whole session given to a live model. */
internal class LiveTurns(
    private val store: DefaultAssistantConfigRepository,
    private val brain: ModelConversation,
    private val answering: Answering,
    private val turns: TurnBook,
    private val language: AssistantLanguage,
    /** The Live view's picture now, when one runs. */
    private val liveFrame: suspend () -> ByteArray?,
    /** The wearer asked the glasses for detailed Live AI answers (detailed_responses_live_ai_enabled). */
    private val liveAiDetailed: () -> Boolean,
    /** The live models' WebSocket client. */
    private val liveSocket: () -> OkHttpClient,
    /** A player for a live model's speech, one per session. */
    private val playout: () -> LiveAudioPlayout,
    /** Live AI's session now, or its interaction before the session has an id. */
    private val liveSession: () -> String,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    /** One Live AI turn: the camera's picture now, the model, and the answer spoken as [sub]. */
    suspend fun answer(
        l: Svc15Link,
        sub: String,
        question: String,
        audio: ByteArray? = null
    ) {
        val started = System.currentTimeMillis()
        val session = liveSession()
        val initialQuestion = if (audio != null) "" else question
        turns.record(
            TurnRecord(
                sub,
                started,
                initialQuestion,
                source = TurnSource.LIVE_AI,
                session = session,
                conversation = "live-$session"
            )
        )
        if (audio != null) turns.keepAudio(sub, audio)
        val image = runSuspendCatching { liveFrame() }.getOrNull()?.let { it.toModelJpeg() }
        if (image != null) turns.keepPhoto(sub, image)
        var problem: TurnProblem = TurnProblem.None
        val reply = try {
            brain.answer(
                initialQuestion,
                language.spoken(l),
                turns.pastOf(sub),
                image,
                note(),
                audio = audio,
                fallbackQuestion = question
            )
        } catch (error: Exception) {
            problem = TurnProblem.Failed(error.why() + turns.lanHint(error))
            Reply(turns.fallback(language.spoken(l)))
        }
        val text = reply.text
        val shownQuestion = if (audio != null && !reply.heardAudio) question else initialQuestion
        turns.update(sub) {
            it.copy(
                question = shownQuestion.ifEmpty { it.question },
                answer = text,
                problem = problem,
                modelMs = System.currentTimeMillis() - started,
                remembered = reply.remembered,
                actions = reply.actions
            )
        }
        try {
            answering.deliver(l, sub, shownQuestion, text, live = true, heardAudio = reply.heardAudio)
        } catch (error: Exception) {
            say("Live AI: the answer did not reach the glasses: ${error.message}")
            turns.update(sub) { it.copy(problem = TurnProblem.Failed(error.why())) }
        }
    }

    suspend fun openSession(
        locale: Locale,
        onFailed: () -> Unit
    ): LiveModelSession? {
        val c = store.config.value
        val provider = c.liveProvider ?: return null
        if (!c.hasLiveModel) return null
        val protocol = provider.liveProtocol(c.effectiveLiveModel)
        val frameGrabber: suspend () -> ByteArray? =
            { runSuspendCatching { liveFrame() }.getOrNull()?.let(ByteArray::toModelJpeg) }
        val hasCamera = c.vision && provider != Provider.GROK
        val capturePhoto = if (hasCamera && protocol != LiveProtocol.GEMINI) frameGrabber else null
        val note = when {
            provider == Provider.GROK && c.vision ->
                LIVE_AI_BRIEF.trim() + " This voice model cannot see the camera view; if the wearer asks about what they see, say so briefly."

            !c.vision ->
                "This is Live AI: a continuous spoken conversation. Camera use is turned off." +
                        if (liveAiDetailed()) LIVE_AI_DETAILED else LIVE_AI_BRIEF

            else -> note()
        }
        val toolset =
            brain.liveTools(locale, note, hasCamera = hasCamera, capturePhoto = capturePhoto)
        val session = LiveModelSession(
            scope,
            c,
            locale,
            toolset,
            playout(),
            frameGrabber,
            onSessionFailed = { onFailed() },
            httpClient = liveSocket(),
        )
        // Nothing holds a session whose start failed or was cancelled, so it must close here or Gemini keeps resuming it.
        try {
            session.start()
        } catch (e: Throwable) {
            session.close()
            throw e
        }
        return session
    }

    fun note(): String =
        LIVE_AI_NOTE + if (liveAiDetailed()) LIVE_AI_DETAILED else LIVE_AI_BRIEF

    companion object {
        private const val LIVE_AI_NOTE =
            "This is Live AI: a continuous conversation while the wearer shows you what they see. The image is the camera's " +
                    "view right now."

        private const val LIVE_AI_BRIEF =
            " Answer briefly and naturally; speak only about what matters to the question."

        private const val LIVE_AI_DETAILED =
            " The wearer asked for detailed answers: explain fully, with the details you can see, still in speech."
    }
}
