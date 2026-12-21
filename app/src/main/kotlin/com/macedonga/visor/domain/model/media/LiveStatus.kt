package com.macedonga.visor.domain.model.media

/** Heat and battery from the stream's SystemHealthEvents; null until one says. */
data class StreamHealth(val thermal: String? = null, val battery: Int? = null)

const val STOP_USER = 1L
const val STOP_BATTERY_LOW = 4L
const val STOP_THERMAL = 5L
const val STOP_DOFF = 8L
const val STOP_TEMPLES_CLOSED = 9L
const val STOP_SHUTDOWN_BATTERY = 16L

/** ControlStreamStopped reasons that end the Live: starting it again would only be stopped again. */
val FINAL_STOPS = setOf(STOP_USER, STOP_BATTERY_LOW, STOP_THERMAL, STOP_DOFF, STOP_TEMPLES_CLOSED, STOP_SHUTDOWN_BATTERY)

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

/** The steps a start goes through, in order. */
enum class StartStep { WIFI, GLASSES, CAMERA }

/** Why it did not start, or stopped by itself. */
enum class LiveProblem { NOT_CONNECTED, IN_CASE, WIFI_OFF, WIFI_DIRECT_DENIED, LOCAL_NETWORK_DENIED, NO_KEY, NO_NETWORK, JOIN_FAILED, SESSION_FAILED, NO_VIDEO, GAVE_UP, VPN, WIFI_BUSY }

/** Where the stream has got to. */
sealed interface LiveStatus {
    data object Idle : LiveStatus
    data class Starting(val step: StartStep) : LiveStatus
    data object Running : LiveStatus
    data object Restarting : LiveStatus
    data class Failed(val problem: LiveProblem) : LiveStatus {
        override fun retries(settings: LiveSettings, wifiOn: Boolean, lanReachable: Boolean): Boolean = when (problem) {
            LiveProblem.WIFI_OFF -> if (settings.wifi == LiveWifi.NETWORK) lanReachable else wifiOn
            LiveProblem.NO_NETWORK -> settings.wifi != LiveWifi.NETWORK ||
                (settings.wifiSsid.isNotBlank() && (settings.wifiOpen || settings.wifiPassword.isNotEmpty()))
            else -> false
        }
    }

    /** Starting, running or getting back on: neither idle nor given up. */
    val active: Boolean get() = this !is Idle && this !is Failed

    /** The picture is up, or coming back after a stall. */
    val streaming: Boolean get() = this is Running || this is Restarting

    /** A Live that failed for want of Wi-Fi or a network, now put right. */
    fun retries(settings: LiveSettings, wifiOn: Boolean, lanReachable: Boolean): Boolean = false
}

/** A picture's size in pixels. */
data class VideoSize(val width: Int, val height: Int)
