package com.macedonga.visor.data.assistant

import android.content.Context
import android.content.SharedPreferences
import com.macedonga.visor.data.pairs.pairPrefs
import com.macedonga.visor.domain.repository.assistant.WakePhraseRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Enrolled on the glasses: each pair has its own phrase. */
@Singleton
class WakePhrases @Inject constructor(@ApplicationContext private val context: Context) : WakePhraseRepository {
    override fun enrolled(pair: String?): String? = prefs(pair).getString(ENROLLED, null)

    override fun keep(pair: String?, phrase: String) {
        prefs(pair).edit().putString(ENROLLED, phrase).apply()
    }

    override fun openSessions(pair: String?): Set<String> = prefs(pair).getStringSet(OPEN, null).orEmpty()

    override fun mark(pair: String?, session: String, open: Boolean) {
        synchronized(this) {
            val ids = openSessions(pair)
            prefs(pair).edit().putStringSet(OPEN, if (open) ids + session else ids - session).apply()
        }
    }

    private fun prefs(pair: String?): SharedPreferences = pairPrefs(context, PREFS, pair)

    private companion object {
        const val PREFS = "wake_word"
        const val ENROLLED = "enrolled"
        const val OPEN = "open_sessions"
    }
}
