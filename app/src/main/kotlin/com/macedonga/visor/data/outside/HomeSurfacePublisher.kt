package com.macedonga.visor.data.outside

import android.content.Context
import com.macedonga.visor.data.gallery.recentShots
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesStatus
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.status
import com.macedonga.visor.domain.model.glasses.restingStatus
import com.macedonga.visor.domain.model.glasses.shownBattery
import com.macedonga.visor.domain.model.media.PhoneShot
import com.macedonga.visor.domain.model.media.moments
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The home's status line, for outside the app: what the widget and the Quick Settings tile show. */
data class WidgetSnapshot(
    val mood: GlassesStatus,
    /** Connected, so the numbers are live. */
    val here: Boolean,
    val glasses: Int?,
    val charging: Boolean,
    val case: Int?,
    /** The newest moment on the phone, newest first; empty before there is one. */
    val moment: List<PhoneShot>,
)

/** Where a [WidgetSnapshot] shows outside the app: the widget and the tile. */
interface HomeSurfaces {
    suspend fun show(glimpse: WidgetSnapshot)
}

/** Follows the glasses for the widget and the tile while no screen is open, in the home's words and numbers, and pushes each change to both. */
@Singleton
class HomeSurfacePublisher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val albums: DefaultAlbumRepository,
    private val connection: DefaultGlassesRepository,
    private val store: DefaultOwnedPairsRepository,
    lastSeen: DefaultLastSeenRepository,
    keeper: DefaultLePresenceRepository,
    live: DefaultLiveRepository,
    private val media: DefaultMediaImportRepository,
    private val surfaces: HomeSurfaces,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    val scope = scopes.default("Outside")
    private val paired = MutableStateFlow<Boolean?>(null)
    private val moment = MutableStateFlow<List<PhoneShot>>(emptyList())
    // Once a try has gone unanswered the reconnect ladder flips between trying and failing; like the home, keep one word.
    @Volatile
    private var unanswered = false

    val glimpse: StateFlow<WidgetSnapshot> = combine(
        combine(connection.state, connection.running, ::Pair),
        combine(lastSeen.battery, lastSeen.posture, ::Pair),
        combine(keeper.connected, live.running, media.importing, ::Triple),
        paired,
        moment,
    ) { (state, running), (battery, posture), (nearby, liveOn, importing), paired, moment ->
        glimpseOf(state, running, battery, posture, nearby, liveOn, importing, paired, moment)
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, WidgetSnapshot(GlassesStatus.FAR, false, null, false, null, emptyList()))

    init {
        scope.launch { media.saved.collect { moment.value = newestMoment() } }
        scope.launch {
            connection.state.map { it.target }.distinctUntilChanged().collect { paired.value = readPaired() }
        }
        scope.launch {
            glimpse.collect {
                surfaces.show(it)
            }
        }
    }

    /** Read the store and the gallery again: a widget asking for an update gets it fresh. */
    suspend fun refresh() {
        paired.value = readPaired()
        moment.value = newestMoment()
    }

    /** A tap asked for a fresh try: the next attempt shows as searching again. */
    fun retrying() {
        unanswered = false
    }

    private suspend fun readPaired() = withContext(ioDispatcher) { runSuspendCatching { store.all().isNotEmpty() }.getOrNull() }

    private suspend fun newestMoment() = context.recentShots(albums).moments(max = 1).firstOrNull().orEmpty()

    private fun glimpseOf(
        state: GlassesState,
        running: Boolean,
        battery: LastBattery?,
        posture: LastPosture,
        nearby: Boolean,
        liveOn: Boolean,
        importing: Boolean,
        paired: Boolean?,
        moment: List<PhoneShot>,
    ): WidgetSnapshot {
        // A stopped connection keeps its last state; only a running one is still talking to the glasses.
        val ready = running && state.link == LinkState.READY
        if (ready) unanswered = false
        else if (state.failure != null || state.link == LinkState.LOST) unanswered = true
        val trying = running && state.target != null && !unanswered && state.link != LinkState.DISCONNECTED
        val mood = when {
            paired == false -> GlassesStatus.ABSENT
            importing -> GlassesStatus.IMPORTING
            liveOn && !ready -> GlassesStatus.RECORDING
            ready -> state.status(liveOn)
            trying -> GlassesStatus.SEARCHING
            else -> posture.restingStatus(nearby)
        }
        val shown = mood.shownBattery(state.deviceState?.battery?.takeIf { ready }, state.deviceState?.caseBattery?.levelPercent(), battery)
        return WidgetSnapshot(
            mood = mood,
            here = shown.here,
            glasses = shown.glasses,
            // Docked, they charge as far as anyone can tell from the last thing they said.
            charging = if (shown.here) state.deviceState?.battery?.charging == true else mood == GlassesStatus.IN_CASE,
            case = shown.case,
            moment = moment,
        )
    }
}
