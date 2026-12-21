package com.macedonga.visor.data.live

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.proto.meta.wearable.screencast.ScreencastResponseData
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.ScreencastFault
import com.macedonga.visor.domain.model.media.ScreencastFrame
import com.macedonga.visor.domain.model.media.ScreencastPhase
import com.macedonga.visor.domain.model.media.ScreencastState
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.repository.media.ScreencastRepository
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val SVC_HN_SCREENCAST_MANAGER = 23464
const val SVC_HN_SCREENCAST = 23463

// The MobileConfig switch the glasses check before they run the screencast service.
const val SCREENCAST_FLAG = "hn_demos.enable_hn_screencast"

/**
 * The Display's own screen, streamed to the phone on svc23463 and driven on svc23464, over Wi-Fi as the Meta app runs
 * it: the manager opened and answered, then the encoder settings and their answer, then the frames opened. The service
 * is started by the glasses' init on the MobileConfig switch's sysprop, so a new switch needs the glasses restarted.
 */
@Singleton
class DefaultScreencastRepository @Inject constructor(private val connection: DefaultGlassesRepository, private val config: DefaultGlassesConfigRepository, private val live: DefaultLiveRepository, scopes: CoroutineScopes) : ScreencastRepository {
    private val scope = scopes.io("Screencast")
    private val _state = MutableStateFlow(ScreencastState())
    override val state: StateFlow<ScreencastState> = _state.asStateFlow()

    private val _frames = MutableSharedFlow<ScreencastFrame>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val frames: SharedFlow<ScreencastFrame> = _frames.asSharedFlow()

    private var job: Job? = null
    @Volatile private var answer: CompletableDeferred<Pair<Boolean, Int>>? = null
    @Volatile private var stopping = CompletableDeferred<Unit>()

    // The frame being assembled: its time, flags and the chunks still owed.
    private var timestamp = 0L
    private var flags = 0
    private var chunksLeft = 0
    private var frame = ByteArrayOutputStream()

    init {
        scope.launch { connection.serviceData.collect { onData(it) } }
    }

    /** Switch the glasses' screencast on and wait for their answer; the state says how it went. */
    @Synchronized
    override fun start() {
        val phase = _state.value.phase
        if (phase == ScreencastPhase.STARTING || phase == ScreencastPhase.LIVE) return
        _state.value = ScreencastState(ScreencastPhase.STARTING)
        // A stopped run may still be letting Wi-Fi go: this one starts after it.
        val previous = job
        val waited = previous?.isActive == true
        job = scope.launch {
            previous?.join()
            // Bluetooth comes back a few seconds after the Wi-Fi teardown.
            if (waited) withTimeoutOrNull(RELINK_MS) { connection.state.first { it.link == LinkState.READY } }
            run()
        }
    }

    /** Stop the screencast on the glasses and forget the state. */
    @Synchronized
    override fun stop() {
        // Live, the run sends the stop itself and lets Wi-Fi go; still starting, it is cut short.
        if (_state.value.phase != ScreencastPhase.LIVE) job?.cancel()
        stopping.complete(Unit)
        _state.value = ScreencastState()
    }

    private suspend fun run() {
        fun fail(fault: ScreencastFault, detail: String = "") {
            _state.value = ScreencastState(ScreencastPhase.FAILED, fault, detail)
        }
        _state.value = ScreencastState(ScreencastPhase.STARTING)
        if (connection.state.value.link != LinkState.READY) return fail(ScreencastFault.NOT_CONNECTED)
        if (config.state.value.params.isEmpty() && !config.readNow()) return fail(ScreencastFault.NOT_READ)
        val cfg = config.state.value
        if (SCREENCAST_FLAG !in cfg.params) return fail(ScreencastFault.NO_FLAG)
        if (!cfg.isOn(SCREENCAST_FLAG)) {
            config.send(mapOf(SCREENCAST_FLAG to McValue.Bool(true)))?.let { return fail(ScreencastFault.FLAG_NOT_SENT, it) }
            return fail(ScreencastFault.NEEDS_RESTART)
        }
        stopping = CompletableDeferred()
        val why = live.overWifi { mux ->
            coroutineScope {
                val listening = launch { live.wifiData.collect { onData(it) } }
                try {
                    // The Meta app waits for the manager's answer to the open, then to the settings, then opens the frames.
                    // An open left unanswered goes on to the settings.
                    val opened = ask(OPEN_MS) { mux.sendOnService(SVC_HN_SCREENCAST_MANAGER, MT_CONTROL, byteArrayOf(0)) }
                    val got = if (opened == null || opened.first) {
                        ask { mux.sendOnService(SVC_HN_SCREENCAST_MANAGER, MT_CONFIGURE, configure()) }
                    } else opened
                    if (got?.first == true) {
                        mux.sendOnService(SVC_HN_SCREENCAST, MT_CONTROL, byteArrayOf(0))
                        _state.value = ScreencastState(ScreencastPhase.LIVE)
                        // A Wi-Fi link that drops ends the mirror as a stop would.
                        val lost = launch { live.wifiLost.first { it }; stopping.complete(Unit) }
                        stopping.await()
                        lost.cancel()
                        when {
                            !live.wifiLost.value -> {
                                mux.sendOnService(SVC_HN_SCREENCAST_MANAGER, MT_CONTROL, byteArrayOf(3))
                                delay(STOP_MS)
                            }
                            _state.value.phase == ScreencastPhase.LIVE -> fail(ScreencastFault.NO_ANSWER)
                            else -> Unit
                        }
                    } else refused(got)
                } finally {
                    listening.cancel()
                }
            }
            null
        }
        if (why != null) fail(ScreencastFault.NO_WIFI, why)
    }

    /**
     * Send, and wait for the manager's answer: success, and why not. A 0xC001 from the glasses also answers, as
     * "not running": the switch is on but the glasses have not started the service since it was set.
     */
    private suspend fun ask(waitMs: Long = ANSWER_MS, send: suspend () -> Unit): Pair<Boolean, Int>? = coroutineScope {
        val reply = CompletableDeferred<Pair<Boolean, Int>>().also { answer = it }
        val absent = launch(start = CoroutineStart.UNDISPATCHED) {
            live.wifiErrors.first { it.serviceId == SVC_HN_SCREENCAST_MANAGER && it.errorId == NOT_RUNNING_STATUS }
            reply.complete(Pair(false, NOT_RUNNING))
        }
        send()
        withTimeoutOrNull(waitMs) { reply.await() }.also {
            absent.cancel()
            answer = null
        }
    }

    private fun refused(got: Pair<Boolean, Int>?) {
        _state.value = ScreencastState(
            ScreencastPhase.FAILED,
            when {
                got == null -> ScreencastFault.NO_ANSWER
                got.second == NOT_RUNNING -> ScreencastFault.NEEDS_RESTART
                got.second == 2 -> ScreencastFault.ASLEEP
                got.second == 3 -> ScreencastFault.GLASSES_TIMEOUT
                else -> ScreencastFault.UNKNOWN
            },
        )
    }

    private fun onData(m: ServiceData) {
        when (m.serviceId) {
            SVC_HN_SCREENCAST_MANAGER -> {
                val reply = runCatching { ScreencastResponseData.parseFrom(m.payload) }.getOrNull() ?: return
                answer?.complete(Pair(reply.success, reply.failureResponseValue))
            }
            SVC_HN_SCREENCAST -> chunk(m.payload)
        }
    }

    // A 32-byte message opens a frame; every other one is the next chunk of the open frame.
    private fun chunk(p: ByteArray) {
        if (p.size == HEADER_BYTES) {
            val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
            timestamp = b.getLong(0)
            flags = b.getInt(8)
            chunksLeft = b.getInt(24)
            frame = ByteArrayOutputStream()
            return
        }
        if (chunksLeft <= 0) return
        frame.write(p)
        if (--chunksLeft == 0) _frames.tryEmit(ScreencastFrame(timestamp, flags, frame.toByteArray()))
    }

    // Five little-endian int32s: bitrate, I-frame interval, 2^profile, 2^level, framerate. These are the Meta app's defaults.
    private fun configure(): ByteArray = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(100_000).putInt(1_000_000).putInt(1).putInt(1).putInt(5)
        .array()

    private companion object {
        const val MT_CONTROL = 129
        const val MT_CONFIGURE = 1
        const val HEADER_BYTES = 32
        const val ANSWER_MS = 15_000L
        const val STOP_MS = 300L
        const val OPEN_MS = 3_000L
        const val RELINK_MS = 20_000L
        const val NOT_RUNNING = -1
        const val NOT_RUNNING_STATUS = 0xC001
    }
}
