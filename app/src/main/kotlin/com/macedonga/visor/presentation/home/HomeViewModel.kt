package com.macedonga.visor.presentation.home

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.band.BandState
import com.macedonga.visor.domain.model.band.KnownBand
import com.macedonga.visor.domain.model.glasses.FrameStyle
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesStatus
import com.macedonga.visor.domain.model.glasses.KnownPair
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.LookState
import com.macedonga.visor.domain.model.glasses.PairSeen
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.ImportFailure
import com.macedonga.visor.domain.model.media.PhoneShot
import com.macedonga.visor.domain.repository.account.PhoneUserRepository
import com.macedonga.visor.domain.repository.band.BandRecordRepository
import com.macedonga.visor.domain.repository.band.BandRepository
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.FrameStyleRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.glasses.LePresenceRepository
import com.macedonga.visor.domain.repository.glasses.PairRepository
import com.macedonga.visor.domain.repository.media.LiveRepository
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.domain.repository.media.PhoneShotRepository
import com.macedonga.visor.domain.repository.update.StarAskRepository
import com.macedonga.visor.presentation.stage.StageDebug
import com.macedonga.visor.util.STOP_TIMEOUT_MS
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** An import as the home shows it: what was waiting when it began, how far it is, and the wait for Bluetooth after. */
sealed interface ImportShown {
    /** What was waiting when the import began; nothing without one. */
    val set: List<Capture> get() = emptyList()

    data object Idle : ImportShown
    data class Transferring(override val set: List<Capture>, val progress: Float = 0f) : ImportShown

    /** All in, still importing: held a moment before the waiting page goes. */
    data class Finished(override val set: List<Capture>) : ImportShown

    /** Over: importing drops Bluetooth on purpose, and until it is back the glasses still count as here. */
    data class Settling(override val set: List<Capture>) : ImportShown
}

/** What the home screen shows. */
data class HomeUiState(
    val glasses: GlassesState,
    val running: Boolean,
    val live: Boolean,
    val captures: List<Capture>,
    val previews: Map<String, File>,
    val problem: ImportFailure?,
    val overBluetooth: Boolean,
    val shots: List<PhoneShot>,
    val lastBattery: LastBattery?,
    val firstName: String?,
    val lastPosture: LastPosture,
    val nearby: Boolean,
    val paired: Boolean?,
    val pairs: List<KnownPair>,
    val seen: Map<String, PairSeen>,
    val looks: Map<String, FrameStyle>,
    val pictures: Map<String, Bitmap>,
    val peeking: String?,
    val currentPair: String?,
    val selectedProduct: Int?,
    val band: BandState,
    val bands: List<KnownBand>,
    val importShown: ImportShown,
    val look: FrameStyle?,
    val starDue: Boolean,
    /** The person disconnected by hand: the home waits for Connect. */
    val stoppedByUser: Boolean = false,
    /** What the debug receiver holds the stage on; null follows the glasses. */
    val forcedMood: GlassesStatus? = null,
    val forcedVariant: String? = null,
    /** Captures imported since the home last showed them. */
    val fresh: List<Capture> = emptyList(),
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recent: PhoneShotRepository,
    private val owner: PhoneUserRepository,
    private val connection: GlassesRepository,
    private val control: ConnectionControl,
    private val live: LiveRepository,
    private val media: MediaImportRepository,
    keeper: LePresenceRepository,
    private val looks: FrameStyleRepository<Bitmap>,
    private val lastSeen: LastSeenRepository,
    private val pairs: PairRepository,
    private val band: BandRepository,
    private val bands: BandRecordRepository,
    private val star: StarAskRepository,
    stageDebug: StageDebug,
) : ViewModel() {
    /** What the debug receiver holds the stage on; null follows the glasses. */
    private val forcedMood: StateFlow<GlassesStatus?> = stageDebug.mood.asStateFlow()
    private val forcedVariant: StateFlow<String?> = stageDebug.variant.asStateFlow()

    fun connect() = control.start()

    // Whether Bluetooth is allowed, while the home is in view; null when it is not.
    private val inView = MutableStateFlow<Boolean?>(null)

    /** The home is in view, with Bluetooth [allowed] or not; also after an answer to the ask. */
    fun shown(allowed: Boolean) {
        inView.value = allowed
    }

    fun hidden() {
        inView.value = null
    }

    /** The LE link is up: the glasses are right here, whatever RFCOMM says. */
    val nearby = keeper.connected

    /** Null until the store has been read. */
    private val paired: StateFlow<Boolean?> = pairs.saved.map { it?.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), pairs.saved.value?.isNotEmpty())
    private val _shots = MutableStateFlow<List<PhoneShot>>(emptyList())
    private val shots: StateFlow<List<PhoneShot>> = _shots.asStateFlow()
    private val _firstName = MutableStateFlow<String?>(null)
    private val firstName: StateFlow<String?> = _firstName.asStateFlow()
    private val _importShown = MutableStateFlow<ImportShown>(ImportShown.Idle)
    private val importShown: StateFlow<ImportShown> = _importShown.asStateFlow()

    val state: StateFlow<HomeUiState> = uiState(
        connection.state,
        connection.running,
        live.running,
        media.captures,
        media.previews,
        media.problem,
        media.overBluetooth,
        shots,
        lastSeen.battery,
        firstName,
        lastSeen.posture,
        nearby,
        paired,
        pairs.shown,
        lastSeen.seen,
        looks.all,
        looks.pictures,
        pairs.peeking,
        connection.pairSerial,
        lastSeen.product,
        band.state,
        bands.known,
        importShown,
        looks.look,
        star.due,
        control.stoppedByUser,
        forcedMood,
        forcedVariant,
        media.fresh,
    ) {
        HomeUiState(
            glasses = connection.state.value,
            running = connection.running.value,
            live = live.running.value,
            captures = media.captures.value,
            previews = media.previews.value,
            problem = media.problem.value,
            overBluetooth = media.overBluetooth.value,
            shots = _shots.value,
            lastBattery = lastSeen.battery.value,
            firstName = _firstName.value,
            lastPosture = lastSeen.posture.value,
            nearby = nearby.value,
            paired = paired.value,
            pairs = pairs.shown.value,
            seen = lastSeen.seen.value,
            looks = looks.all.value,
            pictures = looks.pictures.value,
            peeking = pairs.peeking.value,
            currentPair = connection.pairSerial.value,
            selectedProduct = lastSeen.product.value,
            band = band.state.value,
            bands = bands.known.value,
            importShown = _importShown.value,
            look = (looks.look.value as? LookState.Known)?.look,
            starDue = star.due.value,
            stoppedByUser = control.stoppedByUser.value,
            forcedMood = forcedMood.value,
            forcedVariant = forcedVariant.value,
            fresh = media.fresh.value,
        )
    }

    init {
        // Reach the glasses as soon as there are glasses to reach.
        viewModelScope.launch {
            combine(
                inView,
                paired,
                connection.running,
                control.stoppedByUser,
                ::dueToConnect
            ).collect { if (it) control.start() }
        }
        // The glasses push their battery only when the percentage moves, so the home in view asks for it every minute.
        viewModelScope.launch {
            combine(
                inView,
                connection.state
            ) { shown, s -> shown != null && s.link == LinkState.READY }.distinctUntilChanged()
                .collectLatest { asking ->
                    while (asking) {
                        connection.refreshDeviceState()
                        delay(REFRESH_MS)
                    }
                }
        }
        // Whatever is saved shows up here as soon as it lands.
        viewModelScope.launch { media.saved.collect { _shots.value = recent.newest() } }
        viewModelScope.launch {
            var imported = false
            media.importing.collectLatest { on ->
                if (on) {
                    imported = true
                    val set = media.fresh.value
                    val total = set.size.coerceAtLeast(1)
                    _importShown.value = ImportShown.Transferring(set)
                    // Done captures plus the share of the one in flight, never going back.
                    combine(media.fresh, media.transfers) { fresh, transfers ->
                        val size = transfers.sumOf { it.size }
                        val file =
                            if (size > 0) transfers.sumOf { it.received }.toFloat() / size else 0f
                        (((total - fresh.size).coerceIn(0, total) + file) / total).coerceIn(0f, 1f)
                    }.first { p ->
                        val shown = _importShown.updateAndGet { if (it is ImportShown.Transferring) it.copy(progress = maxOf(it.progress, p)) else it }
                        ((shown as? ImportShown.Transferring)?.progress ?: 1f) >= 1f
                    }
                    delay(DONE_HOLD_MS)
                    _importShown.value = ImportShown.Finished(set)
                } else if (imported) {
                    // Importing drops Bluetooth on purpose: until it is back the glasses still count as here.
                    _importShown.value = ImportShown.Settling(_importShown.value.set)
                    withTimeoutOrNull(SETTLE_MS) { connection.state.first { it.link == LinkState.READY } }
                    _importShown.value = ImportShown.Idle
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch { _shots.value = recent.newest() }
        viewModelScope.launch { _firstName.value = owner.firstName() }
        pairs.refresh()
    }

    fun importAllNew() = media.importAllNew()

    fun peek(serial: String) = pairs.peek(serial)

    fun stopPeek() = pairs.stopPeek()

    fun connect(serial: String) = pairs.connect(serial)

    fun rename(serial: String, name: String) = lastSeen.rename(serial, name)

    fun starOpened() = star.opened()

    fun starNever() = star.never()

    fun starLater() = star.later()

    companion object {
        /** Home's rule: in view, allowed and paired, the glasses are reached, unless the person let go of them by hand. */
        fun dueToConnect(
            allowed: Boolean?,
            paired: Boolean?,
            running: Boolean,
            stoppedByUser: Boolean
        ) =
            allowed == true && paired == true && !running && !stoppedByUser
    }
}

private const val REFRESH_MS = 60_000L

/** Held at 100% this long, the import is done as far as anyone looking can tell, relinked or not. */
private const val DONE_HOLD_MS = 2_000L
