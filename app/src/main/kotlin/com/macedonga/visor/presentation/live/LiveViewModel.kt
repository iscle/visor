package com.macedonga.visor.presentation.live

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayProduct
import com.macedonga.visor.domain.model.glasses.productId
import com.macedonga.visor.domain.model.media.BroadcastCodec
import com.macedonga.visor.domain.model.media.BroadcastState
import com.macedonga.visor.domain.model.media.BroadcastTarget
import com.macedonga.visor.domain.model.media.LADDER
import com.macedonga.visor.domain.model.media.LiveOverlay
import com.macedonga.visor.domain.model.media.LivePhase
import com.macedonga.visor.domain.model.media.LiveProblem
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.LiveStatus
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.media.RecordStart
import com.macedonga.visor.domain.model.media.RecordingState
import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.STOP_BATTERY_LOW
import com.macedonga.visor.domain.model.media.STOP_TEMPLES_CLOSED
import com.macedonga.visor.domain.model.media.STOP_THERMAL
import com.macedonga.visor.domain.model.media.StreamHealth
import com.macedonga.visor.domain.model.media.StreamStats
import com.macedonga.visor.domain.model.media.VideoSize
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.WifiNetworkRepository
import com.macedonga.visor.domain.repository.media.LiveRepository
import com.macedonga.visor.domain.repository.media.LiveSettingsRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.gallery.durationWords
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A word over the picture; [uri] can be opened, [glassesHost] offers the glasses' network. */
data class Notice(
    @StringRes val text: Int,
    val arg: String? = null,
    val uri: Uri? = null,
    val warning: Boolean = false,
    val glassesHost: Boolean = false,
    val icon: ImageVector? = null,
    val at: Long = System.currentTimeMillis(),
)

/** What the live screen shows. */
data class LiveUiState(
    val settings: LiveSettings,
    val status: LiveStatus,
    val running: Boolean,
    val recording: RecordingState?,
    val broadcast: BroadcastState,
    val glasses: GlassesState,
)

/** A Live that failed for want of Wi-Fi or a network, now put right. */
internal fun LiveStatus.retries(
    cur: LiveSettings,
    wifiOn: Boolean,
    lanReachable: Boolean
): Boolean = when {
    this.phase != LivePhase.FAILED -> false
    this.problem == LiveProblem.WIFI_OFF -> if (cur.wifi == LiveWifi.NETWORK) lanReachable else wifiOn
    this.problem == LiveProblem.NO_NETWORK -> cur.wifi != LiveWifi.NETWORK || (cur.wifiSsid.isNotBlank() && (cur.wifiOpen || cur.wifiPassword.isNotEmpty()))
    else -> false
}

@HiltViewModel
class LiveViewModel @Inject constructor(
    private val phone: ThisPhoneRepository,
    private val live: LiveRepository,
    private val connection: GlassesRepository,
    private val settingsRepository: LiveSettingsRepository,
    private val assistant: AssistantRepository,
    private val wifi: WifiNetworkRepository,
) : ViewModel(), LiveReadings, LiveActions {
    val state: StateFlow<LiveUiState> = uiState(
        settingsRepository.settings,
        live.status,
        live.running,
        live.outputs.recording,
        live.outputs.broadcast.state,
        connection.state,
    ) {
        LiveUiState(
            settings = settingsRepository.settings.value,
            status = live.status.value,
            running = live.running.value,
            recording = live.outputs.recording.value,
            broadcast = live.outputs.broadcast.state.value,
            glasses = connection.state.value,
        )
    }

    override val decodedSize: StateFlow<VideoSize?> = live.decodedSize
    override val settings: StateFlow<LiveSettings> = settingsRepository.settings
    override val status: StateFlow<LiveStatus> = live.status
    private val running: StateFlow<Boolean> = live.running
    val onAir: Boolean get() = live.outputs.broadcast.running
    var listening: Boolean
        get() = live.outputs.listening
        set(value) {
            live.outputs.listening = value
        }
    override val turns: StateFlow<List<TurnRecord>> = assistant.diary.turns
    override val assistantPhase: StateFlow<AssistantPhase> = assistant.phase
    override val since: StateFlow<Long> = live.since
    override val recording: StateFlow<RecordingState?> = live.outputs.recording
    override val broadcast: StateFlow<BroadcastState> = live.outputs.broadcast.state
    override val stats: StateFlow<StreamStats> = live.receiver.stats
    override val auto: StateFlow<Boolean> = live.auto
    override val rung: StateFlow<Rung?> = live.rung
    override val device: StateFlow<DeviceState?> = live.device
    override val health: StateFlow<StreamHealth> = live.health
    override val replayHeldUs: Long get() = live.outputs.replay.heldUs

    private val outputs = live.outputs

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    /** The picture, decoded as it comes. */
    fun video() = LiveVideo(live)

    // The permissions are asked once a visit; a no is not asked again each time the screen comes back.
    private var asked = false

    /**
     * The screen is in view, with the permissions it needs [allowed] or not. Opening it starts the Live, as does coming
     * back after the screen was off and it stopped. True when the screen should ask for the permissions.
     */
    fun opened(allowed: Boolean): Boolean {
        if (status.value.phase != LivePhase.IDLE || running.value) return false
        if (allowed) {
            start()
            return false
        }
        if (asked) return false
        asked = true
        return true
    }

    /** Back from the Wi-Fi panel with Wi-Fi on, or from settings after picking a network: the Live starts again. */
    fun resumed(wifiOn: Boolean, lanReachable: Boolean) {
        if (status.value.retries(settings.value, wifiOn, lanReachable)) start()
    }

    fun start() {
        live.start(settingsRepository.settings.value)
    }

    fun stop() = live.stop()

    /** The network the phone is on, when Android gives its name. */
    fun phoneNetwork(): String? = phone.wifiSsid()

    /** Saved Wi-Fi networks on Display glasses when connected, else empty. */
    suspend fun savedNetworks(): List<String> {
        val state = connection.state.value
        if (state.link != LinkState.READY || !((state.buildInfo?.build).productId()).isDisplayProduct()) return emptyList()
        return try {
            wifi.saved().orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Whether the Live has a reason to go on with nobody watching: something is being made of it. */
    fun keepsGoing(): Boolean = outputs.recording.value != null || outputs.broadcast.running

    override fun say(
        @StringRes text: Int,
        arg: String?,
        uri: String?,
        warning: Boolean,
        glassesHost: Boolean,
        icon: ImageVector?
    ) {
        _notice.value = Notice(text, arg, uri?.let(Uri::parse), warning, glassesHost, icon)
    }

    /** From now on the glasses host the Wi-Fi, and the stream running now moves there. */
    override fun useGlassesHost() {
        settingsRepository.update { it.copy(wifi = LiveWifi.GLASSES) }
        live.useGlassesHost()
        _notice.value = null
    }

    fun dismiss(notice: Notice) {
        if (_notice.value == notice) _notice.value = null
    }

    override fun toggleRecording() {
        viewModelScope.launch {
            if (outputs.recording.value != null) {
                val uri = outputs.stopRecording()
                if (uri == null) say(R.string.live_nothing_yet) else say(
                    R.string.live_saved_video,
                    uri = uri
                )
            } else when (outputs.startRecording()) {
                RecordStart.NOT_READY -> say(R.string.live_nothing_yet)
                RecordStart.FAILED -> say(R.string.live_save_failed, warning = true)
                RecordStart.STARTED -> Unit
            }
        }
    }

    override fun saveReplay() {
        viewModelScope.launch {
            val held = outputs.replay.heldUs
            val uri = try {
                outputs.saveReplay()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: Exception) {
                return@launch say(R.string.live_save_failed, warning = true)
            }
            if (uri == null) say(R.string.live_nothing_yet) else say(
                R.string.live_saved_replay,
                (held / 1000).durationWords(),
                uri
            )
        }
    }

    /** The picture on screen saved as a photo; from the replay ring when nothing is on screen. */
    fun snapshot(video: LiveVideo?) {
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            val jpeg = video?.grab()
            val uri = if (jpeg != null) outputs.savePhoto(jpeg, now) else outputs.saveFrame()
            if (uri == null) say(R.string.live_nothing_yet) else say(
                R.string.live_saved_photo,
                uri = uri
            )
        }
    }

    /** A real photo from the glasses' camera, at their capture size, while the stream goes on. */
    fun glassesPhoto() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val heic = live.capturePhoto()
            val uri = heic?.let { outputs.savePhoto(it, now, heic = true) }
            if (uri == null) say(
                R.string.live_photo_failed,
                warning = true,
                icon = VisorIcons.Camera
            ) else say(R.string.live_saved_glasses_photo, uri = uri)
        }
    }

    override fun startBroadcast() {
        val s = settingsRepository.settings.value
        val config = outputs.config ?: return say(R.string.live_nothing_yet)
        val rung = live.rung.value ?: LADDER.first()
        // H.264 needs about half as much again for the same picture.
        val bitrate = if (s.rtmpCodec == BroadcastCodec.H264) minOf(
            6_000_000,
            rung.bitrate * 3 / 2
        ) else rung.bitrate
        outputs.broadcast.start(
            BroadcastTarget(s.rtmpUrl, s.rtmpKey, s.rtmpCodec),
            config,
            rung.frameRate,
            bitrate
        ) { outputs.aac }
    }

    override fun stopBroadcast() = outputs.broadcast.stop()

    override fun update(change: (LiveSettings) -> LiveSettings) = settingsRepository.update(change)

    override fun setOverlay(overlay: LiveOverlay, on: Boolean) =
        settingsRepository.update { it.copy(overlays = if (on) it.overlays + overlay else it.overlays - overlay) }

    init {
        // Said here, not by the screen: a stop while no notice is shown still leaves its word.
        viewModelScope.launch {
            live.stopped.collect { reason ->
                when (reason) {
                    STOP_THERMAL -> say(
                        R.string.live_stopped_heat,
                        warning = true,
                        icon = VisorIcons.Heat
                    )

                    STOP_BATTERY_LOW -> say(
                        R.string.live_stopped_battery,
                        warning = true,
                        icon = VisorIcons.Battery
                    )

                    STOP_TEMPLES_CLOSED -> say(
                        R.string.live_stopped_folded,
                        warning = true,
                        icon = VisorIcons.Glasses
                    )
                }
            }
        }
        // The replay ring follows the setting, whoever changes it.
        viewModelScope.launch {
            settingsRepository.settings.collect {
                outputs.replay.windowUs = it.replaySeconds * 1_000_000L
            }
        }
        // Notices go after a few seconds, warnings after longer, a switch offer after longer still.
        viewModelScope.launch {
            notice.collectLatest { n ->
                if (n == null) return@collectLatest
                delay(if (n.glassesHost) 12_000 else if (n.warning) 6_000 else 3_500)
                dismiss(n)
            }
        }
        // A stream on the phone's group that keeps stopping: the glasses' own network may hold.
        viewModelScope.launch {
            live.suggestGlassesHost.collect {
                if (it) say(
                    R.string.live_drops,
                    warning = true,
                    glassesHost = true,
                    icon = VisorIcons.Wifi
                )
            }
        }
    }

    override fun note(text: String) = live.note(text)
}

/** What the Live's parts read. Each part collects only its own, so a fast one like [stats] recomposes only where it shows. */
interface LiveReadings {
    val settings: StateFlow<LiveSettings>
    val status: StateFlow<LiveStatus>
    val turns: StateFlow<List<TurnRecord>>
    val assistantPhase: StateFlow<AssistantPhase>
    val since: StateFlow<Long>
    val recording: StateFlow<RecordingState?>
    val broadcast: StateFlow<BroadcastState>
    val stats: StateFlow<StreamStats>
    val decodedSize: StateFlow<VideoSize?>
    val auto: StateFlow<Boolean>
    val rung: StateFlow<Rung?>
    val device: StateFlow<DeviceState?>
    val health: StateFlow<StreamHealth>
    val replayHeldUs: Long
}

/** What the Live's parts can do. */
interface LiveActions {
    fun say(
        @StringRes text: Int,
        arg: String? = null,
        uri: String? = null,
        warning: Boolean = false,
        glassesHost: Boolean = false,
        icon: ImageVector? = null
    )

    fun note(text: String)
    fun useGlassesHost()
    fun update(change: (LiveSettings) -> LiveSettings)
    fun saveReplay()
    fun toggleRecording()
    fun setOverlay(overlay: LiveOverlay, on: Boolean)
    fun startBroadcast()
    fun stopBroadcast()
}
