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

    /** Meta says the glasses are defective (pairing subcode 4618010). */
    data object Defective : ProvisionFailure

    /** Meta has disabled the glasses: banned, or a denylisted serial. */
    data object Banned : ProvisionFailure

    /** Activation Lock holds the glasses: their owner must let them go first. */
    data object ActivationLock : ProvisionFailure

    /** The glasses turned down this phone's key or its signature (svc36 0x1043, 0x1044). */
    data object KeyRefused : ProvisionFailure

    /** The glasses turned down Meta's receipt: not valid, or late (svc36 0x1040, 0x1041, 0x1045). */
    data object ReceiptRefused : ProvisionFailure

    /** The glasses said they were not available (svc36 0x1003). */
    data object Unavailable : ProvisionFailure

    /** Anything else: the steps reached say where. */
    data object Stopped : ProvisionFailure
}
