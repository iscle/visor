package com.macedonga.visor.data.live

import com.macedonga.visor.domain.model.media.AacFormat
import com.macedonga.visor.domain.model.media.BroadcastCodec
import com.macedonga.visor.domain.model.media.BroadcastState
import com.macedonga.visor.domain.model.media.BroadcastTarget
import com.macedonga.visor.domain.model.media.VideoCodec
import com.macedonga.visor.domain.model.media.VideoFrame
import com.macedonga.visor.domain.model.media.annexBToLengthPrefixed
import com.macedonga.visor.domain.model.media.configCodec
import com.macedonga.visor.domain.model.media.hvcC
import com.macedonga.visor.domain.model.media.videoSize
import com.macedonga.visor.domain.repository.media.BroadcastRepository
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The stream going out to an RTMP server while it runs: frames are queued here and sent from one coroutine, so a
 * slow network never holds up the glasses. Behind by more than a few seconds, it drops video up to the next
 * keyframe. A dropped connection is retried a few times before it gives up.
 */
class Broadcast(private val scope: CoroutineScope, private val ioDispatcher: CoroutineDispatcher) : BroadcastRepository {
    private val _state = MutableStateFlow<BroadcastState>(BroadcastState.Off)
    override val state: StateFlow<BroadcastState> = _state.asStateFlow()

    private sealed interface Item
    private class Video(val frame: VideoFrame) : Item
    private class Audio(val packet: AudioPacket) : Item

    /** One run's queue and sender, swapped as one so a frame never goes to a closed run's queue. */
    private class Run(val queue: Channel<Item>, val job: Job)

    @Volatile private var run: Run? = null
    private val queued = AtomicLong()
    @Volatile private var current: RtmpPublisher? = null
    @Volatile private var skipToKey = false
    // When this run first went on air; a reconnect keeps it.
    @Volatile private var since = 0L

    override val running: Boolean get() = run?.job?.isActive == true

    @Synchronized
    override fun start(target: BroadcastTarget, config: ByteArray, frameRate: Int, bitrate: Int, audio: () -> AacFormat?) {
        if (running) return
        val queue = Channel<Item>(Channel.UNLIMITED)
        queued.set(0)
        since = 0
        _state.value = BroadcastState.Connecting
        run = Run(queue, scope.launch(ioDispatcher) { send(queue, target, config, frameRate, bitrate, audio) })
    }

    fun video(frame: VideoFrame) {
        val run = run?.takeIf { it.job.isActive } ?: return
        if (queued.get() > BEHIND_BYTES) skipToKey = true
        if (skipToKey) {
            if (!frame.isKey || queued.get() > BEHIND_BYTES / 2) return
            skipToKey = false
        }
        queued.addAndGet(frame.data.size.toLong())
        run.queue.trySend(Video(frame))
    }

    fun audio(packet: AudioPacket) {
        run?.takeIf { it.job.isActive }?.queue?.trySend(Audio(packet))
    }

    @Synchronized
    override fun stop() {
        run?.let { it.job.cancel(); it.queue.close() }
        run = null
        _state.value = BroadcastState.Off
        // Blocking socket calls ignore cancel: a stalled server is cut off once the goodbye has had its chance.
        current?.let { rtmp -> scope.launch { delay(1_000); rtmp.abort() } }
        current = null
    }

    private suspend fun send(queue: Channel<Item>, target: BroadcastTarget, config: ByteArray, frameRate: Int, bitrate: Int, audioFormat: () -> AacFormat?) {
        var tries = 0
        while (currentCoroutineContext().isActive) {
            val rtmp = RtmpPublisher(target.url, target.key, ioDispatcher = ioDispatcher).also { current = it }
            var transcoder: AvcTranscoder? = null
            try {
                rtmp.connect(scope)
                // H.264 from the glasses goes out as it is; HEVC goes out as HEVC, or is re-encoded to H.264.
                val input = config.configCodec()
                val out = if (input == VideoCodec.AVC) BroadcastCodec.H264 else target.codec
                val (width, height) = config.videoSize() ?: (1080 to 1920)
                val audio = audioFormat()
                rtmp.metadata(width, height, frameRate, out, audio)
                if (audio != null) rtmp.audioHeader(audio)
                var base = -1L
                fun ms(pts: Long) = ((pts - base) / 1000).coerceAtLeast(0)
                if (out == BroadcastCodec.HEVC) {
                    rtmp.videoHeader(BroadcastCodec.HEVC, checkNotNull(config.hvcC()) { "the stream's parameter sets do not parse" })
                } else if (input == VideoCodec.AVC) {
                    rtmp.videoHeader(BroadcastCodec.H264, checkNotNull(config.avcC()) { "the stream's parameter sets do not parse" })
                } else {
                    var headerSent = false
                    transcoder = AvcTranscoder(width, height, config, bitrate, frameRate,
                        onConfig = { csd ->
                            csd.avcC()?.let { rtmp.videoHeader(BroadcastCodec.H264, it) }
                            headerSent = true
                        },
                        onFrame = { f -> if (headerSent && base >= 0) runCatching { rtmp.video(BroadcastCodec.H264, ms(f.ptsUs), f.key, f.data.annexBToLengthPrefixed()) } },
                    )
                }
                if (since == 0L) since = System.currentTimeMillis()
                _state.value = BroadcastState.Live(since)
                tries = 0
                var sent = 0L
                var windowStart = System.currentTimeMillis()
                for (item in queue) {
                    when (item) {
                        is Video -> {
                            queued.addAndGet(-item.frame.data.size.toLong())
                            if (base < 0) {
                                if (!item.frame.isKey) continue
                                base = item.frame.ptsUs
                            }
                            if (transcoder != null) {
                                check(!transcoder.failed) { "the phone's H.264 encoder stopped" }
                                transcoder.feed(item.frame)
                            } else {
                                val units = item.frame.data.annexBToLengthPrefixed(dropParameterSets = out == BroadcastCodec.HEVC)
                                rtmp.video(out, ms(item.frame.ptsUs), item.frame.isKey, units)
                            }
                            sent += item.frame.data.size
                        }
                        is Audio -> if (base >= 0 && item.packet.ptsUs >= base) {
                            rtmp.audio(ms(item.packet.ptsUs), item.packet.data)
                            sent += item.packet.data.size
                        }
                    }
                    rtmp.failure?.let { error(it) }
                    val now = System.currentTimeMillis()
                    if (now - windowStart >= 1_000) {
                        val kbps = (sent * 8 / (now - windowStart)).toInt()
                        _state.update { if (it is BroadcastState.Live) it.copy(kbps = kbps) else it }
                        sent = 0
                        windowStart = now
                    }
                }
                return
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) return
                val why = rtmp.failure ?: e.message ?: e.javaClass.simpleName
                if (++tries > RETRIES) {
                    _state.value = BroadcastState.Failed(why)
                    queue.close()
                    return
                }
                _state.value = BroadcastState.Reconnecting(why)
                delay(2_000L shl (tries - 1))
                // What piled up while away is old news; start again from a keyframe.
                while (queue.tryReceive().isSuccess) Unit
                queued.set(0)
                skipToKey = true
            } finally {
                transcoder?.release()
                rtmp.close()
            }
        }
    }

    private companion object {
        const val RETRIES = 5
        /** About eight seconds of 4 Mbit/s video waiting to go out. */
        const val BEHIND_BYTES = 4_000_000L
    }
}
