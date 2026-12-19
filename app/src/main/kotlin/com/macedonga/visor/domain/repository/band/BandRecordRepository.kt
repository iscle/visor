package com.macedonga.visor.domain.repository.band

import com.macedonga.visor.domain.model.band.BandRecord
import kotlinx.coroutines.flow.StateFlow

/** The bands set up on this phone. */
interface BandRecordRepository {
    val all: StateFlow<List<BandRecord>>
    fun forGlasses(serial: String?): BandRecord?
}
