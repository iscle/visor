package com.macedonga.visor.data.live

import android.content.Context
import android.util.Log
import com.macedonga.visor.data.glasses.connection.BAND_2GHZ
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.MT_END_WIFI_SESSION
import com.macedonga.visor.data.glasses.connection.MT_SOFT_AP_INFO
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.connection.subscribeStatus
import com.macedonga.visor.data.glasses.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.media.sizeWords
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.FINAL_STOPS
import com.macedonga.visor.domain.model.media.LADDER
import com.macedonga.visor.domain.model.media.LADDER_KEYFRAME_S
import com.macedonga.visor.domain.model.media.LiveProblem
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.LiveStatus
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.StartStep
import com.macedonga.visor.domain.model.media.StreamHealth
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.media.VideoSize
import com.macedonga.visor.domain.repository.media.LiveRepository
import com.macedonga.visor.domain.repository.media.LiveSettingsRepository
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks the glasses for their camera over svc51350, the way the Meta app's media stream client does:
 * start the glasses-side app on svc28, then SessionSettings, ConfigureVideoStreamRequest and a
 * ControlStreamRequest START on one channel. Every step and every answer goes to [notes].
 *
 * Over Wi-Fi the same messages run on a second session ([LiveWifiSession]), on the phone's Wi-Fi Direct group, the
 * glasses' own network, or a shared Wi-Fi network; Bluetooth is paused until the stream stops. This class runs the
 * stream's life (start, the watchdog's restarts, stop); [LiveControl] speaks the channel, [LiveLadder] holds the
 * quality and [LiveDevice] the glasses' state meanwhile.
 */
class DefaultLiveRepository(
    private val context: Context,
    private val connection: DefaultGlassesRepository,
    override val receiver: DefaultLiveFrameRepository,
    override val outputs: DefaultLiveOutputRepository,
    private val meter: LinkMeter,
    private val wifi: LiveWifiSession,
    private val control: LiveControl,
    private val ladder: LiveLadder,
    private val liveDevice: LiveDevice,
    private val appStart: LiveAppStart,
    private val liveNotes: LiveNotes,
    private val liveSettings: LiveSettingsRepository,
    scopes: CoroutineScopes,
    private val ioDispatcher: CoroutineDispatcher,
) : LiveRepository {
    private val scope = scopes.default("LiveStream")

    private val _running = MutableStateFlow(false)
    override val running: StateFlow<Boolean> = _running.asStateFlow()

    /** The Live or [overWifi] has the glasses on Wi-Fi; another session would end it. */
    val usingWifi: Boolean get() = _running.value || lent.get() || wifi.up

    val notes: SharedFlow<String> get() = liveNotes.notes

    override val decodedSize = MutableStateFlow<VideoSize?>(null)

    override val skipped = MutableStateFlow(0)

    override val shownFps = MutableStateFlow(0)

    override val waitMs = MutableStateFlow(0L)

    override val generation: StateFlow<Int> get() = ladder.generation

    private val _status = MutableStateFlow<LiveStatus>(LiveStatus.Idle)
    override val status: StateFlow<LiveStatus> = _status.asStateFlow()

    /** When the first frame of this Live came, by the wall clock; 0 before. Restarts do not reset it. */
    private val _since = MutableStateFlow(0L)
    override val since: StateFlow<Long> = _since.asStateFlow()

    override val device: StateFlow<DeviceState?> get() = liveDevice.device

    override val rung: StateFlow<Rung?> get() = ladder.rung
    override val auto: StateFlow<Boolean> get() = ladder.auto

    override val health: StateFlow<StreamHealth> get() = liveDevice.health

    override val stopped: SharedFlow<Long> get() = control.stopped

    /** The Wi-Fi session while the Live runs on one: the assistant moves onto it, since Bluetooth is paused. */
    val wifiSession: StateFlow<DataXConnection?> get() = wifi.session

    // What the glasses send on the Wi-Fi session, for work run there with overWifi.
    val wifiData: SharedFlow<ServiceData> get() = wifi.data

    // The DataX error statuses the glasses answer on the Wi-Fi session.
    val wifiErrors: SharedFlow<DataXError> get() = wifi.errors

    /** The Wi-Fi session's link dropped, or the glasses stopped answering on it. */
    val wifiLost: StateFlow<Boolean> get() = wifi.lost

    /** The picture now as a JPEG, decoded from the replay ring; null when no Live runs. */
    suspend fun frameNow(): ByteArray? = if (_running.value) outputs.replay.lastPicture()?.let { it.grabJpeg(quality = 88) } else null

    override val requested: StreamQuality get() = ladder.requested

    // Restarts of this stream on the phone's group or LAN: two make the glasses' own network worth a try.
    private var groupStalls = 0
    private val _suggestGlassesHost = MutableStateFlow(false)
    override val suggestGlassesHost: StateFlow<Boolean> = _suggestGlassesHost.asStateFlow()
    private var job: Job? = null
    private val restartLock = Mutex()
    // Held by one overWifi at a time.
    private val lent = AtomicBoolean(false)
    private var keyframeAskedAt = 0L

    private data class Params(
        val app: GlassesApp,
        val session: SessionApp,
        val quality: StreamQuality,
        val bitrate: Int,
        val frameRate: Int,
        val overWifi: Boolean,
        val groupBand: Int,
        val auto: Boolean = false,
        val liveAi: Boolean = false,
        val wifi: LiveWifi = LiveWifi.DIRECT,
        val wifiSsid: String = "",
        val wifiPassword: String = "",
        val wifiOpen: Boolean = false,
    ) {
        /** Live AI's every frame is a keyframe; the ladder's come every 3 s, as the Meta app's do. */
        val keyframeS: Int get() = when {
            liveAi -> 0
            auto -> LADDER_KEYFRAME_S
            else -> 1
        }
    }

    // What the user asked for, kept so the watchdog can start the same stream again.
    private var params: Params? = null

    @Volatile
    private var wanted = false
    private var watchdog: Job? = null
    private var startedAt = 0L

    private var stopping: Job? = null

    // A restart that has not brought video back yet, and how many were tried in a row.
    @Volatile
    private var recovering = false
    private var attempts = 0

    // When START last went out. A restart is judged from here: rejoining Wi-Fi alone can take half a minute.
    @Volatile
    private var commandedAt = 0L

    // How the Wi-Fi bring-up of a Live shows on its status.
    private val report = StatusReport()

    init {
        // Nothing reads live.hevc; free its space.
        scope.launch(ioDispatcher) { File(context.filesDir, "live.hevc").delete() }
        scope.launch {
            receiver.control.collect { message ->
                runCatching { control.onControl(message) }.onFailure { say("Could not read type ${message.info.messageType}: ${it.message}") }
            }
        }
        // Stopped for heat, battery, folding or by the wearer: the glasses' word is final, as in the Meta app.
        scope.launch {
            control.stopped.collect { reason ->
                if (reason in FINAL_STOPS && wanted) {
                    say("Not starting it again")
                    end(tellGlasses = false)
                }
            }
        }
        scope.launch { liveSettings.settings.collect(::retune) }
        scope.launch { receiver.frames.collect(outputs::onVideo) }
        scope.launch { receiver.codecConfig.collect { if (it != null) outputs.onConfig(it) } }
        scope.launch { receiver.videoCodec.filterNotNull().collect { say("Video codec: ${it.label}") } }
        scope.launch { receiver.audio.collect(outputs::onAudio) }
        scope.launch { receiver.aac.collect { if (it != null) outputs.onAudioFormat(it) } }
        scope.launch {
            connection.serviceData.collect { data ->
                runCatching<Unit> {
                    when {
                        data.serviceId == SVC_STATUS && data.messageType == SnApp.MT_START_APP_RESPONSE -> appStart.onAnswer(data.payload)
                        data.serviceId == SVC_ATC && data.messageType == MT_SOFT_AP_INFO -> wifi.onSoftApInfo(data.payload)
                        data.serviceId == SVC_ATC && data.messageType == MT_END_WIFI_SESSION -> wifi.onEndWifiSession()
                    }
                }.onFailure { say("Could not read svc${data.serviceId} type ${data.messageType}: ${it.message}") }
            }
        }
        scope.launch {
            connection.warnings.collect { if ("service $SVC_MEDIA_STREAMING_CONTROL" in it || "service $SVC_STATUS " in it) say("Glasses: $it") }
        }
    }

    override fun start(settings: LiveSettings) {
        val top = LADDER.first()
        start(
            GlassesApp.LIVE_STREAMING, SessionApp.FAIR_DEMO,
            if (settings.manual) settings.quality else top.quality,
            if (settings.manual) settings.bitrate else top.bitrate,
            if (settings.manual) settings.frameRate else top.frameRate,
            overWifi = true, groupBand = BAND_2GHZ, auto = !settings.manual,
            wifi = settings.wifi,
            wifiSsid = settings.wifiSsid,
            wifiPassword = settings.wifiPassword,
            wifiOpen = settings.wifiOpen,
        )
    }

    /**
     * The camera for a Live AI session, as the Meta app opens it: the glasses' MMAI_LIVE app over the Bluetooth
     * session, 432x576 at 2 fps and 250 kbit/s, every frame a keyframe, OCR allowed, no audio (that is on svc15).
     */
    fun startLiveAi() {
        if (job?.isActive == true || _running.value || lent.get()) return
        start(
            GlassesApp.MMAI_LIVE, SessionApp.MMAI_LIVE, StreamQuality.LIVE_AI, 250_000, 2,
            overWifi = false, liveAi = true,
        )
    }

    /** Whether the stream running now is Live AI's, and not the Live view's. */
    val forLiveAi: Boolean get() = _running.value && params?.liveAi == true

    fun start(
        app: GlassesApp,
        session: SessionApp,
        quality: StreamQuality,
        bitrate: Int,
        frameRate: Int,
        overWifi: Boolean,
        groupBand: Int = BAND_2GHZ,
        auto: Boolean = false,
        liveAi: Boolean = false,
        wifi: LiveWifi = LiveWifi.DIRECT,
        wifiSsid: String = "",
        wifiPassword: String = "",
        wifiOpen: Boolean = false,
    ) {
        if (job?.isActive == true) return
        if (lent.get()) {
            _status.value = LiveStatus.Failed(LiveProblem.WIFI_BUSY)
            return
        }
        val p = Params(app, session, quality, bitrate, frameRate, overWifi, groupBand, auto, liveAi, wifi, wifiSsid, wifiPassword, wifiOpen)
        params = p
        groupStalls = 0
        _suggestGlassesHost.value = false
        ladder.begin(auto, Rung(quality, bitrate, frameRate), System.currentTimeMillis())
        liveDevice.begin()
        _status.value = LiveStatus.Starting(StartStep.WIFI)
        _since.value = 0
        control.forgetSupported()
        outputs.onStreamStarted()
        wanted = true
        // Before the run: a run that fails at once cancels this watchdog, not the last one.
        watchdog?.cancel()
        recovering = false
        attempts = 0
        watchdog = scope.launch { watch() }
        job = scope.launch { run(p) }
    }

    private suspend fun run(p: Params) {
        startedAt = System.currentTimeMillis()
        val reuse = p.overWifi && wifi.matches(p.wifi, p.groupBand, p.wifiSsid)
        if (!reuse && wifi.up) wifi.tearDown()
        if (!reuse && connection.state.value.link != LinkState.READY) {
            say("Not connected.")
            fail(LiveProblem.NOT_CONNECTED)
            return
        }
        // Charging folded means docked in the case, and there the glasses keep the camera off. Open, it is a cable.
        if (!reuse && liveDevice.inCase()) {
            say("Charging in the case: the glasses keep the camera off there.")
            fail(LiveProblem.IN_CASE)
            return
        }
        _running.value = true
        receiver.reset()
        decodedSize.value = null
        ladder.ask(p.quality)
        skipped.value = 0
        ladder.newGeneration()
        wifi.clearLost()

        if (reuse) {
            say("Still on Wi-Fi from the last stream")
        } else if (p.overWifi) {
            val up = when (p.wifi) {
                LiveWifi.DIRECT -> wifi.bringUpDirect(p.groupBand, report)
                LiveWifi.GLASSES -> wifi.bringUpGlassesNetwork(report)
                LiveWifi.NETWORK -> wifi.bringUpLanNetwork(p.wifiSsid.trim(), p.wifiPassword, p.wifiOpen, report)
            }
            if (!up) {
                finish()
                return
            }
        }
        // A Wi-Fi session has not subscribed to anything yet; the Meta app does this before it starts an app.
        wifi.onSession { it.subscribeStatus(null) }
        step(StartStep.CAMERA)

        appStart.start(p.app, wifi::send)

        say("Session settings: ${p.session.label}")
        control.sessionSettings(p.session, p.liveAi)

        // A restart asks for what the pilot had reached, not what the stream began with.
        val r = ladder.rung.value ?: Rung(p.quality, p.bitrate, p.frameRate)
        var configured = control.configure(r, p.keyframeS)
        say("Configure video ${r.words}: ${control.words(configured)}")
        // Too much for these glasses: the pilot walks down until they take one.
        while (p.auto && configured != null && configured.error.code != 0) {
            val next = ladder.refused(System.currentTimeMillis()) ?: break
            configured = control.configure(next, p.keyframeS)
            say("Configure video ${next.words}: ${control.words(configured)}")
        }

        // The glasses' microphones, as the Meta app asks for them: 48 kHz stereo AAC-LC. Live AI hears on svc15 instead.
        val audio = control.configureAudio(enabled = !p.liveAi)
        say("Configure audio ${if (p.liveAi) "off" else "48 kHz stereo AAC"}: ${control.words(audio)}")

        val started = control.start()
        commandedAt = System.currentTimeMillis()
        say("Start: ${control.words(started)}")
    }

    /**
     * Starts the same stream again when video stops for 4 s or the Wi-Fi link drops, but only after
     * it had worked: a stream that never produced a frame stops with [LiveProblem.NO_VIDEO].
     */
    private suspend fun watch() {
        var tick = 0
        while (wanted) {
            delay(1_000)
            if (++tick % 2 == 0) {
                // Followed over adb: logcat -s VisorLive.
                val s = receiver.stats.value
                Log.i(
                    "VisorLive",
                    "frames=${s.frames} fps=${s.fps} kbit/s=${s.bytesPerSecond * 8 / 1000} delay=${s.delayMs} gap=${s.maxGapMs} " +
                        "shown=${shownFps.value} skipped=${skipped.value} wait=${waitMs.value} rx=${(System.currentTimeMillis() - meter.lastRxAt)}ms ago",
                )
            }
            val now = System.currentTimeMillis()
            val last = receiver.lastFrameAt
            if (last > startedAt && _status.value != LiveStatus.Running && now - last < 2_000) {
                _status.value = LiveStatus.Running
                if (_since.value == 0L) _since.value = now
            }
            if (params?.auto == true && _status.value == LiveStatus.Running && job?.isActive != true) steer(now)
            if (!wanted || job?.isActive == true) continue
            if (last > startedAt) {
                recovering = false
                attempts = 0
            }
            if (!recovering && last <= startedAt && commandedAt > startedAt && now - commandedAt > NO_VIDEO_MS) {
                say("No video ${NO_VIDEO_MS / 1000} s after the start")
                stop()
                fail(LiveProblem.NO_VIDEO)
                return
            }
            val why = when {
                wifi.lost.value -> "the Wi-Fi link dropped"
                last > startedAt && now - last > 4_000 -> "no video for ${(now - last) / 1000} s"
                recovering && commandedAt > startedAt && now - commandedAt > NO_VIDEO_MS -> "the restart brought no video"
                recovering && commandedAt < startedAt -> "the restart did not get the stream going"
                else -> null
            } ?: continue
            say("Stalled: $why. ${stallWords(now)}")
            if (++attempts > MAX_RESTARTS) {
                say("Giving up after $MAX_RESTARTS restarts")
                stop()
                fail(LiveProblem.GAVE_UP)
                return
            }
            if (params?.let { it.overWifi && it.wifi != LiveWifi.GLASSES } == true && ++groupStalls >= 2) _suggestGlassesHost.value = true
            say("Restarting the stream (attempt $attempts)")
            _status.value = LiveStatus.Restarting
            recovering = true
            restart()
        }
    }

    /** One second of the pilot: a new rung goes to the glasses as a configure, as the Meta app changes bitrate. */
    private fun steer(now: Long) {
        val holdSize = outputs.recording.value != null || outputs.broadcast.running
        val next = ladder.step(now, receiver.stats.value, liveDevice.thermal, control.supported, holdSize) ?: return
        val keyframeS = params?.keyframeS ?: LADDER_KEYFRAME_S
        scope.launch {
            // A stall can tear the session down first; the restart asks for the new rung itself.
            if (noSession) return@launch
            val answer = control.configure(next, keyframeS)
            say("Quality to ${next.words}: ${control.words(answer)}")
        }
    }

    /** A quality picked while the Live view streams goes to the glasses at once, as the pilot's own changes do. */
    private fun retune(settings: LiveSettings) {
        val p = params ?: return
        if (p.liveAi || !_running.value) return
        val auto = !settings.manual
        val picked = if (auto) LADDER.first() else Rung(settings.quality, settings.bitrate, settings.frameRate)
        val next = ladder.retune(auto, picked, System.currentTimeMillis()) ?: return
        val now = p.copy(auto = auto, quality = next.quality, bitrate = next.bitrate, frameRate = next.frameRate)
        params = now
        scope.launch {
            // Between sessions the restart asks for the new rung itself.
            if (noSession) return@launch
            val answer = control.configure(next, now.keyframeS)
            say("Quality picked: ${if (auto) "auto from " else ""}${next.words}: ${control.words(answer)}")
        }
    }

    private fun fail(problem: LiveProblem) {
        // A start that fails outside a restart is not retried.
        if (_status.value != LiveStatus.Restarting) watchdog?.cancel()
        // Whatever broke, glasses put in the case while it was starting will not go on.
        _status.value = LiveStatus.Failed(if (liveDevice.inCase()) LiveProblem.IN_CASE else problem)
    }

    private fun step(step: StartStep) {
        if (_status.value != LiveStatus.Restarting) _status.value = LiveStatus.Starting(step)
    }

    private fun failUnlessRestarting(problem: LiveProblem) {
        if (_status.value != LiveStatus.Restarting) fail(problem)
    }

    // A Wi-Fi stream between sessions: its stream went with the old one, and Bluetooth has none (it answers 0xc001).
    private val noSession: Boolean get() = params?.overWifi == true && !wifi.up

    /** Which layer went quiet: the link, the DataX messages on it, or only the video. */
    private fun stallWords(now: Long): String {
        if (params?.overWifi != true) return ""
        return wifi.quietWords(now, receiver.lastFrameAt)
    }

    private suspend fun restart() {
        restartLock.withLock {
            val p = params ?: return
            job?.cancelAndJoin()
            wifi.tearDown()
            if (connection.state.value.link != LinkState.READY) {
                withTimeoutOrNull(30_000) { connection.state.first { it.link == LinkState.READY } }
                    ?: return say("Bluetooth did not come back; trying again shortly")
            }
            if (!wanted) return
            job = scope.launch { run(p) }
        }
    }

    override fun stop() = end(tellGlasses = true)

    /** [tellGlasses] unless they stopped the stream themselves. */
    private fun end(tellGlasses: Boolean) {
        // Once is enough: a second call while the first tears down, or after, does nothing.
        if (stopping?.isActive == true || (!wanted && !_running.value)) return
        wanted = false
        watchdog?.cancel()
        _status.value = LiveStatus.Idle
        outputs.onStreamEnded()
        stopping = scope.launch {
            job?.cancelAndJoin()
            if (tellGlasses && (wifi.up || (!noSession && connection.state.value.link == LinkState.READY))) {
                val answer = control.stop()
                say("Stop: ${control.words(answer)}")
            }
            finish()
        }
    }

    /** Wi-Fi goes at once, so the Bluetooth session is back as soon as the Live ends. */
    private suspend fun finish() {
        wifi.tearDown()
        _running.value = false
        val stats = receiver.stats.value
        say("Stopped after ${stats.frames} frames, ${stats.bytes.sizeWords()}")
    }

    override fun useGlassesHost() {
        val p = params ?: return
        if (!p.overWifi || p.wifi == LiveWifi.GLASSES) return
        params = p.copy(wifi = LiveWifi.GLASSES)
        _suggestGlassesHost.value = false
        say("Switching to the glasses' own network")
        if (wanted) scope.launch {
            _status.value = LiveStatus.Restarting
            restart()
        }
    }

    override fun requestKeyframe() {
        val config = control.lastConfig ?: return
        val now = System.currentTimeMillis()
        if (!_running.value || noSession || now - keyframeAskedAt < 2_000) return
        keyframeAskedAt = now
        scope.launch {
            val answer = control.configureAgain(config)
            say("No keyframe for a while; configured again: ${control.words(answer)}")
        }
    }

    override suspend fun capturePhoto(): ByteArray? {
        if (!_running.value || noSession) return null
        return coroutineScope {
            val photo = async(start = CoroutineStart.UNDISPATCHED) { receiver.photos.first() }
            control.askPhoto()
            say("Asked the glasses for a photo")
            withTimeoutOrNull(PHOTO_WAIT_MS) { photo.await() }.also {
                photo.cancel()
                say(if (it == null) "No photo came in ${PHOTO_WAIT_MS / 1000} s" else "A photo came, ${it.size / 1000} KB")
            }
        }
    }

    /**
     * [work] on a Wi-Fi Direct session with the glasses, for a transfer too large for Bluetooth, which pauses
     * meanwhile. Null when it ran, else why not.
     */
    suspend fun overWifi(work: suspend (DataXConnection) -> String?): String? {
        // A Live still starting or restarting counts too: it would tear this session down.
        if (_running.value || job?.isActive == true || watchdog?.isActive == true || wifi.up || !lent.compareAndSet(false, true)) {
            return "Wi-Fi to the glasses is in use"
        }
        return try {
            wifi.clearLost()
            if (!wifi.bringUpDirect(BAND_2GHZ, report = null)) return "Wi-Fi Direct did not come up"
            val mux = withTimeoutOrNull(10_000) { wifiSession.first { it != null } } ?: return "no session over Wi-Fi"
            work(mux)
        } finally {
            wifi.tearDown()
            lent.set(false)
        }
    }

    override fun note(text: String) = say(text)

    private fun say(text: String) = liveNotes.say(text)

    private inner class StatusReport : LiveWifiReport {
        override fun fail(problem: LiveProblem) = this@DefaultLiveRepository.fail(problem)
        override fun failUnlessRestarting(problem: LiveProblem) = this@DefaultLiveRepository.failUnlessRestarting(problem)
        override fun step(step: StartStep) = this@DefaultLiveRepository.step(step)
    }

    private companion object {
        const val NO_VIDEO_MS = 12_000L
        const val MAX_RESTARTS = 5
        const val PHOTO_WAIT_MS = 8_000L
    }
}
