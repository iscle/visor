package com.macedonga.visor.domain.repository.band

import com.macedonga.visor.domain.model.band.BandSetupStatus
import kotlinx.coroutines.flow.StateFlow

/** Makes this phone a band's owner. */
interface BandSetupRepository {
    val status: StateFlow<BandSetupStatus>
    fun start()
}
