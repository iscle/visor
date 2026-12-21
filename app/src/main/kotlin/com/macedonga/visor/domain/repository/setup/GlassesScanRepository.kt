package com.macedonga.visor.domain.repository.setup

import com.macedonga.visor.domain.model.setup.NearbyPair
import kotlinx.coroutines.flow.Flow

/** Glasses in reach of the phone's Bluetooth. */
interface GlassesScanRepository {
    val enabled: Boolean

    /** What is heard nearby, refreshed while collected; a pair not heard for a while drops out. */
    fun scan(): Flow<List<NearbyPair>>

    /**
     * Glasses this phone is already bonded with, by their name: they may not advertise at all. Safe on the main
     * thread: Android keeps the list, and reading it does no I/O.
     */
    fun bonded(): List<NearbyPair>

    /**
     * Bonds [address] over LE; returns the identity address the bond is kept under. Polled: the bond broadcast names
     * only that address. With [newLink], it returns once the LE link the bond went over has closed.
     */
    suspend fun bond(address: String, newLink: Boolean = false): String

    /** Stops a bond still under way with [address]. */
    fun cancelBond(address: String): Boolean
}
