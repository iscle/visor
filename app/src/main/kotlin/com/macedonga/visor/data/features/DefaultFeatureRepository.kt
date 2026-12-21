package com.macedonga.visor.data.features

import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.coroutines.Debounce
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.storage.PerPair
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.parseBuild
import com.macedonga.visor.domain.model.settings.ConfigState
import com.macedonga.visor.domain.model.settings.ConfigWrite
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.FeatureFailure
import com.macedonga.visor.domain.model.settings.FeaturesState
import com.macedonga.visor.domain.model.settings.Gate
import com.macedonga.visor.domain.model.settings.HOLD_KEY
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.model.settings.Standing
import com.macedonga.visor.domain.model.settings.same
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** Turns hidden features on and off; MobileConfig flips go out as one table and count once the glasses report them. */
@Singleton
class DefaultFeatureRepository @Inject constructor(
    private val config: DefaultGlassesConfigRepository,
    private val settings: DefaultGlassesSettingsRepository,
    private val connection: DefaultGlassesRepository,
    private val hearing: DefaultHearingRepository,
    stores: Stores,
    scopes: CoroutineScopes,
) : FeatureRepository {
    private val scope = scopes.default("Features")

    @Volatile
    private var wearing = connection.pairSerial.value
    private val saved = PerPair(stores, "features", Marked(), Marked.serializer())
    private val mine get() = saved[wearing]

    // MobileConfig values waiting for the next table, and the features they are for.
    private val queued = MutableStateFlow<Map<String, McValue>>(emptyMap())
    private val turning = mutableMapOf<Feature, Boolean>()
    private val checking = MutableStateFlow(false)
    private val refused = MutableStateFlow(named(mine.refused))
    private val restart = MutableStateFlow(loadRestart())
    private val problem = MutableStateFlow<FeatureFailure?>(null)
    // Only the gather is dropped: a table already going out is left to finish.
    private val flush = Debounce(scope, GATHER_MS) { scope.launch { sending.withLock { send() } } }
    private val sending = Mutex()

    private val _focus = MutableStateFlow(loadFocus())

    override val focus: StateFlow<Pair<FocusStyle, Int>> = _focus.asStateFlow()

    private val _onWear = MutableStateFlow(mine.focusOnWear)

    override val focusOnWear: StateFlow<Boolean> = _onWear.asStateFlow()

    private val _tested = MutableStateFlow(mine.hearingTested)

    override val tested: StateFlow<Boolean> = _tested.asStateFlow()

    private val _state = MutableStateFlow(FeaturesState())
    override val state: StateFlow<FeaturesState> = _state.asStateFlow()

    init {
        // Another pair has its own marks, sound and test.
        scope.launch {
            connection.pairSerial.filterNotNull().distinctUntilChanged().collect { serial ->
                if (serial == wearing) return@collect
                wearing = serial
                flush.drop()
                synchronized(turning) { turning.clear() }
                queued.value = emptyMap()
                problem.value = null
                refused.value = named(mine.refused)
                restart.value = loadRestart()
                _focus.value = loadFocus()
                _onWear.value = mine.focusOnWear
                _tested.value = mine.hearingTested
            }
        }
        // Back after a restart is pending: a quick read says whether the glasses booted again, and that clears it.
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged()
                .collect { up ->
                    if (up && restart.value.isNotEmpty() && mine.restartBoot != null) config.read()
                }
        }
        scope.launch {
            config.state.map { it.boot }.distinctUntilChanged().collect { boot ->
                val marked = mine.restartBoot
                if (boot != null && marked != null && boot != marked && restart.value.isNotEmpty()) restarted()
            }
        }
        scope.launch {
            val marks =
                combine(checking, refused, restart, problem) { c, f, r, p -> Marks(c, f, r, p) }
            val device =
                connection.state.map { (it.buildInfo?.build).parseBuild()?.device }.distinctUntilChanged()
            combine(config.state, settings.state, queued, marks, device) { c, s, q, m, d ->
                FeaturesState(
                    standings = Feature.entries.associateWith {
                        standing(
                            it.gatesFor(d),
                            c,
                            s,
                            q,
                            m,
                            it in m.refused
                        )
                    },
                    wanted = Feature.entries.associateWith { wants(it.gatesFor(d), c, s, q) },
                    busy = c.busy != null || m.checking,
                    configRead = c.params.isNotEmpty(),
                    restart = m.restart,
                    problem = m.problem,
                    product = s.product,
                    device = d,
                )
            }.collect { _state.value = it }
        }
    }

    private class Marks(
        val checking: Boolean,
        val refused: Set<Feature>,
        val restart: Set<Feature>,
        val problem: FeatureFailure?
    )

    override val ready: Boolean get() = connection.state.value.link == LinkState.READY

    override fun set(feature: Feature, on: Boolean): Boolean {
        if (!ready) return false
        val gates = feature.gatesFor((connection.state.value.buildInfo?.build).parseBuild()?.device)
        if (gates.any { it is Gate.Config } && config.state.value.params.isEmpty()) return false
        // A switch the glasses do not have would go out as nothing, and read back as refused.
        if (lacks(gates, config.state.value)) return false
        problem.value = null
        refused.update { it - feature }
        for (gate in gates) {
            if (!on && neededElsewhere(feature, gate)) continue
            when (gate) {
                is Gate.Setting -> {
                    val want =
                        if (on) gate.on else gate.off ?: settings.catalogue[gate.key]?.default
                        ?: continue
                    if (!(settings.catalogue[gate.key]?.kind).same(settings.value(gate.key),
                            want
                        )
                    ) settings.write(gate.key, want)
                }

                is Gate.Config -> {
                    if (gate.floor && (!on || gate.holds(config.state.value.values[gate.name]))) continue
                    val want = if (on) gate.on else offValue(gate) ?: continue
                    queued.update { it + (gate.name to want) }
                }
            }
        }
        if (!on) restart.update { it - feature }
        if (feature.needsConfig) {
            synchronized(turning) { turning[feature] = on }
            flush.poke()
        }
        save()
        return true
    }

    override fun startFocus() = hearing.start(_focus.value.first)

    override fun tuneFocus(style: FocusStyle, volume: Int) {
        val v = volume.coerceIn(HearingState.MIN_VOLUME, HearingState.MAX_VOLUME)
        _focus.value = style to v
        keep { it.copy(focusStyle = style, focusVolume = v) }
        if (ready) hearing.tune(style, v)
    }

    override fun setFocusOnWear(on: Boolean) {
        _onWear.value = on
        keep { it.copy(focusOnWear = on) }
    }

    override fun hearingTested() {
        _tested.value = true
        keep { it.copy(hearingTested = true) }
    }

    override fun holdStartsFocus(s: SettingsState): Boolean =
        (settings.catalogue[HOLD_KEY]?.kind).same(s.pending[HOLD_KEY] ?: s.stored[HOLD_KEY] ?: settings.catalogue[HOLD_KEY]?.default,
            HOLD_FOCUS
        )

    override fun setHoldStartsFocus(on: Boolean): Boolean {
        val now = settings.value(HOLD_KEY)
        if (on) {
            if (now != null && now != HOLD_FOCUS) keep { it.copy(holdBefore = now) }
            return settings.write(HOLD_KEY, HOLD_FOCUS)
        }
        return settings.write(
            HOLD_KEY,
            mine.holdBefore?.takeIf { it != HOLD_FOCUS } ?: HOLD_ASSISTANT)
    }

    override fun check() {
        scope.launch { verify() }
    }

    /** The glasses were restarted: what waited for it is in use. */
    private fun restarted() {
        restart.value = emptySet()
        keep { it.copy(restartBoot = null) }
        save()
    }

    private suspend fun send() {
        // A pair switch mid-send leaves the new pair's marks alone.
        val pair = wearing
        val c = config.state.value
        val batch = queued.value
        // Already what the glasses hold and what Visor last sent: nothing to write.
        val changes = batch.filterNot { (k, v) ->
            c.reported[k]?.let {
                it.matches(v
                )
            } == true && c.values[k]?.let { it.matches(v) } == true
        }
        val features = synchronized(turning) { turning.toMap().also { turning.clear() } }
        // A key flipped again meanwhile stays for the next table.
        if (changes.isEmpty()) {
            queued.update { q -> q.filterNot { (k, v) -> batch[k] == v } }
            return
        }
        val sent = config.send(changes)
        if (wearing != pair) return
        queued.update { q -> q.filterNot { (k, v) -> batch[k] == v } }
        if (sent is ConfigWrite.Failed) {
            problem.value = FeatureFailure.NOT_SENT
            return
        }
        if (!verify() || wearing != pair) return
        val after = config.state.value
        val missed =
            changes.filterNot { (k, v) -> after.reported[k]?.let { it.matches(v) } == true }.keys
        val failed =
            features.keys.filter { f -> f.gates.any { it is Gate.Config && it.name in missed } }
        if (failed.isNotEmpty()) refused.update { it + failed }
        // A switch the glasses keep per session only takes effect once they start again.
        val waiting = features.filter { (f, on) ->
            on && f !in failed && f.gates.any {
                it is Gate.Config && it.name in changes && it.needsRestart(
                    after.params
                )
            }
        }.keys
        restart.update { it + waiting }
        if (waiting.isNotEmpty()) after.boot?.let { boot -> keep { it.copy(restartBoot = boot) } }
        save()
    }

    private suspend fun verify(): Boolean {
        val pair = wearing
        checking.value = true
        return try {
            config.readNow().also {
                if (wearing == pair) problem.value = if (it) null else FeatureFailure.NOT_READ
            }
        } finally {
            checking.value = false
        }
    }

    /** Whether the glasses' own list of switches is missing one [gates] needs; a floor is only a minimum, and may be missing. */
    private fun lacks(gates: List<Gate>, c: ConfigState): Boolean =
        c.params.isNotEmpty() && gates.any { it is Gate.Config && !it.floor && it.name !in c.params }

    /** Another feature that is on uses this switch too, so turning [feature] off leaves it alone. */
    private fun neededElsewhere(feature: Feature, gate: Gate): Boolean =
        Feature.entries.any { other -> other != feature && gate in other.gates && state.value.standings[other] == Standing.ON }

    /** What a switch goes back to: Meta's own value from before Visor's first write, else the opposite. */
    private fun offValue(gate: Gate.Config): McValue? {
        config.state.value.baseline?.get(gate.name)?.takeIf { !it.matches(gate.on) }
            ?.let { return it }
        return (gate.on as? McValue.Bool)?.let { McValue.Bool(!it.value) }
    }

    private fun standing(
        gates: List<Gate>,
        c: ConfigState,
        s: SettingsState,
        q: Map<String, McValue>,
        m: Marks,
        refused: Boolean
    ): Standing {
        val configs = gates.filterIsInstance<Gate.Config>()
        val sets = gates.filterIsInstance<Gate.Setting>()
        if (configs.isNotEmpty() && c.params.isEmpty()) return if (c.unserved) Standing.UNAVAILABLE else Standing.UNKNOWN
        if (lacks(gates, c)) return Standing.ABSENT
        if (configs.any { it.name in q } || sets.any { it.key in s.pending }) return Standing.SENDING
        if (refused || sets.any { it.key in s.kept }) return Standing.REFUSED
        // Sent and not yet in a report: the glasses' configuration has to be read to know.
        if (configs.any { g ->
                c.values[g.name]?.let { v ->
                    c.reported[g.name]?.let {
                        it.matches(v
                        )
                    } != true
                } == true
            }) {
            return if (m.checking) Standing.CHECKING else Standing.UNCONFIRMED
        }
        // A floor never turns a feature off, so with every other switch off the feature is off.
        val switches = configs.filterNot { it.floor }
        val on = switches.count { g -> g.holds(c.reported[g.name]) } +
                sets.count { g ->
                    (settings.catalogue[g.key]?.kind).same(s.stored[g.key] ?: settings.catalogue[g.key]?.default,
                        g.on
                    )
                }
        val floored = configs.all { !it.floor || it.holds(c.reported[it.name]) }
        return when {
            on == 0 -> Standing.OFF
            on == switches.size + sets.size && floored -> Standing.ON
            else -> Standing.PARTLY
        }
    }

    private fun wants(
        gates: List<Gate>,
        c: ConfigState,
        s: SettingsState,
        q: Map<String, McValue>
    ): Boolean =
        gates.all { g ->
            when (g) {
                is Gate.Config -> g.holds(q[g.name] ?: c.values[g.name])
                is Gate.Setting -> (settings.catalogue[g.key]?.kind).same(s.pending[g.key] ?: s.stored[g.key] ?: settings.catalogue[g.key]?.default,
                    g.on
                )
            }
        }

    private fun named(ids: Set<String>): Set<Feature> = ids.mapNotNull { Feature.byId(it) }.toSet()

    private fun loadRestart(): Set<Feature> =
        named(mine.restart).filter { f -> f.gates.any { it is Gate.Config && !it.live } }.toSet()

    private fun loadFocus(): Pair<FocusStyle, Int> =
        mine.let { it.focusStyle to it.focusVolume }

    private fun save() = keep { m ->
        m.copy(
            restart = restart.value.map { it.id }.toSet(),
            refused = refused.value.map { it.id }.toSet()
        )
    }

    private fun keep(change: (Marked) -> Marked) = saved.update(wearing, change)

    /** What Visor notes about one pair: the features by their ids, and [restartBoot], the boot a restart has to follow. */
    @Serializable
    private data class Marked(
        val restart: Set<String> = emptySet(),
        val refused: Set<String> = emptySet(),
        val restartBoot: String? = null,
        val holdBefore: String? = null,
        val focusStyle: FocusStyle = FocusStyle.STANDARD,
        val focusVolume: Int = HearingState.DEFAULT_VOLUME,
        val focusOnWear: Boolean = false,
        val hearingTested: Boolean = false,
    )

    private companion object {
        const val GATHER_MS = 1_500L
        const val HOLD_FOCUS = "7"
        const val HOLD_ASSISTANT = "2"
    }
}
