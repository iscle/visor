package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.domain.model.settings.ConfigWrite
import kotlinx.coroutines.flow.Flow

/** Whether web apps' tools reach the assistant. */
interface WebAppToolRepository {
    /** True when both flags are on, false when not, null before the glasses' configuration was read. */
    val on: Flow<Boolean?>

    /** Turns both on or off. Reads the configuration first if needed. */
    suspend fun set(on: Boolean): ConfigWrite
}
