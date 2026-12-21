package com.macedonga.visor.data.media

import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.Transfer

/** Each in-flight capture's import as a fraction that never goes back, by handle; null before it moves. Not thread-safe. */
class ImportProgress {
    // Per capture in flight: its best fraction so far, and the assets seen on the wire (gone from the transfers, one has arrived).
    private val best = HashMap<String, Float>()
    private val seen = HashMap<String, MutableSet<String>>()

    fun of(flying: Set<String>, transfers: List<Transfer>, list: List<Capture>): Map<String, Float?> {
        best.keys.retainAll(flying)
        seen.keys.retainAll(flying)
        val byHandle = list.associateBy { it.handle }
        return flying.associateWith { handle ->
            val capture = byHandle[handle] ?: return@associateWith null
            val total = capture.wanted.sumOf { it.size }.coerceAtLeast(1)
            val ids = capture.wanted.map { it.id }.toSet()
            val moving = transfers.filter { it.uuid in ids }
            val mine =
                seen.getOrPut(handle) { HashSet() }.apply { addAll(moving.map { it.uuid }) }
            if (mine.isEmpty()) return@associateWith null
            val done =
                capture.wanted.filter { a -> a.id in mine && moving.none { it.uuid == a.id } }
                    .sumOf { it.size }
            val fraction =
                ((done + moving.sumOf { it.received }).toFloat() / total).coerceIn(0f, 1f)
            maxOf(fraction, best[handle] ?: 0f).also { best[handle] = it }
        }
    }
}
