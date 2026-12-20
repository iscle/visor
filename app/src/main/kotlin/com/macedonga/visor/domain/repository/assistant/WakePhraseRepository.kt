package com.macedonga.visor.domain.repository.assistant

import kotlinx.coroutines.flow.StateFlow

/** The wake word enrolled on each pair, and enrolments left open on it. */
interface WakePhraseRepository {
    /** The phrase last enrolled from here on [pair]. */
    fun enrolled(pair: String?): String?

    /** Counts the phrases kept: each screen that shows one reads it again. */
    val kept: StateFlow<Int>
    fun keep(pair: String?, phrase: String)

    /** The enrolment sessions started on [pair] and not known closed. */
    fun openSessions(pair: String?): Set<String>
    fun mark(pair: String?, session: String, open: Boolean)
}
