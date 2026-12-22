package com.macedonga.visor.data.live

import com.macedonga.visor.data.proto.meta.media.stream.proto.AudioConfig
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.VideoConfig
import com.macedonga.visor.data.proto.meta.media.stream.proto.configureAudioStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.configureVideoStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.controlStreamRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.overrideSettings
import com.macedonga.visor.data.proto.meta.media.stream.proto.sessionSettings
import com.macedonga.visor.data.proto.meta.media.stream.proto.timerSettings
import com.macedonga.visor.data.proto.meta.media.stream.proto.userEventNotification
import com.macedonga.visor.data.proto.meta.media.stream.proto.videoConfig
import javax.inject.Inject

/** CodecConfigurationUpdateRequest field 2. */

private val STOP_REASONS = listOf(
    "unknown", "user initiated", "system preempt", "system shutdown", "battery low", "thermal threshold", "inactivity",
    "camera failure", "doff", "temples closed", "audio failure", "mobile stream error", "peak power interrupt",
    "user pause", "tamper detected", "hardware toggle", "shutdown for battery", "frame initiated", "client preempt",
    "version not supported", "client initiated", "companion requested stop", "weak signal", "service destroyed",
)

class StreamProto @Inject constructor() {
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
            // Zeros left out, as the Meta app sends them. Frame capture is Visor's own: the Live screen saves frames.
            overrideSettings = overrideSettings {
                if (bypassDonCheck) this.bypassDonCheck = true
                allowFrameCapture = true
                if (allowOcr) allowOcrStreaming = true
            }
        }.toByteArray()

    fun configureAudio(nonce: Int, config: AudioConfig, enabled: Boolean = true): ByteArray = configureAudioStreamRequest {
        this.nonce = nonce
        this.config = config
        this.enabled = enabled
    }.toByteArray()

    /** Asks for a photo while streaming. */
    fun requestPhotoCapture(): ByteArray = userEventNotification { userEventActionValue = 4 }.toByteArray()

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

    fun controlStream(nonce: Int, action: ControlStreamRequest.Action): ByteArray = controlStreamRequest {
        this.nonce = nonce
        this.action = action
    }.toByteArray()

    /** ControlStreamStopped's reason, as the firmware names it. */
    fun stopReasonWords(reason: Long): String = STOP_REASONS.getOrNull(reason.toInt()) ?: "reason $reason"

    /** A Thermal health event's status in svc28's words, so one reading serves both. */
    fun healthThermalWords(status: Int): String? = when (status) {
        1 -> "CRITICAL"
        2 -> "SEVERE"
        3 -> "MODERATE"
        4, 5 -> "NORMAL"
        else -> null
    }
}
