package com.macedonga.visor.domain.repository.setup

import com.macedonga.visor.domain.model.setup.ProvisionStatus
import kotlinx.coroutines.flow.StateFlow

/** Makes this phone the owner of a pair. */
interface ProvisioningRepository {
    val status: StateFlow<ProvisionStatus>
    fun start(address: String)

    /** Back to idle once the screen has shown the result. */
    fun reset()
}
