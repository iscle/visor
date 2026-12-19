package com.macedonga.visor.domain.repository.band

import com.macedonga.visor.domain.model.band.PairedBand
import kotlinx.coroutines.flow.StateFlow

/** The bands the glasses know. */
interface PairedBandsRepository {
    /** The bands the Display has paired, as it last said; null until it has answered. */
    val bands: StateFlow<List<PairedBand>?>
    suspend fun ask()
}
