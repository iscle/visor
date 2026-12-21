package com.macedonga.visor.domain.repository.glasses

import kotlinx.coroutines.flow.StateFlow

/** The LE link that says the glasses are here. */
interface LePresenceRepository {
    val connected: StateFlow<Boolean>
}
