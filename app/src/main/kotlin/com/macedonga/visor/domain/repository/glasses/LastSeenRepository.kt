package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.PairSeen
import kotlinx.coroutines.flow.StateFlow

/** Each pair as it was last seen. */
interface LastSeenRepository {
    /** Every pair heard from, by serial. */
    val seen: StateFlow<Map<String, PairSeen>>
    val battery: StateFlow<LastBattery?>
    val posture: StateFlow<LastPosture>

    /** The selected pair's model, connected or not; null until it has once said. */
    val product: StateFlow<Int?>

    /** Call [serial] [name]: the glasses take it at once when they are here, else when they are next connected. */
    fun rename(serial: String, name: String)

    /** A pair forgotten: what it last said goes too. */
    fun forget(serial: String)
}
