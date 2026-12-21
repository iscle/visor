package com.macedonga.visor.domain.model.setup

import com.macedonga.visor.domain.model.glasses.GlassesTarget

sealed interface ProvisionStatus {
    data object Idle : ProvisionStatus
    data class Running(val reached: List<ProvisionStep>) : ProvisionStatus
    data class Done(val target: GlassesTarget) : ProvisionStatus
    data class Failed(val reached: List<ProvisionStep>, val cause: ProvisionFailure = ProvisionFailure.Stopped) : ProvisionStatus
}

/** Why a setup stopped. */
sealed interface ProvisionFailure {
    /** The glasses belong to another Meta account. */
    data object WrongOwner : ProvisionFailure

    /** Anything else: the steps reached say where. */
    data object Stopped : ProvisionFailure
}
