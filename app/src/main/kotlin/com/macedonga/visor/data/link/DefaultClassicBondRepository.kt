package com.macedonga.visor.data.link

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.Nexus
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.pairs.DefaultPairRepository
import com.macedonga.visor.data.phone.CompanionDevice
import com.macedonga.visor.data.setup.DefaultGlassesScanRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.BondAction
import com.macedonga.visor.domain.model.glasses.BondFailure
import com.macedonga.visor.domain.model.glasses.BondStatus
import com.macedonga.visor.domain.model.glasses.BondVerdict
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.setup.BondFailed
import com.macedonga.visor.domain.repository.glasses.ClassicBondRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A Display's classic bond for calls (Android 17+): PROBE reads, REBOND swaps the LE bond for BR/EDR in its pairing window, UNDO goes back. */
@Singleton
class DefaultClassicBondRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val companion: CompanionDevice,
    private val connection: DefaultGlassesRepository,
    private val store: DefaultOwnedPairsRepository,
    private val nearby: DefaultGlassesScanRepository,
    private val keeper: DefaultLePresenceRepository,
    private val live: DefaultLiveRepository,
    private val media: DefaultMediaImportRepository,
    private val pairs: DefaultPairRepository,
    stores: Stores,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ClassicBondRepository {

    private class Stop(val reason: BondFailure, val detail: String = "") : Exception(detail)

    private class Glasses(val serial: String, val address: String, val classic: String)

    private val scope = scopes.default("ClassicBond")
    private val nexus = Nexus(connection)
    private val lock = Mutex()
    private val _status = MutableStateFlow<BondStatus>(BondStatus.Idle)
    override val status: StateFlow<BondStatus> = _status.asStateFlow()

    // While the bond is being swapped: keeps the link let go.
    @Volatile
    private var guard: Job? = null

    // The LE address each pair had before its classic bond, by serial: what an undo bonds again.
    private val leAddresses = stores.part(Shelf.PAIRS, "classic_bond", emptyMap<String, String>())

    override val undoable: StateFlow<Boolean> = combine(
        _status,
        connection.state.map { it.target }.distinctUntilChanged()
    ) { _, target -> canUndo(target) }
        .flowOn(ioDispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), false)

    override fun start(action: BondAction) {
        scope.launch { perform(action) }
    }

    /** Runs [action] and returns how it ended; while one runs, another returns the status at once. */
    suspend fun perform(action: BondAction): BondStatus {
        if (!lock.tryLock()) return _status.value
        try {
            _status.value = BondStatus.Running(action != BondAction.PROBE)
            note(action.name.lowercase())
            val end = try {
                if (Build.VERSION.SDK_INT < 37) throw Stop(BondFailure.UNSUPPORTED)
                when (action) {
                    BondAction.PROBE -> BondStatus.Probed(verdict(glasses()))
                    BondAction.REBOND -> rebond()
                    BondAction.UNDO -> undo()
                }
            } catch (stop: Stop) {
                BondStatus.Failed(stop.reason, stop.detail)
            } catch (cancelled: CancellationException) {
                _status.value = BondStatus.Idle
                throw cancelled
            } catch (error: Exception) {
                BondStatus.Failed(BondFailure.FAILED, error.message ?: error.javaClass.simpleName)
            }
            note("ended: $end")
            _status.value = end
            return end
        } finally {
            lock.unlock()
        }
    }

    private fun canUndo(target: GlassesTarget?): Boolean {
        target ?: return false
        val address = (target.link as? GlassesLink.Bluetooth)?.address ?: return false
        val le = leAddresses.value[target.serial] ?: return false
        return !le.equals(address, ignoreCase = true)
    }

    private suspend fun glasses(): Glasses {
        val state = connection.state.value
        val target = state.target
        // On a Wi-Fi link the session's target has no Bluetooth address; the pair's own is in its bundle.
        val address = (target?.link as? GlassesLink.Bluetooth)?.address
            ?: target?.serial?.let { s -> runSuspendCatching { store.load(s)?.glassesAddress }.getOrNull() }
        if (state.link != LinkState.READY || target == null || address == null) throw Stop(
            BondFailure.NOT_CONNECTED
        )
        if (!(state.buildInfo?.build).isDisplayBuild()) throw Stop(BondFailure.UNSUPPORTED)
        val classic = state.buildInfo?.classicAddress.orEmpty().uppercase()
        if (!BluetoothAdapter.checkBluetoothAddress(classic)) throw Stop(BondFailure.NO_ADDRESS)
        if (!nearby.enabled) throw Stop(BondFailure.BLUETOOTH_OFF)
        return Glasses(target.serial, address.uppercase(), classic)
    }

    /** The bonds as the phone holds them and the Display's HFP state; changes nothing. */
    @RequiresApi(37)
    private suspend fun verdict(g: Glasses): BondVerdict {
        note("classic address ${g.classic}, pair address ${g.address}, companion association ${companion.id(g.address) ?: "none"}")
        note("bonded: ${bonded()}")
        note(nearby.describe(g.address))
        if (!g.classic.equals(g.address, ignoreCase = true)) note(nearby.describe(g.classic))
        val reply = nexus.request(Nexus.CHECK_CONNECTED_TELEPHONY)
        val calls = Nexus.telephony(reply)
        note("telephony check: ${reply ?: "no answer in 5 s"}" + (calls?.let { ", status $it" }
            ?: ""))
        val listed = nearby.bondedTypes().map { it.first }
        val classicListed = listed.any { it.equals(g.classic, ignoreCase = true) }
        val leListed = !g.address.equals(g.classic, ignoreCase = true) && listed.any {
            it.equals(
                g.address,
                ignoreCase = true
            )
        }
        return when {
            classicListed && !leListed -> BondVerdict.CLASSIC_PRESENT
            calls == null -> BondVerdict.UNREACHABLE
            calls == Nexus.CONNECTED -> BondVerdict.CALLS_CONNECTED
            else -> BondVerdict.READY
        }
    }

    /** The LE bond swapped for a BR/EDR one inside the Display's pairing window. */
    @RequiresApi(37)
    private suspend fun rebond(): BondStatus {
        val g = glasses()
        free()
        val verdict = verdict(g)
        if (verdict != BondVerdict.READY) return BondStatus.Probed(verdict)
        val id = companion.id(g.address) ?: throw Stop(BondFailure.NO_COMPANION, g.address)
        val opened = openWindow()
        letGo()
        var paired = false
        try {
            unpair(g, id, listOf(g.address, g.classic))
            val type = try {
                nearby.bondClassic(g.classic, opened + CLASSIC_MS)
            } catch (failed: BondFailed) {
                note("BR/EDR bond failed: ${failed.why}; bonding over LE again")
                nearby.cancelBond(g.classic)
                null
            }
            // A bond ends the window; EXIT_PAIRING_MODE after one shows a pairing failure on the glasses.
            if (type == null) {
                val le = bondLe(g.address)
                comeBack(g.serial, le ?: g.address)
                throw Stop(if (le == null) BondFailure.LOST else BondFailure.RESTORED)
            }
            paired = true
            note("bonded over BR/EDR, type $type; bonded: ${bonded()}")
            leAddresses.update { it + (g.serial to g.address) }
            // The old association names an address no longer bonded; Visor asks for the new one once connected.
            return settle(g, id, g.classic)
        } catch (error: Exception) {
            recover(error, g, if (paired) g.classic else g.address, paired)
        } finally {
            keepLetGo(false)
        }
    }

    /** Back to the LE bond the pair had before [rebond], the classic one again if that fails inside the window. */
    @RequiresApi(37)
    private suspend fun undo(): BondStatus {
        val g = glasses()
        free()
        val le = leAddresses.value[g.serial]?.takeIf { !it.equals(g.address, ignoreCase = true) }
            ?: throw Stop(BondFailure.FAILED, "no LE address kept")
        val id = companion.id(g.address) ?: throw Stop(BondFailure.NO_COMPANION, g.address)
        note("back to the LE bond on $le")
        val opened = openWindow()
        letGo()
        var paired: String? = null
        try {
            unpair(g, id, listOf(g.address))
            val address = bondLe(le)
            if (address == null) {
                val again = try {
                    nearby.bondClassic(g.address, opened + WINDOW_MS)
                    true
                } catch (failed: BondFailed) {
                    note("BR/EDR bond failed: ${failed.why}")
                    false
                }
                comeBack(g.serial, g.address)
                throw Stop(if (again) BondFailure.RESTORED else BondFailure.LOST)
            }
            paired = address
            leAddresses.update { it - g.serial }
            return settle(g, id, address)
        } catch (error: Exception) {
            recover(error, g, paired ?: g.address, paired != null)
        } finally {
            keepLetGo(false)
        }
    }

    /** The old companion association dropped and the session opened on [address]; whether calls then work. */
    @RequiresApi(37)
    private suspend fun settle(g: Glasses, id: Int, address: String): BondStatus {
        note("companion association $id dropped: ${companion.disassociate(id)}")
        return BondStatus.Done(comeBack(g.serial, address) && calls())
    }

    /** A failure inside the pairing window: the pair brought back on [address] while let go, the window closed while unpaired. */
    private suspend fun recover(
        error: Exception,
        g: Glasses,
        address: String,
        paired: Boolean
    ): Nothing {
        if (error is Stop || error is CancellationException) throw error
        note("failed in the pairing window: $error")
        if (guard != null) comeBack(g.serial, address)
        if (!paired) closeWindow()
        throw error
    }

    /** Nothing else may have the glasses or the phone's audio while the bond goes. */
    private fun free() {
        val mode = context.getSystemService(AudioManager::class.java)?.mode
        val call =
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_CALL_SCREENING
        if (call || live.usingWifi || media.importing.value || connection.onWifi) throw Stop(
            BondFailure.BUSY
        )
    }

    /** ENTER_PAIRING_MODE: the Display takes a new bond from any phone for 120 s. Returns when the window opened. */
    private suspend fun openWindow(): Long {
        val answer = nexus.request(Nexus.ENTER_PAIRING_MODE)
        note("pairing mode: ${answer ?: "no answer"}")
        if (Nexus.ok(answer)) return SystemClock.elapsedRealtime()
        if (answer == null) closeWindow()
        throw Stop(
            if (answer == null) BondFailure.UNREACHABLE else BondFailure.REFUSED,
            answer?.toString().orEmpty()
        )
    }

    private suspend fun closeWindow() {
        if (connection.state.value.link != LinkState.READY) return note("no session to close the pairing window; it closes on its own")
        note("pairing mode closed: ${nexus.request(Nexus.EXIT_PAIRING_MODE) ?: "no answer"}")
    }

    /** The session and the LE link let go, and kept so: an LE connect now would pair over LE in the window. */
    private suspend fun letGo() {
        connection.pause("re-pairing")
        keeper.release()
        note("link let go")
        keepLetGo(true)
    }

    private fun keepLetGo(on: Boolean) {
        guard?.cancel()
        guard = if (!on) null else scope.launch {
            connection.state.map { it.link }.distinctUntilChanged().collect { link ->
                if (link == LinkState.DISCONNECTED) return@collect
                note("a reconnect came during the re-pairing; letting go again")
                connection.pause("re-pairing")
                keeper.release()
            }
        }
    }

    /** Has Android remove the bond through association [id], and waits until none of [addresses] is bonded. */
    @RequiresApi(36)
    private suspend fun unpair(g: Glasses, id: Int, addresses: List<String>) {
        note("removing the bond through companion association $id")
        val removed = companion.removeBond(id) { note("removeBond failed: $it") }
        val gone = removed && withTimeoutOrNull(UNPAIR_MS) {
            while (nearby.bondedTypes()
                    .any { (a, _) -> addresses.any { it.equals(a, ignoreCase = true) } }
            ) delay(POLL_MS)
            true
        } == true
        note(if (gone) "bond removed; bonded: ${bonded()}" else if (removed) "the phone still lists the bond" else "the phone did not remove the bond")
        if (gone) return
        comeBack(g.serial, g.address)
        closeWindow()
        throw Stop(BondFailure.UNPAIR_FAILED)
    }

    /** Visor's own LE bond, a scan first so the phone knows [address] as an LE one, as at setup; the address it is kept under. */
    private suspend fun bondLe(address: String): String? {
        val heard = try {
            withTimeoutOrNull(SCAN_MS) {
                nearby.scan()
                    .first { list -> list.any { it.address.equals(address, ignoreCase = true) } }
            } != null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            note("scan failed: ${error.message}")
            false
        }
        note(if (heard) "heard $address" else "did not hear $address; bonding anyway")
        return try {
            nearby.bond(address, newLink = true)
                .also { note("bonded over LE as $it; bonded: ${bonded()}") }
        } catch (failed: BondFailed) {
            note("LE bond failed: ${failed.why}")
            null
        }
    }

    /** The pair kept under [address] from now on, the LE link held and the session opened on it; true once it is up. */
    private suspend fun comeBack(serial: String, address: String): Boolean {
        keepLetGo(false)
        withContext(ioDispatcher) {
            val moved = store.update(serial) {
                if (it.glassesAddress.equals(
                        address,
                        ignoreCase = true
                    )
                ) it else it.copy(glassesAddress = address)
            }
            if (moved) note("pair address now $address")
        }
        pairs.refresh()
        keeper.hold(address)
        connection.restart(scope, GlassesTarget(GlassesLink.Bluetooth(address), serial))
        val up =
            withTimeoutOrNull(SESSION_MS) { connection.state.first { it.link == LinkState.READY } } != null
        note(if (up) "connected again on $address" else "no session on $address yet")
        return up
    }

    /** Whether the Display has HFP to the phone, after one CONNECT_TELEPHONY when it has not. */
    private suspend fun calls(): Boolean {
        var status = Nexus.telephony(nexus.request(Nexus.CHECK_CONNECTED_TELEPHONY))
        note("telephony: ${status ?: "no answer"}")
        if (status == Nexus.CONNECTED) return true
        if (status == Nexus.DISCONNECTED) note(
            "connect telephony: ${
                nexus.request(
                    Nexus.CONNECT_TELEPHONY,
                    millis = TELEPHONY_MS
                ) ?: "no answer"
            }"
        )
        delay(TELEPHONY_MS)
        status = Nexus.telephony(nexus.request(Nexus.CHECK_CONNECTED_TELEPHONY))
        note("telephony: ${status ?: "no answer"}")
        return status == Nexus.CONNECTED
    }

    private fun bonded(): String =
        nearby.bondedTypes().joinToString { "${it.first} type ${it.second}" }.ifEmpty { "none" }

    private fun note(text: String) = log.add("Classic bond: $text")

    private companion object {
        // From ENTER_PAIRING_MODE: the BR/EDR bond gives up here, leaving the LE fallback the rest of the 120 s.
        const val CLASSIC_MS = 60_000L
        const val WINDOW_MS = 120_000L
        const val UNPAIR_MS = 10_000L
        const val SCAN_MS = 10_000L
        const val SESSION_MS = 60_000L
        const val TELEPHONY_MS = 10_000L
        const val POLL_MS = 400L
    }
}
