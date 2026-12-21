package com.macedonga.visor.domain.repository.settings

import com.macedonga.visor.domain.model.settings.FlagNote
import com.macedonga.visor.domain.model.settings.ConfigState
import com.macedonga.visor.domain.model.settings.McValue
import kotlinx.coroutines.flow.StateFlow

/** The glasses' configuration flags. */
interface GlassesConfigRepository {
    val state: StateFlow<ConfigState>

    /** What each known param does, from the notes shipped with the app; empty when they do not read. */
    suspend fun notes(): Map<String, FlagNote>

    /** Ask the glasses for a bug report and read their configuration out of it; [asked] by the wearer, a full report will do. */
    fun read(asked: Boolean = false)

    /** Write [changes] (param name to value) over the glasses' current values. */
    fun apply(changes: Map<String, McValue>)

    /** The zip [apply] would send for [changes], for checking it by hand. */
    fun preview(changes: Map<String, McValue>): Pair<String, ByteArray>

    /** Put back the values from before Visor's first write. */
    fun restore()
}
