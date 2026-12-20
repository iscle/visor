package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.LiveAiPhase
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow

/** The assistant that answers on the glasses, and its questions from the phone. */
interface AssistantRepository {
    /** Every turn, kept by day, with the photos the answers were given. */
    val diary: DiaryRepository
    val phase: StateFlow<AssistantPhase>

    /** The wearer's own wake phrase, enrolled on the glasses: the phone hears it and leaves it out like "Hey Meta". */
    var customWakePhrase: String?

    /** The glasses' custom wake word enrolment, over this session. */
    val wakeWord: WakeWordRepository

    /** How fast the glasses were heard to speak, in characters a second. */
    var speechPace: Float

    /** Live AI, while the glasses run a session with this phone as its server. */
    val liveAiPhase: StateFlow<LiveAiPhase>

    /** Ask the model from the phone, without the glasses or the diary. */
    suspend fun ask(question: String): String

    /**
     * A question typed or dictated in the app, answered there as text. It continues [conversation] if given, else
     * the open one. The id of its turn.
     */
    fun askFromPhone(question: String, conversation: String? = null): String

    /** A question typed in the app, asked on a Display through its svc28 text query; null when it cannot be. Its turn's id. */
    fun askOnDisplay(question: String, conversation: String? = null): String?

    /** [id]'s question again, with the model and settings as they are now; the new answer replaces the old one. */
    fun askAgain(id: String)

    /** The conversation a question asked now from the app would continue, or null when it would start a new one. */
    fun openConversation(): String?

    /** [date]'s lines, written again if the day has exchanges they do not cover yet and its last conversation has closed. */
    fun writeLines(date: LocalDate)
}
