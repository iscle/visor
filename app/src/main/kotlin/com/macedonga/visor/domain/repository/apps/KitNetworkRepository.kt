package com.macedonga.visor.domain.repository.apps

/** Where apps on the network reach the VDK. */
interface KitNetworkRepository {
    /** Where clients reach the door: this phone's own address, or its Wi-Fi address with [lan]. */
    fun address(lan: Boolean): String
}
