package com.macedonga.visor.data.live

import android.content.Context
import android.util.Log
import com.macedonga.visor.data.glasses.connection.BAND_2GHZ
import com.macedonga.visor.data.glasses.connection.BAND_AUTO
import com.macedonga.visor.data.glasses.connection.BW_20MHZ
import com.macedonga.visor.data.glasses.connection.BW_UNSPECIFIED
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.DefaultWifiNetworkRepository
import com.macedonga.visor.data.glasses.connection.GlassesNetwork
import com.macedonga.visor.data.glasses.connection.JoinResult
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.MT_DESTROY_SOFT_AP
import com.macedonga.visor.data.glasses.connection.MT_LEAVE_ACCESS_POINT
import com.macedonga.visor.data.glasses.connection.MT_PEER_DEVICE_INFO
import com.macedonga.visor.data.glasses.connection.MT_PEER_GET_INFO
import com.macedonga.visor.data.glasses.connection.MT_SOFT_AP_INFO
import com.macedonga.visor.data.glasses.connection.PhoneGroup
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SessionHost
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.connection.SoftApInfo
import com.macedonga.visor.data.glasses.connection.WifiUnavailable
import com.macedonga.visor.data.glasses.connection.countryCode
import com.macedonga.visor.data.glasses.connection.createSoftAp
import com.macedonga.visor.data.glasses.connection.decodeDeviceStatePush
import com.macedonga.visor.data.glasses.connection.isDeviceStateType
import com.macedonga.visor.data.glasses.connection.joinGlasses
import com.macedonga.visor.data.glasses.connection.lanSocketFactory
import com.macedonga.visor.data.glasses.connection.parseSoftApInfo
import com.macedonga.visor.data.glasses.connection.phoneWifiMhz
import com.macedonga.visor.data.glasses.connection.radioTakesTurns
import com.macedonga.visor.data.glasses.connection.subscribeStatus
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.media.sizeWords
import com.macedonga.visor.data.proto.meta.media.stream.proto.CodecConfigurationUpdateRequest
import com.macedonga.visor.data.proto.meta.media.stream.proto.ConfigureAudioStreamResponse
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest.Action.CONTROL_STREAM_ACTION_START
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest.Action.CONTROL_STREAM_ACTION_STOP
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamStopped
import com.macedonga.visor.data.proto.meta.media.stream.proto.SupportedConfiguration
import com.macedonga.visor.data.proto.meta.media.stream.proto.SystemHealthEvent
import com.macedonga.visor.data.proto.meta.media.stream.proto.VideoConfig
import com.macedonga.visor.data.proto.meta.media.stream.proto.audioConfig
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.media.LADDER
import com.macedonga.visor.domain.model.media.LivePhase
import com.macedonga.visor.domain.model.media.LiveProblem
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.LiveStatus
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.StreamHealth
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.media.VideoSize
import com.macedonga.visor.domain.model.media.nalTypes
import com.macedonga.visor.domain.repository.media.LiveRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.util.lanReachable
import com.macedonga.visor.util.localNetworkAllowed
import com.macedonga.visor.util.phoneWifiSsid
import com.macedonga.visor.util.wifiDirectAllowed
import com.macedonga.visor.util.wifiIsOn
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks the glasses for their camera over svc51350, the way the Meta app's media stream client does:
 * start the glasses-side app on svc28, then SessionSettings, ConfigureVideoStreamRequest and a
 * ControlStreamRequest START on one channel. Every step and every answer goes to [notes].
 *
 * Over Wi-Fi the same messages run on a second session, on the phone's Wi-Fi Direct group, the glasses' own
 * network, or a shared Wi-Fi network; Bluetooth is paused until the stream stops.
 */
class DefaultLiveRepository(
    private val context: Context,
    private val connection: DefaultGlassesRepository,
    override val receiver: DefaultLiveFrameRepository,
    private val store: DefaultOwnedPairsRepository,
    private val hosts: SessionHostFactory,
    private val meter: LinkMeter,
    override val outputs: DefaultLiveOutputRepository,
    private val lastFrequency: LastFrequency,
    private val networks: DefaultWifiNetworkRepository? = null,
    scopes: CoroutineScopes,
    private val ioDispatcher: CoroutineDispatcher,
) : LiveRepository {
    private val streamProto = StreamProto()

    private val snApp = SnApp()

    private val scope = scopes.default("LiveStream")

    private val _running = MutableStateFlow(false)
    override val running: StateFlow<Boolean> = _running.asStateFlow()

    /** The Live or [overWifi] has the glasses on Wi-Fi; another session would end it. */
    val usingWifi: Boolean get() = _running.value || lent.get() || wifi != null

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    override val decodedSize = MutableStateFlow<VideoSize?>(null)

    override val skipped = MutableStateFlow(0)

    override val shownFps = MutableStateFlow(0)

    override val waitMs = MutableStateFlow(0L)

    /** Bumped at every start and size change, so the decoder is rebuilt for the size asked for. */
    private val _generation = MutableStateFlow(0)
    override val generation: StateFlow<Int> = _generation.asStateFlow()

    private val _status = MutableStateFlow(LiveStatus())
    override val status: StateFlow<LiveStatus> = _status.asStateFlow()

    /** When the first frame of this Live came, by the wall clock; 0 before. Restarts do not reset it. */
    private val _since = MutableStateFlow(0L)
    override val since: StateFlow<Long> = _since.asStateFlow()

    /** The glasses' device state while streaming: Bluetooth's at the start, then what they push over Wi-Fi. */
    private val _device = MutableStateFlow<DeviceState?>(null)
    override val device: StateFlow<DeviceState?> = _device.asStateFlow()

    /** What the stream is asked to be right now, and whether Visor picks it. */
    private val _rung = MutableStateFlow<Rung?>(null)
    override val rung: StateFlow<Rung?> = _rung.asStateFlow()
    private val _auto = MutableStateFlow(true)
    override val auto: StateFlow<Boolean> = _auto.asStateFlow()

    private val pilot = QualityPilot()

    /** Heat and battery as the stream itself reports them, for when svc28 says nothing over Wi-Fi. */
    private val _health = MutableStateFlow(StreamHealth())
    override val health: StateFlow<StreamHealth> = _health.asStateFlow()

    /** Why the glasses stopped the camera on their own, as ControlStreamStopped gives it. */
    private val _stopped = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    override val stopped: SharedFlow<Long> = _stopped.asSharedFlow()

    /** The Wi-Fi session while the Live runs on one: the assistant moves onto it, since Bluetooth is paused. */
    private val _wifiSession = MutableStateFlow<DataXConnection?>(null)
    val wifiSession: StateFlow<DataXConnection?> = _wifiSession.asStateFlow()

    // What the glasses send on the Wi-Fi session, for work run there with overWifi.
    private val _wifiData = MutableSharedFlow<ServiceData>(extraBufferCapacity = 256)
    val wifiData: SharedFlow<ServiceData> = _wifiData.asSharedFlow()

    // The DataX error statuses the glasses answer on the Wi-Fi session.
    private val _wifiErrors = MutableSharedFlow<DataXError>(extraBufferCapacity = 16)
    val wifiErrors: SharedFlow<DataXError> = _wifiErrors.asSharedFlow()

    /** The Wi-Fi session's link dropped, or the glasses stopped answering on it. */
    private val _wifiLost = MutableStateFlow(false)
    val wifiLost: StateFlow<Boolean> = _wifiLost.asStateFlow()

    /** The picture now as a JPEG, decoded from the replay ring; null when no Live runs. */
    suspend fun frameNow(): ByteArray? = if (_running.value) outputs.replay.lastPicture()?.let { it.grabJpeg(quality = 88) } else null

    // The glasses' own ceiling, from their SupportedConfiguration: 0 LOW, 1 MEDIUM, 2 HIGH.
    @Volatile
    private var supported: Int? = null

    @Volatile
    override var requested: StreamQuality = StreamQuality.LOW
        private set

    private val answers = ConcurrentHashMap<Int, CompletableDeferred<ConfigureAudioStreamResponse>>()
    private var startAnswer: CompletableDeferred<Int>? = null
    private var hosted: SoftApAsk? = null
    private var onGlassesNetwork = false
    private var onLanNetwork = false
    private var activeWifi = LiveWifi.DIRECT
    private var activeSsid = ""
    private var glassesNetwork: GlassesNetwork? = null
    // Restarts of this stream on the phone's group or LAN: two make the glasses' own network worth a try.
    private var groupStalls = 0
    private val _suggestGlassesHost = MutableStateFlow(false)
    override val suggestGlassesHost: StateFlow<Boolean> = _suggestGlassesHost.asStateFlow()
    private val nonce = AtomicInteger(1)
    private var job: Job? = null
    private val restartLock = Mutex()
    // Held by one overWifi at a time.
    private val lent = AtomicBoolean(false)
    private var lastConfig: VideoConfig? = null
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
    )

    // What the user asked for, kept so the watchdog can start the same stream again.
    private var params: Params? = null

    @Volatile
    private var wanted = false
    private var watchdog: Job? = null
    private var startedAt = 0L

    private var stopping: Job? = null

    @Volatile
    private var tearingDown = false

    // The Wi-Fi keepalive: the phone is otherwise silent once the stream runs.
    private var keepalive: Job? = null

    @Volatile
    private var keepaliveAnsweredAt = 0L

    // When the Wi-Fi session last produced a DataX message of any service.
    @Volatile
    private var messageAt = 0L

    // A restart that has not brought video back yet, and how many were tried in a row.
    @Volatile
    private var recovering = false
    private var attempts = 0

    // When START last went out. A restart is judged from here: rejoining Wi-Fi alone can take half a minute.
    @Volatile
    private var commandedAt = 0L

    // The Wi-Fi session while the stream runs on one, with what it took to bring it up.
    @Volatile
    private var wifi: SessionHost? = null
    @Volatile
    private var wifiReady = false
    private var wifiEvents: Job? = null
    private var group: PhoneGroup? = null
    private var groupBand = BAND_AUTO

    // Services heard on this Wi-Fi session outside the known ones, logged once each.
    private val heard = ConcurrentHashMap.newKeySet<Int>()

    init {
        // Nothing reads live.hevc; free its space.
        scope.launch(ioDispatcher) { File(context.filesDir, "live.hevc").delete() }
        scope.launch {
            receiver.control.collect { message ->
                runCatching { onControl(message) }.onFailure { say("Could not read type ${message.info.messageType}: ${it.message}") }
            }
        }
        scope.launch { receiver.frames.collect(outputs::onVideo) }
        scope.launch { receiver.codecConfig.collect { if (it != null) outputs.onConfig(it) } }
        scope.launch { receiver.videoCodec.filterNotNull().collect { say("Video codec: ${it.label}") } }
        scope.launch { receiver.audio.collect(outputs::onAudio) }
        scope.launch { receiver.aac.collect { if (it != null) outputs.onAudioFormat(it) } }
        scope.launch {
            connection.serviceData.collect { data ->
                runCatching<Unit> {
                    when {
                        data.serviceId == SVC_STATUS && data.messageType == SnApp.MT_START_APP_RESPONSE -> startAnswer?.complete(CompanionDeviceStartAppResponse.parseFrom(data.payload).errorCodeValue)
                        data.serviceId == SVC_ATC && data.messageType == MT_SOFT_AP_INFO -> hosted?.let { ask ->
                            ask.answer.complete(data.payload.parseSoftApInfo(ask.ssid, ask.password))
                        }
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
            _status.value = LiveStatus(LivePhase.FAILED, LiveProblem.WIFI_BUSY)
            return
        }
        val p = Params(app, session, quality, bitrate, frameRate, overWifi, groupBand, auto, liveAi, wifi, wifiSsid, wifiPassword, wifiOpen)
        params = p
        groupStalls = 0
        _suggestGlassesHost.value = false
        _auto.value = auto
        pilot.reset(System.currentTimeMillis())
        _rung.value = Rung(quality, bitrate, frameRate)
        _device.value = connection.state.value.deviceState
        _health.value = StreamHealth()
        _status.value = LiveStatus(LivePhase.WIFI)
        _since.value = 0
        supported = null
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
        val reuse = p.overWifi && wifi != null && !_wifiLost.value && activeWifi == p.wifi && when (p.wifi) {
            LiveWifi.DIRECT -> groupBand == p.groupBand
            LiveWifi.GLASSES -> true
            LiveWifi.NETWORK -> activeSsid.isNotEmpty() && (p.wifiSsid.isBlank() || activeSsid == p.wifiSsid.trim())
        }
        if (!reuse && wifi != null) tearDownWifi()
        if (!reuse && connection.state.value.link != LinkState.READY) {
            say("Not connected.")
            fail(LiveProblem.NOT_CONNECTED)
            return
        }
        // Charging folded means docked in the case, and there the glasses keep the camera off. Open, it is a cable.
        if (!reuse && inCase()) {
            say("Charging in the case: the glasses keep the camera off there.")
            fail(LiveProblem.IN_CASE)
            return
        }
        _running.value = true
        receiver.reset()
        decodedSize.value = null
        requested = _rung.value?.quality ?: p.quality
        skipped.value = 0
        _generation.value += 1
        _wifiLost.value = false

        if (reuse) {
            say("Still on Wi-Fi from the last stream")
        } else if (p.overWifi) {
            val up = when (p.wifi) {
                LiveWifi.DIRECT -> bringUpWifi(p.groupBand, live = true)
                LiveWifi.GLASSES -> bringUpGlassesNetwork()
                LiveWifi.NETWORK -> bringUpLanNetwork(p.wifiSsid.trim(), p.wifiPassword, p.wifiOpen)
            }
            if (!up) {
                finish()
                return
            }
        }
        // A Wi-Fi session has not subscribed to anything yet; the Meta app does this before it starts an app.
        wifi?.submit { it.subscribeStatus(null) }
        phase(LivePhase.CAMERA)

        say("Starting ${p.app.label} (app ${p.app.id}) on the glasses")
        val started = CompletableDeferred<Int>().also { startAnswer = it }
        send { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, snApp.app(p.app.id)) }
        val code = withTimeoutOrNull(APP_START_MS) { started.await() }
        say(if (code == null) "No answer from the app manager in ${APP_START_MS / 1000} s, going on" else "App manager: ${snApp.words(code)}")

        say("Session settings: ${p.session.label}")
        send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.SESSION_SETTINGS, streamProto.sessionSettings(p.session.id, 30, 600, bypassDonCheck = true, allowOcr = p.liveAi)) }

        // A restart asks for what the pilot had reached, not what the stream began with.
        val r = _rung.value ?: Rung(p.quality, p.bitrate, p.frameRate)
        var configured = configure(r, if (p.liveAi) 0 else 1)
        say("Configure video ${r.words}: ${configured.words()}")
        // Too much for these glasses: the pilot walks down until they take one.
        while (p.auto && configured != null && configured.error.code != 0) {
            val next = pilot.refused(System.currentTimeMillis()) ?: break
            _rung.value = next
            requested = next.quality
            configured = configure(next)
            say("Configure video ${next.words}: ${configured.words()}")
        }

        // The glasses' microphones, as the Meta app asks for them: 48 kHz stereo AAC-LC. Live AI hears on svc15 instead.
        val audio = ask(DefaultLiveFrameRepository.CONFIGURE_AUDIO_STREAM_REQUEST) { streamProto.configureAudio(it, LIVE_AUDIO, enabled = !p.liveAi) }
        say("Configure audio ${if (p.liveAi) "off" else "48 kHz stereo AAC"}: ${audio.words()}")

        val control = ask(DefaultLiveFrameRepository.CONTROL_STREAM_REQUEST) { streamProto.controlStream(it, CONTROL_STREAM_ACTION_START) }
        commandedAt = System.currentTimeMillis()
        say("Start: ${control.words()}")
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
            if (last > startedAt && _status.value.phase != LivePhase.RUNNING && now - last < 2_000) {
                _status.value = LiveStatus(LivePhase.RUNNING)
                if (_since.value == 0L) _since.value = now
            }
            if (params?.auto == true && _status.value.phase == LivePhase.RUNNING && job?.isActive != true) steer(now)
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
                _wifiLost.value -> "the Wi-Fi link dropped"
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
            _status.value = LiveStatus(LivePhase.RESTARTING)
            recovering = true
            restart()
        }
    }

    /** One second of the pilot: a new rung goes to the glasses as a configure, as the Meta app changes bitrate. */
    private fun steer(now: Long) {
        val holdSize = outputs.recording.value != null || outputs.broadcast.running
        val next = pilot.step(now, receiver.stats.value, _device.value?.thermal?.health ?: _health.value.thermal, supported, holdSize) ?: return
        val before = _rung.value
        _rung.value = next
        if (before?.quality != next.quality) {
            requested = next.quality
            _generation.value += 1
        }
        scope.launch {
            // A stall can tear the session down first; the restart asks for the new rung itself.
            if (noSession) return@launch
            val answer = configure(next)
            say("Quality to ${next.words}: ${answer.words()}")
        }
    }

    private suspend fun configure(r: Rung, iFrameInterval: Int = 1): ConfigureAudioStreamResponse? {
        val config = streamProto.hevcVideo(width = r.quality.width, height = r.quality.height, bitrate = r.bitrate, frameRate = r.frameRate, iFrameInterval = iFrameInterval)
        lastConfig = config
        return ask(DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_REQUEST) { streamProto.configureVideo(it, config) }
    }

    private fun fail(problem: LiveProblem) {
        // A start that fails outside a restart is not retried.
        if (_status.value.phase != LivePhase.RESTARTING) watchdog?.cancel()
        // Whatever broke, glasses put in the case while it was starting will not go on.
        _status.value = LiveStatus(LivePhase.FAILED, if (inCase()) LiveProblem.IN_CASE else problem)
    }

    private fun phase(p: LivePhase) {
        if (_status.value.phase != LivePhase.RESTARTING) _status.value = LiveStatus(p)
    }

    private fun failUnlessRestarting(problem: LiveProblem) {
        if (_status.value.phase != LivePhase.RESTARTING) fail(problem)
    }

    private fun inCase() = connection.state.value.deviceState?.let { it.battery?.charging == true && it.hinge != "OPEN" } == true

    // A Wi-Fi stream between sessions: its stream went with the old one, and Bluetooth has none (it answers 0xc001).
    private val noSession: Boolean get() = params?.overWifi == true && wifi == null

    /** Which layer went quiet: the link, the DataX messages on it, or only the video. */
    private fun stallWords(now: Long): String {
        if (params?.overWifi != true) return ""
        fun ago(t: Long) = if (t == 0L) "never" else "${(now - t) / 1000} s ago"
        return "Last bytes on the Wi-Fi link ${ago(meter.lastRxAt)}, last message ${ago(messageAt)}, " +
            "last keepalive answer ${ago(keepaliveAnsweredAt)}, last frame ${ago(receiver.lastFrameAt)}"
    }

    private suspend fun restart() {
        restartLock.withLock {
            val p = params ?: return
            job?.cancelAndJoin()
            tearDownWifi()
            if (connection.state.value.link != LinkState.READY) {
                withTimeoutOrNull(30_000) { connection.state.first { it.link == LinkState.READY } }
                    ?: return say("Bluetooth did not come back; trying again shortly")
            }
            if (!wanted) return
            job = scope.launch { run(p) }
        }
    }

    override fun stop() {
        // Once is enough: a second call while the first tears down, or after, does nothing.
        if (stopping?.isActive == true || (!wanted && !_running.value)) return
        wanted = false
        watchdog?.cancel()
        _status.value = LiveStatus()
        outputs.onStreamEnded()
        stopping = scope.launch {
            job?.cancelAndJoin()
            if (wifi != null || (!noSession && connection.state.value.link == LinkState.READY)) {
                val answer = ask(DefaultLiveFrameRepository.CONTROL_STREAM_REQUEST) { streamProto.controlStream(it, CONTROL_STREAM_ACTION_STOP) }
                say("Stop: ${answer.words()}")
            }
            finish()
        }
    }

    /** Wi-Fi goes at once, so the Bluetooth session is back as soon as the Live ends. */
    private suspend fun finish() {
        tearDownWifi()
        _running.value = false
        val stats = receiver.stats.value
        say("Stopped after ${stats.frames} frames, ${stats.bytes.sizeWords()}")
    }

    /** Put the glasses on this phone's Wi-Fi Direct group and open a session there. False if it did not work; only [live] sets the status. */
    private suspend fun bringUpWifi(band: Int, live: Boolean): Boolean {
        when {
            !context.wifiIsOn() -> return false.also { say("Turn on Wi-Fi first"); if (live) fail(LiveProblem.WIFI_OFF) }
            !context.wifiDirectAllowed() -> return false.also { say("Allow Wi-Fi Direct first"); if (live) fail(LiveProblem.WIFI_DIRECT_DENIED) }
        }
        val (target, bundle) = keyed(live) ?: return false
        return try {
            val g = PhoneGroup(context, lastFrequency).also { group = it }
            say("Starting Wi-Fi Direct")
            val mhz = g.create(band)
            groupBand = band
            say("The phone's group is up on $mhz MHz")
            val own = context.phoneWifiMhz()
            if (context.radioTakesTurns(own, mhz)) say("The phone's own Wi-Fi is on $own MHz: its radio takes turns between that and the group")
            var result: JoinResult? = null
            // Fresh out of a group, or of a Wi-Fi firmware restart, they answer INTERNAL_ERROR for up to half a minute.
            for (attempt in 1..JOIN_TRIES) {
                if (attempt > 1) delay(4_000)
                say("Asking the glasses to join ${g.ssid}" + if (attempt > 1) " (try $attempt)" else "")
                val r = connection.joinGlasses(g.ssid, g.passphrase, BW_20MHZ, 45_000)
                if (r == null) {
                    say("The glasses did not answer the Wi-Fi join")
                    break
                }
                if (r.ok) {
                    result = r
                    break
                }
                say("The glasses could not join Wi-Fi Direct (${r.statusName})")
            }
            if (result == null) {
                if (live) failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            activeWifi = LiveWifi.DIRECT
            activeSsid = ""
            say("The glasses joined at ${result.address}:${result.port}")
            if (live) phase(LivePhase.GLASSES)
            openWifiSession(target, bundle, checkNotNull(result.address), result.port, live = live)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi Direct: ${unavailable.message}")
            if (live) failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        }
    }

    /** The glasses connected now and their key, or null once the reason is shown. */
    private suspend fun keyed(live: Boolean): Pair<GlassesTarget, IdentityBundle>? {
        val target = connection.state.value.target
        if (target == null) {
            if (live) fail(LiveProblem.NOT_CONNECTED)
            return null
        }
        val bundle = withContext(ioDispatcher) { store.load(target.serial) }
        if (bundle == null) {
            say("These glasses have no key on this phone")
            if (live) fail(LiveProblem.NO_KEY)
            return null
        }
        return target to bundle
    }

    /**
     * The glasses host the network and the phone joins it: their own 2.4 GHz network at 20 MHz, where they keep the
     * width they are asked for. Android asks the person to allow the join. False if it did not work.
     */
    private suspend fun bringUpGlassesNetwork(): Boolean {
        when {
            !context.wifiIsOn() -> return false.also { say("Turn on Wi-Fi first"); fail(LiveProblem.WIFI_OFF) }
            !context.localNetworkAllowed() -> return false.also { say("Allow local network access first"); fail(LiveProblem.LOCAL_NETWORK_DENIED) }
        }
        val (target, bundle) = keyed(live = true) ?: return false
        val ssid = "Visor-%04x".format(SecureRandom().nextInt(0x10000))
        val password = PhoneGroup.randomPassword()
        return try {
            val answer = CompletableDeferred<SoftApInfo>().also { hosted = SoftApAsk(it, ssid, password) }
            connection.submit { it.createSoftAp(ssid, password, context.countryCode()) }
            say("Asking the glasses to host a network")
            val info = withTimeoutOrNull(30_000) { answer.await() }
            if (info == null) {
                say("The glasses did not answer")
                failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            if (!info.ok) {
                say("The glasses could not host a network (${info.statusName})")
                failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            onGlassesNetwork = true
            activeWifi = LiveWifi.GLASSES
            activeSsid = ""
            say("The glasses host ${info.ssid} at ${info.address}:${info.port}; joining it")
            val net = GlassesNetwork(context).also { glassesNetwork = it }
            val network = net.join(info.ssid, info.password)
            // A VPN that apps may not bypass refuses every socket on another network.
            runCatching { network.socketFactory.createSocket().close() }.exceptionOrNull()?.let { refused ->
                say("A VPN on this phone keeps Visor off the glasses' network (${refused.message})")
                fail(LiveProblem.VPN)
                return false
            }
            say("The phone is on the glasses' network")
            phase(LivePhase.GLASSES)
            openWifiSession(target, bundle, checkNotNull(info.address), info.port, network.socketFactory, live = true)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi: ${unavailable.message}")
            failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        } finally {
            hosted = null
        }
    }

    /**
     * Put the glasses on a regular Wi-Fi network (LAN/WAN) and open a session directly to their address, leaving the
     * phone on its own network. Uses configured credentials, or looks up the phone's Wi-Fi in the glasses' saved list.
     */
    private suspend fun bringUpLanNetwork(configuredSsid: String, configuredPassword: String, open: Boolean): Boolean {
        when {
            !context.lanReachable() -> return false.also { say("Turn on Wi-Fi first"); fail(LiveProblem.WIFI_OFF) }
            !context.localNetworkAllowed() -> return false.also { say("Allow local network access first"); fail(LiveProblem.LOCAL_NETWORK_DENIED) }
        }
        val (target, bundle) = keyed(live = true) ?: return false
        val phoneSsid = context.phoneWifiSsid()
        val ssid = configuredSsid.ifEmpty { phoneSsid.orEmpty() }
        if (ssid.isEmpty()) {
            say("No Wi-Fi network configured for LAN streaming (and Android did not report the phone's Wi-Fi)")
            fail(LiveProblem.NO_NETWORK)
            return false
        }
        val passphrase = when {
            configuredSsid.isNotEmpty() && open -> ""
            configuredSsid.isNotEmpty() && configuredPassword.isNotEmpty() -> configuredPassword
            else -> {
                say("Reading the saved password for $ssid from the glasses")
                networks?.keyOf(ssid) ?: run {
                    say("No password for $ssid: enter it in Live view settings")
                    fail(LiveProblem.NO_NETWORK)
                    return false
                }
            }
        }
        val ownMhz = context.phoneWifiMhz()
        if (ownMhz >= 4900 && (phoneSsid == null || phoneSsid == ssid)) {
            say("The phone's Wi-Fi is on $ownMhz MHz; 5 GHz channels 80 MHz wide can stall the glasses' Wi-Fi")
        }
        var result: JoinResult? = null
        var failures = 0
        for (attempt in 1..JOIN_TRIES) {
            if (attempt > 1) delay(4_000)
            say("Asking the glasses to join $ssid" + if (attempt > 1) " (try $attempt)" else "")
            val r = connection.joinGlasses(ssid, passphrase, BW_UNSPECIFIED, 45_000)
            if (r == null) {
                say("The glasses did not answer the Wi-Fi join")
                break
            }
            if (r.ok) {
                result = r
                break
            }
            say("The glasses could not join $ssid (${r.statusName})")
            // Transient Wi-Fi restarts (INTERNAL_ERROR/BUSY) recover over ~30 s; other join failures give up sooner.
            if (!r.retryable) break
            if (!r.transient && ++failures >= LAN_JOIN_TRIES) break
        }
        if (result == null) {
            failUnlessRestarting(LiveProblem.JOIN_FAILED)
            return false
        }
        onLanNetwork = true
        activeWifi = LiveWifi.NETWORK
        activeSsid = ssid
        val address = checkNotNull(result.address)
        say("The glasses joined $ssid at $address:${result.port}")
        phase(LivePhase.GLASSES)
        return openWifiSession(target, bundle, address, result.port, context.lanSocketFactory(), live = true)
    }

    override fun useGlassesHost() {
        val p = params ?: return
        if (!p.overWifi || p.wifi == LiveWifi.GLASSES) return
        params = p.copy(wifi = LiveWifi.GLASSES)
        _suggestGlassesHost.value = false
        say("Switching to the glasses' own network")
        if (wanted) scope.launch {
            _status.value = LiveStatus(LivePhase.RESTARTING)
            restart()
        }
    }

    /** A session with the glasses at [address]:[port] over Wi-Fi, its socket from [sockets] when given. */
    private suspend fun openWifiSession(
        target: GlassesTarget,
        bundle: IdentityBundle,
        address: String,
        port: Int,
        sockets: SocketFactory? = null,
        live: Boolean,
    ): Boolean {
        heard.clear()
        val host = hosts.create(GlassesTarget(GlassesLink.Wifi(address, port, sockets), target.serial), bundle)
        val ready = CompletableDeferred<Boolean>()
        // Connect first and let go of Bluetooth after: the window to connect is short.
        host.start(scope)
        wifiEvents = scope.launch {
            host.events.collect { event ->
                when (event) {
                    is LinkStateChanged -> when (event.state) {
                        LinkState.READY -> ready.complete(true)
                        LinkState.LOST, LinkState.DISCONNECTED -> if (!tearingDown) {
                            if (ready.isCompleted) {
                                say("The Wi-Fi link dropped" + if (event.reason.isNotBlank()) ": ${event.reason}" else "")
                                _wifiLost.value = true
                            } else if (event.reason.isNotBlank()) {
                                say("Wi-Fi connect: ${event.reason}")
                            }
                        }
                        else -> Unit
                    }
                    is ServiceData -> {
                        messageAt = System.currentTimeMillis()
                        _wifiData.tryEmit(event)
                        onWifiMessage(event)
                    }
                    is ProtocolError -> say("Wi-Fi: ${event.detail}")
                    is DataXError -> _wifiErrors.tryEmit(event)
                    else -> Unit
                }
            }
        }
        wifi = host
        wifiReady = false
        connection.pause(if (live) "Paused while the live view runs over Wi-Fi" else "Paused while a transfer runs over Wi-Fi")
        return if (withTimeoutOrNull(45_000) { ready.await() } != true) {
            say("The glasses did not open a session over Wi-Fi")
            if (live) failUnlessRestarting(LiveProblem.SESSION_FAILED)
            false
        } else {
            wifiReady = true
            say("Connected over Wi-Fi")
            keepalive = scope.launch { keepAlive(host) }
            host.submit { _wifiSession.value = it }
            true
        }
    }

    private fun onWifiMessage(event: ServiceData) {
        when {
            event.serviceId == SVC_MEDIA_STREAMING_CONTROL -> Unit
            event.serviceId == SVC_PEER_BUILD_INFO && event.messageType == MT_PEER_DEVICE_INFO ->
                keepaliveAnsweredAt = System.currentTimeMillis()
            event.serviceId == SVC_STATUS && event.messageType == SnApp.MT_START_APP_RESPONSE ->
                startAnswer?.complete(CompanionDeviceStartAppResponse.parseFrom(event.payload).errorCodeValue)
            event.serviceId == SVC_STATUS && event.messageType.isDeviceStateType() -> runCatching {
                val display = (connection.state.value.buildInfo?.build).isDisplayBuild()
                _device.update { event.payload.decodeDeviceStatePush(display, it ?: DeviceState()) }
            }
            // Airship, whose receiver reports for itself; everything else goes in the log, once per service.
            event.serviceId == SVC_STATUS || event.serviceId == SVC_AIRSHIP -> Unit
            // The Display's screencast, which reads its own.
            event.serviceId == SVC_HN_SCREENCAST || event.serviceId == SVC_HN_SCREENCAST_MANAGER -> Unit
            else -> if (heard.add(event.serviceId)) {
                say(
                    "Wi-Fi: service ${event.serviceId} type ${event.messageType}, ${event.payload.size} bytes " +
                        event.payload.toHexString(0, minOf(16, event.payload.size)),
                )
            }
        }
    }

    /**
     * Every 2 s, the empty svc100 announce the glasses always answer with their device info. It keeps
     * traffic flowing from the phone, and an answer missing for 8 s means the session is dead.
     */
    private suspend fun keepAlive(host: SessionHost) {
        keepaliveAnsweredAt = 0
        val since = System.currentTimeMillis()
        var told = false
        while (wifi === host) {
            host.submit { it.sendOnService(SVC_PEER_BUILD_INFO, MT_PEER_GET_INFO, ByteArray(0)) }
            delay(2_000)
            val answered = keepaliveAnsweredAt
            val now = System.currentTimeMillis()
            when {
                // Only an answer that stops counts; a session that never answered may simply not host svc100.
                answered > 0 && now - answered > 8_000 && !_wifiLost.value && wifi === host -> {
                    say("The glasses stopped answering over Wi-Fi (${(now - answered) / 1000} s)")
                    _wifiLost.value = true
                }
                answered == 0L && now - since > 8_000 && !told -> {
                    say("svc100 does not answer over Wi-Fi; the keepalive only sends")
                    told = true
                }
            }
        }
    }

    // Not cancellable: stopped halfway, it would leave Bluetooth paused.
    private suspend fun tearDownWifi() = withContext(NonCancellable) {
        keepalive?.cancel()
        keepalive = null
        tearingDown = true
        val hadSession = wifiReady
        wifiReady = false
        _wifiSession.value = null
        val host = wifi
        wifi = null
        var sentLeave = false
        if (host != null) {
            // Leave the network, or close their own, so the next join finds their Wi-Fi free.
            if (hadSession && !_wifiLost.value) {
                val leave = if (onGlassesNetwork) MT_DESTROY_SOFT_AP else MT_LEAVE_ACCESS_POINT
                host.submit { runSuspendCatching { it.sendOnService(SVC_ATC, leave, ByteArray(0)) } }
                sentLeave = true
                delay(300)
            }
            host.stop()
            wifiEvents?.cancel()
            wifiEvents = null
        }
        group?.remove()
        group = null
        glassesNetwork?.leave()
        glassesNetwork = null
        if (host != null) {
            connection.resume()
            say("Back on Bluetooth")
        }
        // Over Wi-Fi they may not have heard it; ask over Bluetooth so they do not stay stuck on the AP.
        when {
            onGlassesNetwork -> connection.submit { runSuspendCatching { it.sendOnService(SVC_ATC, MT_DESTROY_SOFT_AP, ByteArray(0)) } }
            onLanNetwork && !sentLeave -> connection.submit { runSuspendCatching { it.sendOnService(SVC_ATC, MT_LEAVE_ACCESS_POINT, ByteArray(0)) } }
        }
        onGlassesNetwork = false
        onLanNetwork = false
        activeWifi = LiveWifi.DIRECT
        activeSsid = ""
        tearingDown = false
    }

    override fun requestKeyframe() {
        val config = lastConfig ?: return
        val now = System.currentTimeMillis()
        if (!_running.value || noSession || now - keyframeAskedAt < 2_000) return
        keyframeAskedAt = now
        scope.launch {
            val answer = ask(DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_REQUEST) { streamProto.configureVideo(it, config) }
            say("No keyframe for a while; configured again: ${answer.words()}")
        }
    }

    override suspend fun capturePhoto(): ByteArray? {
        if (!_running.value || noSession) return null
        return coroutineScope {
            val photo = async(start = CoroutineStart.UNDISPATCHED) { receiver.photos.first() }
            send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.USER_EVENT_NOTIFICATION, streamProto.requestPhotoCapture()) }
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
        if (_running.value || job?.isActive == true || watchdog?.isActive == true || wifi != null || !lent.compareAndSet(false, true)) {
            return "Wi-Fi to the glasses is in use"
        }
        return try {
            _wifiLost.value = false
            if (!bringUpWifi(BAND_2GHZ, live = false)) return "Wi-Fi Direct did not come up"
            val mux = withTimeoutOrNull(10_000) { wifiSession.first { it != null } } ?: return "no session over Wi-Fi"
            work(mux)
        } finally {
            tearDownWifi()
            lent.set(false)
        }
    }

    override fun note(text: String) = say(text)

    /** Run on the Wi-Fi session while there is one, else on Bluetooth. */
    private fun send(work: suspend (DataXConnection) -> Unit) {
        val host = wifi
        if (host != null) host.submit(work) else connection.submit(work)
    }

    private suspend fun ask(type: Int, body: (Int) -> ByteArray): ConfigureAudioStreamResponse? {
        val n = nonce.getAndIncrement()
        val answer = CompletableDeferred<ConfigureAudioStreamResponse>().also { answers[n] = it }
        send { it.sendOnService(SVC_MEDIA_STREAMING_CONTROL, type, body(n)) }
        return withTimeoutOrNull(ANSWER_MS) { answer.await() }.also { answers.remove(n) }
    }

    private fun onControl(message: DataXMessage) {
        val type = message.info.messageType
        when (type) {
            DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_RESPONSE, DefaultLiveFrameRepository.CONTROL_STREAM_RESPONSE,
            DefaultLiveFrameRepository.CONFIGURE_AUDIO_STREAM_RESPONSE -> {
                val answer = ConfigureAudioStreamResponse.parseFrom(message.payload)
                answers[answer.nonce]?.complete(answer) ?: say("Answer type $type for nonce ${answer.nonce}: ${answer.words()}")
            }
            DefaultLiveFrameRepository.CONTROL_STREAM_STOPPED -> {
                val reason = ControlStreamStopped.parseFrom(message.payload).reasonValue.toLong()
                say("The glasses stopped the stream: ${streamProto.stopReasonWords(reason)}")
                _stopped.tryEmit(reason)
            }
            DefaultLiveFrameRepository.SYSTEM_HEALTH_EVENT -> {
                val h = SystemHealthEvent.parseFrom(message.payload)
                when (h.type) {
                    SystemHealthEvent.Type.Battery -> _health.update { it.copy(battery = h.level.toInt()) }
                    SystemHealthEvent.Type.Thermal -> _health.update { it.copy(thermal = streamProto.healthThermalWords(h.statusValue)) }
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

    private fun ConfigureAudioStreamResponse?.words(): String = when {
        this == null -> "no answer in ${ANSWER_MS / 1000} s"
        error.code == 0 -> "ok"
        else -> streamProto.streamErrorWords(error.code) + if (error.reason.isNotEmpty()) " (${error.reason})" else ""
    }

    private fun say(text: String) {
        _notes.tryEmit(text)
    }
}

// The answer to CreateSoftApNetwork, with the ssid and password it was asked for.
private class SoftApAsk(val answer: CompletableDeferred<SoftApInfo>, val ssid: String, val password: String)

private const val JOIN_TRIES = 8
private const val LAN_JOIN_TRIES = 3
private const val NO_VIDEO_MS = 12_000L
private const val APP_START_MS = 7_000L
private const val ANSWER_MS = 5_000L
private const val MAX_RESTARTS = 5
private const val PHOTO_WAIT_MS = 8_000L

// The audio every Live asks for: AAC-LC at 48 kHz, stereo.
internal val LIVE_AUDIO = audioConfig {
    mime = "audio/mp4a-latm"
    sampleRateHz = 48_000
    bitrateBps = 96_000
    numberOfChannels = 2
    codecProfileValue = 0
}
