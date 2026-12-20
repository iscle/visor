package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.GlassesTarget
import kotlinx.coroutines.flow.StateFlow

/** Starts and stops what holds the glasses' session while no screen is open. */
interface ConnectionControl {
    /** The person disconnected: Home does not connect again until a start or reconnect. */
    val stoppedByUser: StateFlow<Boolean>

    /** Connect to [target], or to the pair chosen last. */
    fun start(target: GlassesTarget? = null)

    /** Start, or try the glasses again now. */
    fun reconnect()

    /** Start, or restart the session so newly restored keys take effect. */
    fun reload(target: GlassesTarget? = null)

    /** Let go of the glasses for now. */
    fun stop()

    /** Waits until nothing that was stopped still holds the glasses. The session ends before their LE link does. */
    suspend fun awaitReleased()

    /** The person's own disconnect: [stop], and stay stopped. */
    fun disconnect()

    /** With Visor in front: let the running session hear in the background too. */
    fun hearInBackground()
}
