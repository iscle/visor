package com.macedonga.visor.domain.model.band

import com.macedonga.visor.domain.model.setup.ProvisionStep

sealed interface BandSetupStatus {
    data object Idle : BandSetupStatus
    data class Running(val step: ProvisionStep?) : BandSetupStatus
    data class Done(val serial: String) : BandSetupStatus
    data class Failed(val reason: BandSetupReason) : BandSetupStatus
}

enum class BandSetupReason { NO_GLASSES, NOT_PAIRED, NO_ANSWER, REFUSED, WRONG_OWNER, BLUETOOTH_OFF, FAILED }
