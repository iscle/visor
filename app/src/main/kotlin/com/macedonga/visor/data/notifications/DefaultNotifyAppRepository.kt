package com.macedonga.visor.data.notifications

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * Which apps' notifications reach the glasses: every app does unless it is muted here, so a new app is heard from
 * the start. Remembers when each app last posted something the glasses would take, to list the busy ones first.
 */
@Singleton
class DefaultNotifyAppRepository @Inject constructor(stores: Stores) : NotifyAppRepository {
    private val saved = stores.part(Shelf.SETTINGS, "notify_apps", Apps())
    override val muted: StateFlow<Set<String>> = saved.field { it.muted }
    override val seen: StateFlow<Map<String, Long>> = saved.field { it.seen }

    override fun set(pkg: String, on: Boolean) = setAll(listOf(pkg), on)

    override fun setAll(pkgs: Collection<String>, on: Boolean) =
        saved.update { it.copy(muted = if (on) it.muted - pkgs.toSet() else it.muted + pkgs) }

    fun restore(muted: Set<String>) = saved.update { it.copy(muted = muted) }

    /** [pkg] posted something the glasses would take; written at most once a minute per app. */
    fun saw(pkg: String) {
        val now = System.currentTimeMillis()
        if (now - (saved.value.seen[pkg] ?: 0L) < MINUTE) return
        saved.update { it.copy(seen = it.seen + (pkg to now)) }
    }

    /** Packages, and when each was last [seen]. */
    @Serializable
    private data class Apps(
        val muted: Set<String> = emptySet(),
        val seen: Map<String, Long> = emptyMap()
    )

    private companion object {
        const val MINUTE = 60_000L
    }
}
