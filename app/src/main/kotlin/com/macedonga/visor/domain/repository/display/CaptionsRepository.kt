package com.macedonga.visor.domain.repository.display

import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.model.display.CaptionsState
import kotlinx.coroutines.flow.StateFlow

/** Live captions on the glasses' display. */
interface CaptionsRepository {
    val state: StateFlow<CaptionsState>

    /** Start [mode] for a wearer speaking [self] with others speaking [other], codes such as "en"; the same for captions. */
    fun start(mode: CaptionsMode, self: String, other: String)
    fun stop()
}
