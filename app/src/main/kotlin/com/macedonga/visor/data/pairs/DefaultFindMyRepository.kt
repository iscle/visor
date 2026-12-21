package com.macedonga.visor.data.pairs

import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.phone.UserLocation
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.GlassesPlace
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.RingPhase
import com.macedonga.visor.domain.model.glasses.playsFindMySound
import com.macedonga.visor.domain.repository.glasses.FindMyRepository
import com.macedonga.visor.domain.util.LooseMap
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Find my glasses. Where: the phone notes its own location when the link comes up and when it is lost, kept here only.
 * A sound: the find-my service (svc11029) behind a svc56 lease, as Meta's app does. Only the cellular model serves it:
 * other glasses leave the lease unanswered, so Visor asks only that one, as Meta's app does.
 */
@Singleton
class DefaultFindMyRepository @Inject constructor(
    private val connection: DefaultGlassesRepository,
    private val location: UserLocation,
    private val login: DefaultLoginRepository,
    private val log: DefaultEventLogRepository,
    private val lastSeen: DefaultLastSeenRepository,
    stores: Stores,
    private val graph: MetaGraph,
    scopes: CoroutineScopes,
) : FindMyRepository {
    private val scope = scopes.io("FindMy")
    // Where the glasses were is whose they are: it stays sealed.
    private val saved = stores.part(Shelf.SECRETS, "find_my", emptyMap(), LooseMap(String.serializer(), GlassesPlace.serializer()))

    private val _place = MutableStateFlow<GlassesPlace?>(null)
    override val place: StateFlow<GlassesPlace?> = _place.asStateFlow()

    private val _ring = MutableStateFlow(RingPhase.IDLE)
    override val ring: StateFlow<RingPhase> = _ring.asStateFlow()

    override val soundable: StateFlow<Boolean> =
        lastSeen.product.map { it.playsFindMySound() }.stateIn(scope, SharingStarted.Eagerly, lastSeen.product.value.playsFindMySound())

    private val sound = FindMySound(connection, log)
    private var ringing: Job? = null

    init {
        scope.launch {
            connection.pairSerial.collect {
                _place.value = it?.let(saved.value::get)
                // Another pair may well have the service: what this one said no longer holds.
                if (_ring.value !in BUSY) _ring.value = RingPhase.IDLE
            }
        }
        scope.launch {
            var up: String? = null
            connection.state.map { it.target?.serial to (it.link == LinkState.READY) }.distinctUntilChanged().collect { (serial, ready) ->
                // Straight from one pair to another: the first was left where the phone is now.
                if (up != null && serial != up && ready) note(up!!, connected = false)
                when {
                    ready && serial != null -> { up = serial; note(serial, connected = true) }
                    !ready && up != null -> { note(up!!, connected = false); up = null }
                }
            }
        }
    }

    private suspend fun note(serial: String, connected: Boolean) {
        val fix = location.fix() ?: return
        val place = GlassesPlace(fix.latitude, fix.longitude, if (fix.hasAccuracy()) fix.accuracy else null, System.currentTimeMillis(), connected)
        saved.update { it + (serial to place) }
        if (serial == connection.pairSerial.value) _place.value = place
    }

    override fun forget(serial: String) {
        saved.update { it - serial }
        if (serial == connection.pairSerial.value) _place.value = null
    }

    override fun ring() {
        // Claimed before the launch, so a second tap finds it taken.
        val was = _ring.value
        if (was in BUSY) return
        if (!lastSeen.product.value.playsFindMySound()) {
            _ring.value = RingPhase.UNSUPPORTED
            return
        }
        if (!_ring.compareAndSet(was, RingPhase.ASKING)) return
        ringing = scope.launch {
            _ring.value = if (connection.state.value.link == LinkState.READY) sound.play(start = true) else relay()
            // Meta's app goes back to idle once the sound is over; the glasses send no word when it ends.
            if (_ring.value == RingPhase.RINGING || _ring.value == RingPhase.QUEUED) {
                delay(SOUND_S * 1_000L)
                if (_ring.value == RingPhase.RINGING || _ring.value == RingPhase.QUEUED) _ring.value = RingPhase.IDLE
            }
        }
    }

    override fun stop() {
        if (!_ring.compareAndSet(RingPhase.RINGING, RingPhase.STOPPING)) return
        ringing?.cancel()
        scope.launch {
            sound.play(start = false)
            _ring.value = RingPhase.IDLE
        }
    }

    /** Out of reach: only glasses with their own internet (Meta's cellular model) hear Meta's server. */
    private suspend fun relay(): RingPhase {
        val serial = connection.pairSerial.value ?: return RingPhase.NOT_CONNECTED
        if (!lastSeen.seen.value[serial]?.product.playsFindMySound()) return RingPhase.NOT_CONNECTED
        val vars = buildJsonObject {
            put("device_serial", serial)
            put("client_mutation_id", UUID.randomUUID().toString())
        }
        return runSuspendCatching {
            val (_, json) = login.source.withToken { graph.query(it, "ARRequestCoopPlaySound", RELAY_DOC, vars) }
            val status = json["data"]?.jsonObject?.get("xar_request_consumer_mdm_play_sound")?.jsonObject?.get("request")?.jsonObject?.text("status")
            log.add("Find my: Meta took the sound request: $status")
            if (status == "PENDING" || status == "SUCCEEDED") RingPhase.QUEUED else RingPhase.REFUSED
        }.getOrElse {
            log.add("Find my: Meta could not be asked: ${it.message}")
            RingPhase.FAILED
        }
    }

    private companion object {
        const val RELAY_DOC = "54122301416622060199836670977"
        val BUSY = setOf(RingPhase.ASKING, RingPhase.RINGING, RingPhase.STOPPING)
    }
}
