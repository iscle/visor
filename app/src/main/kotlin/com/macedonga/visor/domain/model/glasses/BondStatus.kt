package com.macedonga.visor.domain.model.glasses

enum class BondAction { PROBE, REBOND, UNDO }

sealed interface BondStatus {
    data object Idle : BondStatus
    data class Running(val repairing: Boolean) : BondStatus
    data class Probed(val verdict: BondVerdict) : BondStatus
    data class Done(val calls: Boolean) : BondStatus
    data class Failed(val reason: BondFailure, val detail: String = "") : BondStatus
}

enum class BondVerdict { CLASSIC_PRESENT, CALLS_CONNECTED, UNREACHABLE, READY }

enum class BondFailure { UNSUPPORTED, NOT_CONNECTED, NO_ADDRESS, BLUETOOTH_OFF, BUSY, NO_COMPANION, UNREACHABLE, REFUSED, UNPAIR_FAILED, RESTORED, LOST, FAILED }
