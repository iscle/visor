package com.macedonga.visor.domain.repository.display

import com.macedonga.visor.domain.model.display.CaptionsChoice
import kotlinx.coroutines.flow.StateFlow

/** The languages captions were last started with. */
interface CaptionsChoiceRepository {
    val choice: StateFlow<CaptionsChoice>
    fun choose(choice: CaptionsChoice)
}
