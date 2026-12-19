package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.ScreencastFrame
import com.macedonga.visor.domain.model.media.ScreencastState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** The glasses' display on the phone. */
interface ScreencastRepository {
    val state: StateFlow<ScreencastState>
    val frames: SharedFlow<ScreencastFrame>

    /** Switch the glasses' screencast on and wait for their answer; the state says how it went. */
    fun start()

    /** Stop the screencast on the glasses and forget the state. */
    fun stop()
}
