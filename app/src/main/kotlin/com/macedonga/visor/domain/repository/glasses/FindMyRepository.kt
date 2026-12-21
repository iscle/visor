package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.GlassesPlace
import com.macedonga.visor.domain.model.glasses.RingPhase
import kotlinx.coroutines.flow.StateFlow

/** Finding the selected pair: where the phone last had it, and a sound from the glasses. */
interface FindMyRepository {
    val place: StateFlow<GlassesPlace?>
    val ring: StateFlow<RingPhase>

    /** Whether the selected pair can play a sound at all; for the others [ring] asks nothing and says so. */
    val soundable: StateFlow<Boolean>

    /** Play a sound on the glasses; glasses with their own internet are asked through Meta when they are out of reach. */
    fun ring()
    fun stop()

    /** A pair forgotten: its place goes too. */
    fun forget(serial: String)
}
