package com.macedonga.visor.data.live

import com.macedonga.visor.data.glasses.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.proto.meta.media.stream.proto.CodecConfigurationUpdateRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.ConfigureAudioStreamResponse
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest.Action.CONTROL_STREAM_ACTION_START
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest.Action.CONTROL_STREAM_ACTION_STOP
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamStopped
import com.macedonga.visor.data.proto.meta.media.stream.proto.SupportedConfiguration
import com.macedonga.visor.data.proto.meta.media.stream.proto.SystemHealthEvent
import com.macedonga.visor.data.proto.meta.media.stream.proto.VideoConfig
import com.macedonga.visor.data.proto.meta.media.stream.proto.audioConfig
import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.nalTypes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The stream's control channel, svc51350: what the phone asks for, each with a nonce its answer carries, and what
 * the glasses tell of their own. Sent on the Wi-Fi session while there is one, else on Bluetooth.
 */
@Singleton
class LiveControl @Inject constructor(
    private val wifi: LiveWifiSession,
    private val device: LiveDevice,
    private val streamProto: StreamProto,
    private val notes: LiveNotes,
) {
    private val answers = ConcurrentHashMap<Int, CompletableDeferred<ConfigureAudioStreamResponse>>()
    private val nonce = AtomicInteger(1)

    // The glasses' own ceiling, from their SupportedConfiguration: 0 LOW, 1 MEDIUM, 2 HIGH.
    @Volatile
    var supported: Int? = null
        private set

    /** The video configuration last asked for, which a keyframe asks for again. */
    var lastConfig: VideoConfig? = null
        private set

    /** Why the glasses stopped the camera on their own, as ControlStreamStopped gives it. */
    private val _stopped = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    val stopped: SharedFlow<Long> = _stopped.asSharedFlow()

    /** A new stream: its ceiling is not known yet. */
    fun forgetSupported() {
        supported = null
    }

    /** The doff and inactivity timers: Live AI's are the Meta app's, 15 s and eight hours. */
    fun sessionSettings(session: SessionApp, liveAi: Boolean) {
        val doff = if (liveAi) LIVE_AI_DOFF_S else DOFF_S
        val inactivity = if (liveAi) LIVE_AI_INACTIVITY_S else INACTIVITY_S
        wifi.send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.SESSION_SETTINGS, streamProto.sessionSettings(session.id, doff, inactivity, bypassDonCheck = true, allowOcr = liveAi)) }
    }

    suspend fun configure(r: Rung, iFrameInterval: Int = 1): ConfigureAudioStreamResponse? {
        val config = streamProto.hevcVideo(width = r.quality.width, height = r.quality.height, bitrate = r.bitrate, frameRate = r.frameRate, iFrameInterval = iFrameInterval)
        lastConfig = config
        return configureAgain(config)
    }

    /** [config] once more: the encoder restarts on a keyframe. */
    suspend fun configureAgain(config: VideoConfig): ConfigureAudioStreamResponse? =
        ask(DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_REQUEST) { streamProto.configureVideo(it, config) }

    /** The glasses' microphones, as the Meta app asks for them: 48 kHz stereo AAC-LC. */
    suspend fun configureAudio(enabled: Boolean): ConfigureAudioStreamResponse? =
        ask(DefaultLiveFrameRepository.CONFIGURE_AUDIO_STREAM_REQUEST) { streamProto.configureAudio(it, LIVE_AUDIO, enabled = enabled) }

    suspend fun start(): ConfigureAudioStreamResponse? =
        ask(DefaultLiveFrameRepository.CONTROL_STREAM_REQUEST) { streamProto.controlStream(it, CONTROL_STREAM_ACTION_START) }

    suspend fun stop(): ConfigureAudioStreamResponse? =
        ask(DefaultLiveFrameRepository.CONTROL_STREAM_REQUEST) { streamProto.controlStream(it, CONTROL_STREAM_ACTION_STOP) }

    /** A photo from the camera while it streams; it comes on the receiver's photos. */
    fun askPhoto() {
        wifi.send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.USER_EVENT_NOTIFICATION, streamProto.requestPhotoCapture()) }
    }

    private suspend fun ask(type: Int, body: (Int) -> ByteArray): ConfigureAudioStreamResponse? {
        val n = nonce.getAndIncrement()
        val answer = CompletableDeferred<ConfigureAudioStreamResponse>().also { answers[n] = it }
        wifi.send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, type, body(n)) }
        return withTimeoutOrNull(ANSWER_MS) { answer.await() }.also { answers.remove(n) }
    }

    /** A message from the glasses on the channel; throws on one it cannot read. */
    fun onControl(message: DataXMessage) {
        val type = message.info.messageType
        when (type) {
            DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_RESPONSE, DefaultLiveFrameRepository.CONTROL_STREAM_RESPONSE,
            DefaultLiveFrameRepository.CONFIGURE_AUDIO_STREAM_RESPONSE -> {
                val answer = ConfigureAudioStreamResponse.parseFrom(message.payload)
                answers[answer.nonce]?.complete(answer) ?: say("Answer type $type for nonce ${answer.nonce}: ${words(answer)}")
            }
            DefaultLiveFrameRepository.CONTROL_STREAM_STOPPED -> {
                val reason = ControlStreamStopped.parseFrom(message.payload).reasonValue.toLong()
                say("The glasses stopped the stream: ${streamProto.stopReasonWords(reason)}")
                _stopped.tryEmit(reason)
            }
            DefaultLiveFrameRepository.SYSTEM_HEALTH_EVENT -> {
                val h = SystemHealthEvent.parseFrom(message.payload)
                when (h.type) {
                    SystemHealthEvent.Type.Battery -> device.onBattery(h.level.toInt())
                    SystemHealthEvent.Type.Thermal -> device.onThermal(streamProto.healthThermalWords(h.statusValue))
                    else -> {}
                }
                say("Health: type ${h.typeValue}, status ${h.statusValue}, level ${h.level}")
            }
            DefaultLiveFrameRepository.SUPPORTED_CONFIGURATION_UPDATE_REQUEST -> {
                val q = SupportedConfiguration.parseFrom(message.payload).videoQualityValue
                supported = q
                say("The glasses support up to ${listOf("LOW", "MEDIUM", "HIGH").getOrElse(q) { "quality $q" }}")
            }
            DefaultLiveFrameRepository.CODEC_CONFIGURATION_UPDATE_REQUEST -> {
                val update = CodecConfigurationUpdateRequest.parseFrom(message.payload)
                say("Codec config, type ${update.typeValue}, ${update.config.size()} bytes, NAL types ${update.config.toByteArray().nalTypes()}")
            }
            else -> say("Type $type, ${message.payload.size} bytes: ${message.payload.toHexString(0, minOf(24, message.payload.size))}")
        }
    }

    /** An answer in words: ok, the error, or that none came. */
    fun words(answer: ConfigureAudioStreamResponse?): String = when {
        answer == null -> "no answer in ${ANSWER_MS / 1000} s"
        answer.error.code == 0 -> "ok"
        else -> streamProto.streamErrorWords(answer.error.code) + if (answer.error.reason.isNotEmpty()) " (${answer.error.reason})" else ""
    }

    private fun say(text: String) = notes.say(text)

    private companion object {
        const val ANSWER_MS = 5_000L
        const val DOFF_S = 30
        const val INACTIVITY_S = 600
        const val LIVE_AI_DOFF_S = 15
        const val LIVE_AI_INACTIVITY_S = 28_800
    }
}

// The audio every Live asks for: AAC-LC at 48 kHz, stereo.
internal val LIVE_AUDIO = audioConfig {
    mime = "audio/mp4a-latm"
    sampleRateHz = 48_000
    bitrateBps = 96_000
    numberOfChannels = 2
    codecProfileValue = 0
}
