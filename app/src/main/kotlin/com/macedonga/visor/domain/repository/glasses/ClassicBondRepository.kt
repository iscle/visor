package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.BondAction
import com.macedonga.visor.domain.model.glasses.BondStatus
import kotlinx.coroutines.flow.StateFlow

/** The Bluetooth Classic bond calls need. */
interface ClassicBondRepository {
    val status: StateFlow<BondStatus>

    /** Whether the pair connected now has a classic bond made here, with its LE address kept from before it. */
    val undoable: StateFlow<Boolean>
    fun start(action: BondAction)
}
