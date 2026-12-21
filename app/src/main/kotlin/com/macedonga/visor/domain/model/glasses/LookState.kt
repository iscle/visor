package com.macedonga.visor.domain.model.glasses

/** The current pair's look from Meta's records. */
sealed interface LookState {
    /** No pair asked about yet. */
    data object Unasked : LookState
    data object Asking : LookState
    data class Known(val look: FrameStyle) : LookState
    data class Failed(val why: FrameStyleFailure) : LookState
}
