package com.macedonga.visor.domain.repository.display

import com.macedonga.visor.domain.model.display.PackWork
import com.macedonga.visor.domain.model.settings.PackOffer
import kotlinx.coroutines.flow.StateFlow

/** The speech packs captions need on the glasses. */
interface CaptionPackRepository {
    val installed: StateFlow<Set<String>>
    val offers: StateFlow<Map<String, PackOffer>>
    val work: StateFlow<PackWork>

    /** Ask Meta about [feature]'s pack, for its size. */
    fun look(feature: String)
    fun install(feature: String)
    fun cancel()
}
