package com.macedonga.visor.domain.model.media

/** The sizes a stream asks the glasses for. */
enum class StreamQuality(val width: Int, val height: Int, val label: String) {
    VERY_LOW(360, 640, "360p"),
    LOW(432, 768, "432p"),
    MEDIUM(504, 896, "504p"),
    HIGH(720, 1280, "720p"),
    FULL_HD(1080, 1920, "1080p"),
    /** What Live AI streams at, from the glasses' own MobileConfig (mmai_live_video_res_*). */
    LIVE_AI(432, 576, "432x576"),
}

/**
 * [delayMs] is how much later than the first frame, by the glasses' own clock, the latest frame
 * arrived: flat means no queue anywhere, growing means one is filling up. [maxGapMs] is the longest
 * wait between two frames in the last second.
 */
data class StreamStats(
    val frames: Int = 0,
    val bytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val fps: Int = 0,
    val delayMs: Long = 0,
    val maxGapMs: Long = 0,
)

/** Where starting the stream has got to. */
enum class LivePhase { IDLE, WIFI, GLASSES, CAMERA, RUNNING, RESTARTING, FAILED }

/** Why it did not start, or stopped by itself. */
enum class LiveProblem { NOT_CONNECTED, IN_CASE, WIFI_OFF, WIFI_DIRECT_DENIED, LOCAL_NETWORK_DENIED, NO_KEY, NO_NETWORK, JOIN_FAILED, SESSION_FAILED, NO_VIDEO, GAVE_UP, VPN, WIFI_BUSY }

data class LiveStatus(val phase: LivePhase = LivePhase.IDLE, val problem: LiveProblem? = null)
