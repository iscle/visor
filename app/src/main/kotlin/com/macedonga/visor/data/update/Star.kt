package com.macedonga.visor.data.update

import android.content.Context
import com.macedonga.visor.domain.repository.update.StarAskRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Asks for a star on GitHub a day after Visor was first used; Later asks again a week later. */
@Singleton
class StarAsk @Inject constructor(@ApplicationContext context: Context) : StarAskRepository {
    private val prefs = context.getSharedPreferences("star", Context.MODE_PRIVATE)
    private val _due = MutableStateFlow(false)
    override val due: StateFlow<Boolean> = _due.asStateFlow()

    override fun opened() {
        val now = System.currentTimeMillis()
        if (!prefs.contains(KEY_FIRST)) prefs.edit().putLong(KEY_FIRST, now).apply()
        _due.value = !prefs.getBoolean(KEY_NEVER, false) && now - prefs.getLong(KEY_FIRST, now) >= DAY_MS &&
            now >= prefs.getLong(KEY_NEXT, 0)
    }

    override fun later() {
        prefs.edit().putLong(KEY_NEXT, System.currentTimeMillis() + LATER_MS).apply()
        _due.value = false
    }

    override fun never() {
        prefs.edit().putBoolean(KEY_NEVER, true).apply()
        _due.value = false
    }

    private companion object {
        const val KEY_FIRST = "first"
        const val KEY_NEXT = "next"
        const val KEY_NEVER = "never"
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val LATER_MS = 7 * DAY_MS
    }
}
