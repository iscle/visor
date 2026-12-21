package com.macedonga.visor.domain.repository.apps

import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.model.settings.ConfigWrite
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The web apps allowed to scan for Bluetooth devices. */
interface WebAppBluetoothRepository {
    /** The origins allowed to scan, such as `https://example.com`. */
    val allowed: StateFlow<Set<String>>

    /** What the glasses' configuration is busy with: reading it takes a bug report, the first time. */
    val configBusy: Flow<ConfigBusy?>

    /**
     * Allows or stops [url]'s origin, and writes the list to the glasses: their configuration is read first when Visor
     * has none, which takes a bug report.
     */
    suspend fun allow(url: String, on: Boolean): ConfigWrite
}
