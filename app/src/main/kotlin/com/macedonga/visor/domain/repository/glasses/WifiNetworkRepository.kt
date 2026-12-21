package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.WifiAnswer

/** The Wi-Fi networks saved on the glasses. */
interface WifiNetworkRepository {
    /** The saved network names, or null without an answer. */
    suspend fun saved(): List<String>?

    /** Save a WPA2 network, or an [open] one, and have the glasses check it. */
    suspend fun save(ssid: String, passphrase: String, open: Boolean): WifiAnswer

    /** Forget a saved network. */
    suspend fun remove(ssid: String): WifiAnswer
}
