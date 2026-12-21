package com.macedonga.visor.domain.usecase

import com.macedonga.visor.domain.model.assistant.WakeWordResult
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.assistant.WakePhraseRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import javax.inject.Inject

/**
 * A custom wake word enrolled on the glasses, which belongs to the pair it was enrolled on: its session, opened and
 * closed on that pair only, its takes sent to that pair only, and the phrase kept for it.
 */
class WakeWordEnrolment @Inject constructor(
    private val assistant: AssistantRepository,
    private val connection: GlassesRepository,
    private val phrases: WakePhraseRepository,
) {
    /** An enrolment open on [pair]: only those glasses can close it. */
    data class Session(val pair: String?, val id: String)

    /** The phrase enrolled from here on [pair], if any. */
    fun enrolledOn(pair: String? = connection.pairSerial.value): String? = phrases.enrolled(pair)?.ifBlank { null }

    /** Opens an enrolment of [phrase] on the current pair; null when the glasses did not. */
    suspend fun begin(phrase: String): Session? {
        val pair = connection.pairSerial.value
        return assistant.wakeWord.begin(phrase)?.let { Session(pair, it) }?.also { phrases.mark(pair, it.id, open = true) }
    }

    /** The sessions still open on the current pair (the app killed, a reinstall) but [kept]: they keep the glasses from waking on "Hey Meta". */
    fun leftOpen(kept: Session?): List<Session> {
        val pair = connection.pairSerial.value
        return phrases.openSessions(pair).map { Session(pair, it) } - setOfNotNull(kept)
    }

    /** Closes [session], if its pair is the current one; one that did not close stays listed. */
    suspend fun close(session: Session) {
        if (session.pair == connection.pairSerial.value && assistant.wakeWord.end(session.id)) phrases.mark(session.pair, session.id, open = false)
    }

    /** Sends the takes of [phrase] to [pair], when it is still the current one; null otherwise or when nothing came back. */
    suspend fun enroll(pair: String?, phrase: String, clips: List<ByteArray>): WakeWordResult? =
        if (pair == connection.pairSerial.value) assistant.wakeWord.enroll(phrase, clips) else null

    /** Keeps [name] as [pair]'s phrase; true when that pair is the current one, which now answers to it. */
    fun keep(pair: String? = connection.pairSerial.value, name: String): Boolean {
        phrases.keep(pair, name)
        if (pair != connection.pairSerial.value) return false
        assistant.customWakePhrase = name
        return true
    }
}
