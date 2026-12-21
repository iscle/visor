package com.macedonga.visor.data.pairs

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.HINGE_CLOSED
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.PAIR_NAME_KEY
import com.macedonga.visor.domain.model.glasses.PairSeen
import com.macedonga.visor.domain.model.glasses.productId
import com.macedonga.visor.domain.model.media.LivePhase
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.util.LooseMap
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.serializer

/** How each pair was when last heard from, kept across launches; one per process, written by the service, read by every screen. */
@Singleton
class DefaultLastSeenRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val settings: DefaultGlassesSettingsRepository,
    live: DefaultLiveRepository,
    stores: Stores,
    scopes: CoroutineScopes,
) : LastSeenRepository {
    private val saved = stores.part(
        Shelf.PAIRS,
        "pairs_seen",
        emptyMap(),
        LooseMap(String.serializer(), PairSeen.serializer())
    )
    private val scope = scopes.default("LastSeen")
    private val savedAt = mutableMapOf<String, Long>()
    private val _seen = MutableStateFlow(saved.value)

    override val seen: StateFlow<Map<String, PairSeen>> = _seen.asStateFlow()

    private val current = combine(connection.pairSerial, _seen) { serial, all -> serial?.let(all::get) }
    override val battery: StateFlow<LastBattery?> =
        current.map { it?.battery }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, null)
    override val posture: StateFlow<LastPosture> =
        current.map { it?.posture ?: LastPosture(false, false) }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, LastPosture(false, false))

    override val product: StateFlow<Int?> = current.map { it?.product }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, null)

    init {
        // The pair Visor is for has its readings from the start.
        scope.launch {
            connection.pairSerial.filterNotNull()
                .collect { serial -> if (serial !in _seen.value) update(serial) { it } }
        }
        scope.launch { connection.state.collect(::record) }
        // The glasses' own name, unless one given here is still on its way to them.
        scope.launch {
            settings.state.map { Triple(it.pair, it.readAt != null, it.stored[PAIR_NAME_KEY]) }
                .distinctUntilChanged().collect { (serial, wasRead, stored) ->
                if (serial == null || !wasRead) return@collect
                val mine = _seen.value[serial]?.takeIf { it.nameToSend }?.name
                when {
                    mine == null -> {
                        update(serial) { it.copy(name = stored?.takeIf { n -> n.isNotBlank() && n != LEFTOVER_NAME }) }
                        // A test write's leftover name is cleared.
                        if (stored == LEFTOVER_NAME) settings.writeQuietly(PAIR_NAME_KEY, "")
                    }

                    stored == mine -> update(serial) { it.copy(nameToSend = false) }
                    else -> settings.write(PAIR_NAME_KEY, mine)
                }
            }
        }
        // The glasses stream only open and out of the case, so a running Live says how they sit.
        scope.launch {
            live.status.collect { status ->
                val serial = connection.pairSerial.value
                if (status.phase == LivePhase.RUNNING && serial != null) update(serial) {
                    it.copy(
                        folded = false,
                        inCase = false
                    )
                }
            }
        }
    }

    /** Keep what [state] says about its pair: the connection's own, or a quick look at another pair. */
    fun record(state: GlassesState) {
        val target = state.target ?: return
        (state.buildInfo?.build).productId()?.let { id ->
            if (_seen.value[target.serial]?.product != id) update(
                target.serial
            ) { it.copy(product = id) }
        }
        val device = state.deviceState ?: return
        update(target.serial) { was ->
            val battery = device.battery
            var now = was
            if (battery != null) {
                // With no new case reading, one taken while it charged is out of date.
                val case = device.caseBattery?.levelPercent()
                now = now.copy(
                    glasses = battery.percent.toInt(), at = System.currentTimeMillis(),
                    case = case ?: was.case.takeUnless { was.caseCharging },
                    caseCharging = case != null && device.caseBattery?.charging == true,
                )
            }
            // The case's "present" only says the case is known; charging folded is what says they sit in it.
            if (state.link == LinkState.READY) {
                val inCase = battery?.charging?.let { it && device.hinge != "OPEN" }
                now = now.copy(folded = device.hinge?.let { it == HINGE_CLOSED } ?: was.folded,
                    inCase = inCase ?: was.inCase)
            }
            // A volume the glasses have not reported comes as -1: until they do, the one Android holds for them.
            now.copy(
                freeMb = device.storage?.freeMb?.takeIf { it >= 0 } ?: was.freeMb,
                volume = device.volume?.percent?.toInt()?.takeIf { it in 0..100 }
                    ?: heldVolume(context, (target.link as? GlassesLink.Bluetooth)?.address)
                    ?: was.volume,
                temperatureC = battery?.temperatureC?.takeIf { it > -40 && it < 100 }
                    ?: was.temperatureC,
            )
        }
    }

    override fun rename(serial: String, name: String) {
        val here =
            connection.state.value.let { it.target?.serial == serial && it.link == LinkState.READY } && settings.state.value.pair == serial
        val sent = here && settings.write(PAIR_NAME_KEY, name)
        update(serial) { it.copy(name = name, nameToSend = !sent) }
    }

    /** Hold [seen] for [serial] in memory only: a debug build's demo pair. */
    @Synchronized
    fun keep(serial: String, seen: PairSeen) {
        _seen.value = _seen.value + (serial to seen)
    }

    /** A pair forgotten: what it last said goes too. */
    @Synchronized
    override fun forget(serial: String) {
        _seen.value = _seen.value - serial
        savedAt.remove(serial)
        saved.update { it - serial }
    }

    // The connection, a quick look and the name all write here, from their own threads.
    @Synchronized
    private fun update(serial: String, change: (PairSeen) -> PairSeen) {
        val was = _seen.value[serial] ?: PairSeen()
        val now = change(was)
        if (now == _seen.value[serial]) return
        _seen.value = _seen.value + (serial to now)
        // Every reading moves the time; the file follows only a change, or a minute.
        if (now.copy(at = 0) != was.copy(at = 0) || now.at - (savedAt[serial]
                ?: 0) > SAVE_EVERY_MS
        ) {
            savedAt[serial] = now.at
            saved.update { it + (serial to now) }
        }
    }

    companion object {
        const val LEFTOVER_NAME = "VisorTest"
        private const val SAVE_EVERY_MS = 60_000L
    }
}

/** The phone's media volume in percent while media plays to the glasses at [address] (AVRCP absolute volume), else null. */
private fun heldVolume(context: Context, address: String?): Int? {
    address ?: return null
    val audio = context.getSystemService(AudioManager::class.java) ?: return null
    val route = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        audio.getAudioDevicesForAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        )
    } else {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    }
    val glasses = route.any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address.equals(
            address,
            ignoreCase = true
        )
    }
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (!glasses || max <= 0) return null
    return audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
}
