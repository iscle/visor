package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.GlassesState
import kotlinx.coroutines.flow.StateFlow

/** The glasses' session. */
interface GlassesRepository {
    val state: StateFlow<GlassesState>

    /** The serial of the pair Visor is for: the one connected, or chosen last. What Visor keeps per pair follows it. */
    val pairSerial: StateFlow<String?>

    /** True from [start] until [stop] has let go of the socket. */
    val running: StateFlow<Boolean>

    /** Ask svc28 again on the session's own status channel: the glasses answer with a fresh full snapshot. */
    fun refreshDeviceState()
}
