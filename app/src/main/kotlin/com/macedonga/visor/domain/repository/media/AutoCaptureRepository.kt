package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.AutoCaptureMode
import com.macedonga.visor.domain.model.media.AutoCaptureState
import kotlinx.coroutines.flow.StateFlow

/** The glasses' autocapture sessions, started and stopped from the phone as Meta's app does. */
interface AutoCaptureRepository {
    val state: StateFlow<AutoCaptureState>

    fun start(mode: AutoCaptureMode)
    fun stop()
    fun pause(paused: Boolean)
}
