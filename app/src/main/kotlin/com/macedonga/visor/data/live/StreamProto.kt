package com.macedonga.visor.data.live

import com.macedonga.visor.data.proto.meta.media.stream.proto.AudioConfig
import com.macedonga.visor.data.proto.meta.media.stream.proto.VideoConfig
import com.macedonga.visor.data.proto.meta.media.stream.proto.configureAudioStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.configureVideoStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.controlStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.overrideSettings
import com.macedonga.visor.data.proto.meta.media.stream.proto.sessionSettings
import com.macedonga.visor.data.proto.meta.media.stream.proto.timerSettings
import com.macedonga.visor.data.proto.meta.media.stream.proto.userEventNotification
import com.macedonga.visor.data.proto.meta.media.stream.proto.videoConfig

object StreamType {
    const val CODEC_CONFIGURATION_UPDATE_REQUEST = 1
    const val CODEC_CONFIGURATION_UPDATE_RESPONSE = 2
    const val CONFIGURE_AUDIO_STREAM_REQUEST = 3
    const val CONFIGURE_AUDIO_STREAM_RESPONSE = 4
    const val CONFIGURE_VIDEO_STREAM_REQUEST = 5
    const val CONFIGURE_VIDEO_STREAM_RESPONSE = 6
    const val CONTROL_STREAM_REQUEST = 7
    const val CONTROL_STREAM_RESPONSE = 8
    const val AUDIO_CAST_BUFFER = 9
    const val VIDEO_CAST_BUFFER = 10
    const val AUDIO_CAST_BUFFER_END = 11
    const val VIDEO_CAST_BUFFER_END = 12
    const val CONTROL_STREAM_STOPPED = 13
    const val STREAMING_LIFECYCLE_NOTIFICATION = 19
    const val SYSTEM_HEALTH_EVENT = 21
    const val SUPPORTED_CONFIGURATION_UPDATE_REQUEST = 22
    const val USER_EVENT_NOTIFICATION = 23
    const val STREAM_TELEMETRY_EVENT = 25
    const val SESSION_SETTINGS = 27
    const val UPDATE_CLIENT_APP_SETTINGS = 28
    const val PHOTO_CAST_BUFFER = 34
    const val PHOTO_CAST_BUFFER_END = 35
    const val METADATA_CAST_BUFFER = 36
    const val CONFIGURE_MEDIA_STREAM_FEATURES = 40
}

object StreamAction {
    const val START = 1
    const val STOP = 2
}

/** ErrorCode, as the glasses answer a configure or control request. */
fun streamErrorWords(code: Int): String = when (code) {
    0 -> "success"
    1 -> "internal error"
    2 -> "invalid parameter"
    3 -> "unsupported parameter"
    4 -> "glasses not worn"
    5 -> "busy"
    else -> "error $code"
}

fun sessionSettings(app: Int, doffTimerSec: Int, inactivityTimerSec: Int, bypassDonCheck: Boolean, allowOcr: Boolean = false): ByteArray =
    sessionSettings {
        timerSettings = timerSettings {
            this.doffTimerSec = doffTimerSec
            this.inactivityTimerSec = inactivityTimerSec
        }
        applicationTypeValue = app
        overrideSettings = overrideSettings {
            this.bypassDonCheck = bypassDonCheck
            mediaBatchingIntervalMs = 0
            allowFrameCapture = true
            allowOcrStreaming = allowOcr
        }
    }.toByteArray()

fun configureAudio(nonce: Int, config: AudioConfig, enabled: Boolean = true): ByteArray = configureAudioStreamRequest {
    this.nonce = nonce
    this.config = config
    this.enabled = enabled
}.toByteArray()

/** Asks for a photo while streaming. */
fun requestPhotoCapture(): ByteArray = userEventNotification { userEventActionValue = 4 }.toByteArray()

/** CodecConfigurationUpdateRequest field 2. */
object CodecType {
    const val AUDIO = 1
    const val VIDEO = 2
}

/** HEVC, steadied, captured at the rate it is streamed. */
fun hevcVideo(width: Int, height: Int, bitrate: Int, frameRate: Int, iFrameInterval: Int): VideoConfig = videoConfig {
    mime = "video/hevc"
    this.width = width
    this.height = height
    this.bitrate = bitrate
    this.frameRate = frameRate
    this.iFrameInterval = iFrameInterval
    eisModeValue = 1
    captureFrameRate = frameRate
}

fun configureVideo(nonce: Int, config: VideoConfig): ByteArray = configureVideoStreamRequest {
    this.nonce = nonce
    this.config = config
    enabled = true
}.toByteArray()

fun controlStream(nonce: Int, action: Int): ByteArray = controlStreamRequest {
    this.nonce = nonce
    this.actionValue = action
}.toByteArray()

/** ControlStreamStopped's reason, as the firmware names it. */
fun stopReasonWords(reason: Long): String = STOP_REASONS.getOrNull(reason.toInt()) ?: "reason $reason"

private val STOP_REASONS = listOf(
    "unknown", "user initiated", "system preempt", "system shutdown", "battery low", "thermal threshold", "inactivity",
    "camera failure", "doff", "temples closed", "audio failure", "mobile stream error", "peak power interrupt",
    "user pause", "tamper detected", "hardware toggle", "shutdown for battery", "frame initiated", "client preempt",
    "version not supported", "client initiated", "companion requested stop", "weak signal", "service destroyed",
)

/** A Thermal health event's status in svc28's words, so one reading serves both. */
fun healthThermalWords(status: Int): String? = when (status) {
    1 -> "CRITICAL"
    2 -> "SEVERE"
    3 -> "MODERATE"
    4, 5 -> "NORMAL"
    else -> null
}
