package com.macedonga.visor.domain.model.media

enum class ScreencastFault { NOT_CONNECTED, NOT_READ, NO_FLAG, FLAG_NOT_SENT, NEEDS_RESTART, NO_WIFI, NO_ANSWER, ASLEEP, GLASSES_TIMEOUT, UNKNOWN }

/** The mirror of the Display's screen. */
sealed interface ScreencastState {
    data object Idle : ScreencastState
    data object Starting : ScreencastState
    data object Live : ScreencastState

    /** [detail] is what the step that failed said, when it said anything. */
    data class Failed(val fault: ScreencastFault, val detail: String = "") : ScreencastState

    /** Starting or live: holding the glasses' Wi-Fi. */
    val active: Boolean get() = this == Starting || this == Live
}

/** One whole H.264 frame, its parameter sets in band. [flags] are MediaCodec's: key frame, codec config. */
class ScreencastFrame(val timestampMs: Long, val flags: Int, val data: ByteArray) {
    val key get() = flags and FLAG_KEY != 0
    val config get() = flags and FLAG_CONFIG != 0

    companion object {
        const val FLAG_KEY = 1
        const val FLAG_CONFIG = 2
    }
}
