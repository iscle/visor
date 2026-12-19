package com.macedonga.visor.domain.repository.assistant

/** The wake word enrolled on each pair, and enrolments left open on it. */
interface WakePhraseRepository {
    /** The phrase last enrolled from here on [pair]. */
    fun enrolled(pair: String?): String?
    fun keep(pair: String?, phrase: String)

    /** The enrolment sessions started on [pair] and not known closed. */
    fun openSessions(pair: String?): Set<String>
    fun mark(pair: String?, session: String, open: Boolean)
}
