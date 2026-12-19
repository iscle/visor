package com.macedonga.visor.domain.model.media

enum class ScreencastPhase { IDLE, STARTING, LIVE, FAILED }

enum class ScreencastFault { NOT_CONNECTED, NOT_READ, NO_FLAG, FLAG_NOT_SENT, NEEDS_RESTART, NO_WIFI, NO_ANSWER, ASLEEP, GLASSES_TIMEOUT, UNKNOWN }

data class ScreencastState(val phase: ScreencastPhase = ScreencastPhase.IDLE, val fault: ScreencastFault? = null, val detail: String = "")

/** One whole H.264 frame, its parameter sets in band. [flags] are MediaCodec's: key frame, codec config. */
class ScreencastFrame(val timestampMs: Long, val flags: Int, val data: ByteArray) {
    val key get() = flags and FLAG_KEY != 0
    val config get() = flags and FLAG_CONFIG != 0

    companion object {
        const val FLAG_KEY = 1
        const val FLAG_CONFIG = 2
    }
}
