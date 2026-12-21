package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.Audience
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.plain
import com.macedonga.visor.data.assistant.why
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.TurnSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Questions asked in the app: answered there, or typed onto the Display and answered as its turn. */
internal class PhoneQuestions(
    private val connection: DefaultGlassesRepository,
    private val diary: DefaultDiaryRepository,
    private val brain: ModelConversation,
    private val session: Svc15Session,
    private val turns: TurnBook,
    private val language: AssistantLanguage,
    private val oxide: Svc15Codec,
    /** Live AI's note to the model. */
    private val liveNote: () -> String,
    /** The connected glasses have a display. */
    private val display: () -> Boolean,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    /** A question typed in the app and sent to the Display: started on its 1023, taken by whoever completes [asked] first. */
    private class Typed(val id: String, val text: String) {
        val started = CompletableDeferred<Unit>()
        val asked = CompletableDeferred<Unit>()
    }

    @Volatile
    private var typed: Typed? = null

    fun askFromPhone(question: String, conversation: String?): String {
        val id = UUID.randomUUID().toString()
        turns.record(
            TurnRecord(
                id,
                System.currentTimeMillis(),
                question.trim(),
                source = TurnSource.PHONE,
                conversation = conversation.orEmpty()
            )
        )
        scope.launch { answerHere(id) }
        return id
    }

    fun askOnDisplay(question: String, conversation: String?): String? {
        val text = question.trim()
        val l = session.link
        if (text.plain().isEmpty() || !display() || l == null || l.m0 == null || l.s0 == null || typed != null) return null
        val id = UUID.randomUUID().toString()
        turns.record(
            TurnRecord(
                id,
                System.currentTimeMillis(),
                text,
                source = TurnSource.PHONE,
                conversation = conversation.orEmpty()
            )
        )
        val t = Typed(id, text)
        typed = t
        connection.submit {
            if (!t.asked.isCompleted) it.sendOnService(
                SVC_STATUS,
                SnApp.MT_SNINTENT,
                oxide.textQueryIntent(text)
            )
        }
        say("Asked the Display \"$text\"")
        scope.launch {
            val started = withTimeoutOrNull(TYPED_WAIT_MS) { t.started.await() } != null
            if (started) withTimeoutOrNull(TYPED_WAIT_MS) { t.asked.await() }
            // Taken by the glasses' words meanwhile, or now by the app.
            if (!t.asked.complete(Unit)) return@launch
            session.link?.typedOf?.values?.removeAll { it == id }
            if (typed === t) typed = null
            say(if (started) "The Display started the typed question but did not ask it; answering in the app" else "The Display did not take the typed question; answering in the app")
            answerHere(id)
        }
        return id
    }

    /** 55 isTranscriptionRequest on [l]'s 1023 [interaction]: the question typed in the app, if one waits, has started. */
    fun typedStarted(l: Svc15Link, interaction: String) {
        typed?.let { t ->
            l.typedOf[interaction] = t.id
            t.started.complete(Unit)
        }
    }

    /** The app's turn when [interaction] is the question typed there, now claimed; null once the app answered it. */
    fun claimTyped(l: Svc15Link, interaction: String, words: String): String? {
        val t = typed
        val id = l.typedOf[interaction] ?: t?.takeIf { it.text.plain() == words.plain() }?.id
        ?: return null
        if (t != null && t.id == id) {
            typed = null
            t.started.complete(Unit)
            if (!t.asked.complete(Unit)) return null
        }
        l.typedOf[interaction] = id
        return id
    }

    fun askAgain(id: String) {
        if (diary.turn(id) == null) return
        diary.update(id) {
            it.copy(
                answer = "",
                problem = TurnProblem.None,
                remembered = emptyList(),
                actions = emptyList(),
                modelMs = 0
            )
        }
        scope.launch { answerHere(id) }
    }

    fun openConversation(): String? =
        diary.openConversation(System.currentTimeMillis(), turns.windowMs())

    private suspend fun answerHere(id: String) {
        val turn = diary.turn(id) ?: return
        val started = System.currentTimeMillis()
        val image = turn.image.takeIf { it.isNotEmpty() }
            ?.let { runCatching { File(it).readBytes() }.getOrNull() }
        val audio = turn.audio.takeIf { it.isNotEmpty() }
            ?.let { runCatching { File(it).readBytes() }.getOrNull() }
        val phone = turn.source == TurnSource.PHONE
        try {
            val reply = withTimeout(PHONE_BUDGET_MS) {
                brain.answer(
                    turn.question,
                    if (phone) language.appLocale() else language.locale,
                    turns.pastOf(id),
                    image,
                    if (turn.source == TurnSource.LIVE_AI) liveNote() else "",
                    if (phone) Audience.PHONE else Audience.GLASSES,
                    audio = audio,
                )
            }
            diary.update(id) {
                it.copy(
                    answer = reply.text,
                    problem = TurnProblem.None,
                    remembered = reply.remembered,
                    actions = reply.actions,
                    modelMs = System.currentTimeMillis() - started
                )
            }
        } catch (error: Exception) {
            val why =
                if (error is TimeoutCancellationException) "no answer in ${PHONE_BUDGET_MS / 1000} s" else error.why() + turns.lanHint(
                    error
                )
            say("The model did not answer in the app: $why")
            diary.update(id) {
                it.copy(
                    problem = TurnProblem.Failed(why),
                    modelMs = System.currentTimeMillis() - started
                )
            }
        }
    }

    companion object {
        // How long a question typed in the app waits for the Display to start it, then to ask it.
        private const val TYPED_WAIT_MS = 5_000L
        private const val PHONE_BUDGET_MS = 60_000L
    }
}
