package com.macedonga.visor.data.pairs

import android.content.Context
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.RealSessionHostFactory
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.link.AndroidTransportFactory
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.KnownPair
import com.macedonga.visor.domain.model.glasses.PairSeen
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.PairRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The pairs set up on this phone, in setup order; one is connected, and one shown but not connected gets a quick look. */
@Singleton
class DefaultPairRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val control: ConnectionControl,
    private val store: DefaultOwnedPairsRepository,
    private val connection: DefaultGlassesRepository,
    private val live: DefaultLiveRepository,
    private val media: DefaultMediaImportRepository,
    private val lastSeen: DefaultLastSeenRepository,
    private val looks: DefaultFrameStyleRepository,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PairRepository {
    private val scope = scopes.default("Pairs")
    private val _stored = MutableStateFlow<List<KnownPair>?>(null)

    override val saved: StateFlow<List<KnownPair>?> = _stored.asStateFlow()
    private val demoPair = MutableStateFlow<KnownPair?>(null)
    override val shown: StateFlow<List<KnownPair>> =
        combine(_stored, demoPair) { pairs, extra -> pairs.orEmpty() + listOfNotNull(extra) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _peeking = MutableStateFlow<String?>(null)

    override val peeking: StateFlow<String?> = _peeking.asStateFlow()

    private var peek: Job? = null
    private val peekedAt = mutableMapOf<String, Long>()

    override fun refresh() {
        scope.launch {
            val bundles =
                withContext(ioDispatcher) { runSuspendCatching { store.all() }.getOrDefault(emptyList()) }
            _stored.value =
                bundles.sortedBy { it.createdAt }.map { KnownPair(it.serial, it.glassesAddress) }
            bundles.forEach { looks.want(it.serial) }
            // Meta's picture of each pair: pairs not connected and frames without a 3D model show it.
            looks.wantPictures(bundles.map { it.serial })
        }
    }

    override fun connect(serial: String) {
        if (live.usingWifi || media.importing.value) return
        val pair = shown.value.firstOrNull { it.serial == serial }?.takeIf { !it.demo } ?: return
        stopPeek()
        control.start(GlassesTarget(GlassesLink.Bluetooth(pair.address), pair.serial))
    }

    override fun peek(serial: String) {
        if (serial == connection.state.value.target?.serial || (serial == connection.pairSerial.value && connection.running.value)) return
        if (live.usingWifi || media.importing.value) return
        val now = System.currentTimeMillis()
        if (now - (peekedAt[serial] ?: 0) < PEEK_EVERY_MS) return
        val pair = shown.value.firstOrNull { it.serial == serial }?.takeIf { !it.demo } ?: return
        peekedAt[serial] = now
        peek?.cancel()
        peek = scope.launch {
            val keeper = DefaultLePresenceRepository(context)
            val look = DefaultGlassesRepository(
                store,
                RealSessionHostFactory(AndroidTransportFactory(context, keeper = keeper, ioDispatcher = ioDispatcher)),
                chooses = false,
                ioDispatcher = ioDispatcher,
            )
            _peeking.value = serial
            log.add("Pairs: looking at ${pair.serial}")
            try {
                keeper.hold(pair.address)
                // Asleep, they answer on LE only: wait for it a moment before the session picks its link.
                withTimeoutOrNull(LE_WAIT_MS) { keeper.connected.first { it } }
                look.start(this, GlassesTarget(GlassesLink.Bluetooth(pair.address), pair.serial))
                val seen =
                    withTimeoutOrNull(PEEK_MS) { look.state.first { it.deviceState?.battery != null } }
                // The case comes in its own update, when there is one.
                if (seen != null) withTimeoutOrNull(CASE_MS) { look.state.first { it.deviceState?.caseBattery != null } }
                look.state.value.let(lastSeen::record)
                log.add(if (seen != null) "Pairs: ${pair.serial} at ${seen.deviceState?.battery?.percent?.toInt()}%" else "Pairs: ${pair.serial} did not answer")
            } finally {
                // Let go of the socket even when the look was called off: the glasses hold one session.
                withContext(NonCancellable) { look.stop() }
                keeper.release()
                _peeking.compareAndSet(serial, null)
            }
        }
    }

    /** Debug builds: show [pair] beside the real ones, as last heard from with [seen]; null takes it away. */
    fun demo(pair: KnownPair?, seen: PairSeen?) {
        demoPair.value?.let { lastSeen.forget(it.serial) }
        if (pair != null && seen != null) lastSeen.keep(pair.serial, seen)
        demoPair.value = pair?.copy(demo = true)
    }

    override fun stopPeek() {
        peek?.cancel()
        peek = null
    }

    private companion object {
        const val PEEK_EVERY_MS = 60_000L
        const val LE_WAIT_MS = 6_000L
        const val PEEK_MS = 20_000L
        const val CASE_MS = 2_000L
    }
}
