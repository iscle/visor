package com.macedonga.visor.data.update

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.update.StarAskRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** Asks for a star on GitHub a day after Visor was first used; Later asks again a week later. */
@Singleton
class DefaultStarAskRepository @Inject constructor(stores: Stores) : StarAskRepository {
    private val saved = stores.part(Shelf.SETTINGS, "star", Asked())
    private val _due = MutableStateFlow(false)
    override val due: StateFlow<Boolean> = _due.asStateFlow()

    override fun opened() {
        val now = System.currentTimeMillis()
        if (saved.value.first == null) saved.update { it.copy(first = now) }
        val asked = saved.value
        _due.value = !asked.never && now - (asked.first ?: now) >= DAY_MS && now >= asked.next
    }

    override fun later() {
        saved.update { it.copy(next = System.currentTimeMillis() + LATER_MS) }
        _due.value = false
    }

    override fun never() {
        saved.update { it.copy(never = true) }
        _due.value = false
    }

    /** [first] is when Visor was first opened, [next] when to ask again. */
    @Serializable
    private data class Asked(val first: Long? = null, val next: Long = 0, val never: Boolean = false)

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val LATER_MS = 7 * DAY_MS
    }
}
