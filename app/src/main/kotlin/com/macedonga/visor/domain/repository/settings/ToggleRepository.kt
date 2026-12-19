package com.macedonga.visor.domain.repository.settings

import com.macedonga.visor.domain.model.settings.VisorToggle
import kotlinx.coroutines.flow.StateFlow

/** Visor's own switches, as pins show them. */
interface ToggleRepository {
    val all: List<VisorToggle>

    /** The switches the chosen provider or camera setting has no use for. */
    val unoffered: StateFlow<Set<String>>
    fun byId(id: String): VisorToggle?
}
