package com.macedonga.visor.data.storage

import com.macedonga.visor.domain.util.LooseMap
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer

/** A part in which each pair has its own [T], by serial. What was kept before any pair was known goes to the first one to come. */
class PerPair<T : Any>(stores: Stores, name: String, private val default: T, type: KSerializer<T>) {
    private val part = stores.part(Shelf.PAIRS, name, emptyMap(), LooseMap(String.serializer(), type))

    operator fun get(serial: String?): T {
        if (serial != null && NO_PAIR in part.value) part.update { claimed(it, serial) }
        return part.value[serial ?: NO_PAIR] ?: default
    }

    fun update(serial: String?, change: (T) -> T) = part.update { before ->
        val all = if (serial == null) before else claimed(before, serial)
        val key = serial ?: NO_PAIR
        all + (key to change(all[key] ?: default))
    }

    // A pair that has its own already keeps it.
    private fun claimed(all: Map<String, T>, serial: String): Map<String, T> {
        val early = all[NO_PAIR] ?: return all
        return mapOf(serial to early) + (all - NO_PAIR)
    }

    private companion object {
        const val NO_PAIR = ""
    }
}
