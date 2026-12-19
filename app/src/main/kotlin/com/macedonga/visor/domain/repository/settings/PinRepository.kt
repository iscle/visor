package com.macedonga.visor.domain.repository.settings

import kotlinx.coroutines.flow.StateFlow

/** The settings pinned to the top. */
interface PinRepository {
    val ids: StateFlow<List<String>>
    fun has(id: String): Boolean
    fun toggle(id: String)
    fun move(from: Int, to: Int)
}
