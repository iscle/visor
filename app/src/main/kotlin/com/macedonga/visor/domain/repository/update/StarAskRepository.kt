package com.macedonga.visor.domain.repository.update

import kotlinx.coroutines.flow.StateFlow

/** When to ask for a star. */
interface StarAskRepository {
    val due: StateFlow<Boolean>

    /** Home was opened with a pair set up: see whether the ask is due. */
    fun opened()
    fun later()
    fun never()
}
