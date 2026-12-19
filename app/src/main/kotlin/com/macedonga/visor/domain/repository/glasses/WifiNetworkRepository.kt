package com.macedonga.visor.domain.repository.glasses

/** The Wi-Fi networks saved on the glasses. */
interface WifiNetworkRepository {
    /** The saved network names, or null without an answer. */
    suspend fun saved(): List<String>?

    /** Save a WPA2 network, or an [open] one, and have the glasses check it. Its status; null without an answer. */
    suspend fun save(ssid: String, passphrase: String, open: Boolean): Int?

    /** Forget a saved network. Its status; null without an answer. */
    suspend fun remove(ssid: String): Int?
}
