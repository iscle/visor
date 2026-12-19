package com.macedonga.visor.domain.repository.band

import com.macedonga.visor.domain.model.band.BandPairStatus
import kotlinx.coroutines.flow.StateFlow

/** Pairs the band with the glasses. */
interface BandPairingRepository {
    val status: StateFlow<BandPairStatus>
    fun start()
    fun reset()
}
