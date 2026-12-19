package com.macedonga.visor.domain.repository.settings

import kotlinx.coroutines.flow.StateFlow

/** Whether notifications reach the glasses. */
interface NotifyChoiceRepository {
    val enabled: StateFlow<Boolean>
    fun set(on: Boolean)
}
