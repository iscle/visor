package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.storage.PerPair
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.assistant.WakePhraseRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable

/** Enrolled on the glasses: each pair has its own phrase. */
@Singleton
class WakePhrases @Inject constructor(stores: Stores) : WakePhraseRepository {
    private val saved = PerPair(stores, "wake_word", WakeWord(), WakeWord.serializer())

    override fun enrolled(pair: String?): String? = saved[pair].enrolled

    override fun keep(pair: String?, phrase: String) = saved.update(pair) { it.copy(enrolled = phrase) }

    override fun openSessions(pair: String?): Set<String> = saved[pair].open

    override fun mark(pair: String?, session: String, open: Boolean) =
        saved.update(pair) { it.copy(open = if (open) it.open + session else it.open - session) }

    /** [open] are the enrolment sessions not yet closed on the glasses. */
    @Serializable
    private data class WakeWord(val enrolled: String? = null, val open: Set<String> = emptySet())
}
