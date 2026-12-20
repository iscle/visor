package com.macedonga.visor.domain.repository.band

import com.macedonga.visor.domain.model.band.KnownBand
import kotlinx.coroutines.flow.StateFlow

/** The bands set up on this phone. */
interface BandRecordRepository {
    val known: StateFlow<List<KnownBand>>
}
