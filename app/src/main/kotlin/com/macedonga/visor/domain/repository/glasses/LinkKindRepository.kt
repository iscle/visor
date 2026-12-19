package com.macedonga.visor.domain.repository.glasses

import kotlinx.coroutines.flow.StateFlow

/** Whether the session runs over LE. */
interface LinkKindRepository {
    val overLe: StateFlow<Boolean>
    fun set(le: Boolean)
}
