package com.macedonga.visor.data.live

import android.os.SystemClock
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.media.stream.proto.CodecConfigurationUpdateRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.CodecConfigurationUpdateRequest.Type.CODEC_TYPE_AUDIO_VALUE
import com.macedonga.visor.data.proto.meta.media.stream.proto.CodecConfigurationUpdateRequest.Type.CODEC_TYPE_VIDEO_VALUE
import com.macedonga.visor.domain.model.media.AacFormat
import com.macedonga.visor.domain.model.media.StreamStats
import com.macedonga.visor.domain.model.media.VideoCodec
import com.macedonga.visor.domain.model.media.VideoFrame
import com.macedonga.visor.domain.model.media.annexBUnits
import com.macedonga.visor.domain.model.media.detectVideoCodec
import com.macedonga.visor.domain.repository.media.LiveFrameRepository
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** The glasses-side app a stream session runs in: the app manager's AppId. */
enum class GlassesApp(val id: Int, val label: String) {
    LIVE_STREAMING(3, "Livestream"),
    MMAI_LIVE(28, "Live AI"),
}

/** The SessionSettings ApplicationType. */
enum class SessionApp(val id: Int, val label: String) {
    FAIR_DEMO(3, "Demo"),
    MMAI_LIVE(4, "Live AI"),
}

/**
 * The svc51350 responder. A frame comes as VIDEO_CAST_BUFFER chunks closed by VIDEO_CAST_BUFFER_END,
 * which carries data too; codec parameter sets come on CODEC_CONFIGURATION_UPDATE_REQUEST. Audio comes the
 * same way as AAC access units, and a photo asked for mid-stream as PHOTO_CAST_BUFFER chunks of a HEIC.
 */
@Singleton
class DefaultLiveFrameRepository @Inject constructor() : Responder, LiveFrameRepository {

    private val frame = ByteArrayOutputStream()

    private val _frames = MutableSharedFlow<VideoFrame>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val frames: SharedFlow<VideoFrame> = _frames.asSharedFlow()

    private val _codecConfig = MutableStateFlow<ByteArray?>(null)
    override val codecConfig: StateFlow<ByteArray?> = _codecConfig.asStateFlow()

    // HEVC until the parameter sets or a picture say otherwise.
    private var codec = VideoCodec.HEVC
    private val _videoCodec = MutableStateFlow<VideoCodec?>(null)
    val videoCodec: StateFlow<VideoCodec?> = _videoCodec.asStateFlow()

    private val audioChunks = ByteArrayOutputStream()
    private val _audio = MutableSharedFlow<AudioPacket>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val audio: SharedFlow<AudioPacket> = _audio.asSharedFlow()

    private val _aac = MutableStateFlow<AacFormat?>(null)
    val aac: StateFlow<AacFormat?> = _aac.asStateFlow()

    private val photoChunks = ByteArrayOutputStream()
    private val _photos = MutableSharedFlow<ByteArray>(extraBufferCapacity = 4)
    val photos: SharedFlow<ByteArray> = _photos.asSharedFlow()

    private val _stats = MutableStateFlow(StreamStats())
    override val stats: StateFlow<StreamStats> = _stats.asStateFlow()

    // Everything that is not a media chunk, for DefaultLiveRepository to read.
    private val _control = MutableSharedFlow<DataXMessage>(extraBufferCapacity = 64)
    val control: SharedFlow<DataXMessage> = _control.asSharedFlow()

    /** When the latest frame arrived, by the wall clock; 0 before the first. */
    @Volatile
    var lastFrameAt = 0L
        private set

    private var seq = 0L
    private var windowStart = 0L
    private var windowBytes = 0L

    // Phone clock minus the glasses' pts at the first frame, both in microseconds.
    private var clockOffset: Long? = null
    private var lastArrival = 0L
    private var fpsStart = 0L
    private var fpsCount = 0
    private var gapMax = 0L

    fun reset() {
        frame.reset()
        audioChunks.reset()
        photoChunks.reset()
        _aac.value = null
        lastFrameAt = 0
        clockOffset = null
        lastArrival = 0
        fpsStart = 0
        fpsCount = 0
        gapMax = 0
        _codecConfig.value = null
        codec = VideoCodec.HEVC
        _videoCodec.value = null
        _stats.value = StreamStats()
    }

    private fun noteCodec(data: ByteArray) {
        if (_videoCodec.value != null) return
        data.detectVideoCodec()?.let {
            codec = it
            _videoCodec.value = it
        }
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val payload = message.payload
        when (message.info.messageType) {
            DefaultLiveFrameRepository.VIDEO_CAST_BUFFER -> chunk(payload)
            DefaultLiveFrameRepository.VIDEO_CAST_BUFFER_END -> {
                chunk(payload)
                finishFrame()
            }
            DefaultLiveFrameRepository.CODEC_CONFIGURATION_UPDATE_REQUEST -> {
                val update = CodecConfigurationUpdateRequest.parseFrom(payload)
                val config = update.config.toByteArray()
                val type = update.typeValue
                // The type says which; failing that, video parameter sets are Annex-B and an AudioSpecificConfig is not.
                if (type == CODEC_TYPE_VIDEO_VALUE || (type != CODEC_TYPE_AUDIO_VALUE && config.annexBUnits().isNotEmpty())) {
                    _codecConfig.value = config
                    noteCodec(config)
                } else {
                    config.aacFormat()?.let { _aac.value = it }
                }
                _control.emit(message)
            }
            DefaultLiveFrameRepository.AUDIO_CAST_BUFFER -> audioChunks.write(payload)
            DefaultLiveFrameRepository.AUDIO_CAST_BUFFER_END -> {
                audioChunks.write(payload)
                val whole = audioChunks.toByteArray()
                audioChunks.reset()
                if (whole.size > 8) {
                    val pts = ByteBuffer.wrap(whole, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
                    // Some glasses never send an AudioSpecificConfig: the format asked for stands in until one comes.
                    if (_aac.value == null) _aac.value = LIVE_AUDIO.aacFormat()
                    _audio.tryEmit(AudioPacket(pts, whole.copyOfRange(8, whole.size)))
                }
            }
            DefaultLiveFrameRepository.PHOTO_CAST_BUFFER -> photoChunks.write(payload)
            DefaultLiveFrameRepository.PHOTO_CAST_BUFFER_END -> {
                photoChunks.write(payload)
                val whole = photoChunks.toByteArray()
                photoChunks.reset()
                // A bare HEIC has ftyp at byte 4; anything else has an 8-byte pts in front.
                val bare = whole.size > 12 && String(whole, 4, 4, Charsets.US_ASCII) == "ftyp"
                _photos.tryEmit(if (bare || whole.size <= 16) whole else whole.copyOfRange(8, whole.size))
            }
            else -> _control.emit(message)
        }
    }

    private fun chunk(payload: ByteArray) {
        frame.write(payload)
        val now = System.currentTimeMillis()
        if (now - windowStart >= 1000) {
            _stats.update { it.copy(bytesPerSecond = windowBytes * 1000 / maxOf(1, now - windowStart)) }
            windowStart = now
            windowBytes = 0
        }
        windowBytes += payload.size
    }

    private fun finishFrame() {
        val whole = frame.toByteArray()
        frame.reset()
        if (whole.size <= 8) return
        val pts = ByteBuffer.wrap(whole, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val data = whole.copyOfRange(8, whole.size)
        lastFrameAt = System.currentTimeMillis()

        val now = SystemClock.elapsedRealtimeNanos() / 1000
        val offset = clockOffset ?: (now - pts).also { clockOffset = it }
        if (lastArrival > 0) gapMax = maxOf(gapMax, now - lastArrival)
        lastArrival = now
        fpsCount++
        var fps = -1
        var gap = -1L
        if (now - fpsStart >= 1_000_000) {
            fps = (fpsCount * 1_000_000L / maxOf(1, now - fpsStart)).toInt()
            gap = gapMax / 1000
            fpsStart = now
            fpsCount = 0
            gapMax = 0
        }
        _stats.update {
            it.copy(
                frames = it.frames + 1,
                bytes = it.bytes + whole.size,
                delayMs = (now - pts - offset) / 1000,
                fps = if (fps >= 0) fps else it.fps,
                maxGapMs = if (gap >= 0) gap else it.maxGapMs,
            )
        }
        noteCodec(data)
        _frames.tryEmit(VideoFrame(seq++, pts, data, codec = codec))
    }

    companion object {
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
}
