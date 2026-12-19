package com.macedonga.visor.domain.model.band

sealed interface BandPairStatus {
    data object Idle : BandPairStatus
    data class Running(val step: BandPairStep) : BandPairStatus
    data object Done : BandPairStatus
    data class Failed(val reason: BandPairReason) : BandPairStatus
}

enum class BandPairStep { SETUP, MANIFEST, WEAR, BAND, PAIRING, CONNECTING }

enum class BandPairReason { NOT_CONNECTED, NO_BAND, NO_ANSWER, BAND_REFUSED, WRONG_OWNER, UNSUPPORTED, REFUSED, FAILED }
