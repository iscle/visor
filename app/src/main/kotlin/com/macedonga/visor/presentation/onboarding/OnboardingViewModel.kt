package com.macedonga.visor.presentation.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.account.LoginStatus
import com.macedonga.visor.domain.model.band.BandOutcome
import com.macedonga.visor.domain.model.band.BandPairStatus
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.setup.BondFailed
import com.macedonga.visor.domain.model.setup.NearbyPair
import com.macedonga.visor.domain.model.setup.ProvisionStatus
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.band.BandPairingRepository
import com.macedonga.visor.domain.repository.band.BandRepository
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.OwnedPairsRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.domain.repository.setup.GlassesScanRepository
import com.macedonga.visor.domain.repository.setup.ProvisioningRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.presentation.settings.Need
import com.macedonga.visor.presentation.stage.StageDebug
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the setup's walk stands: the page and what it learned on the way. */
data class SetupWalk(
    val page: Page = Page.WELCOME,
    /** Needs already asked for once on the access page: the walk moves past them, granted or not. */
    val asked: Set<Need> = emptySet(),
    val bonded: List<NearbyPair> = emptyList(),
    val setUpHere: Set<String> = emptySet(),
    val bluetoothOff: Boolean = false,
    val chosen: NearbyPair? = null,
    val bonding: Boolean = false,
    val bondFailure: BondFailed.Why? = null,
    /** Meta's login page was opened from here: once logged in, the setup goes on by itself. */
    val loginOpened: Boolean = false,
)

/** What the onboarding screen shows. */
data class OnboardingUiState(
    val status: ProvisionStatus,
    val band: BandPairStatus,
    val walk: SetupWalk,
    val login: LoginStatus,
    val heard: List<NearbyPair>,
    /** The page and the pairing story's second the debug receiver holds the setup on. */
    val debugPage: String?,
    val debugDemoAt: Float?,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val phone: ThisPhoneRepository,
    private val control: ConnectionControl,
    private val login: LoginRepository,
    private val provisioner: ProvisioningRepository,
    private val nearby: GlassesScanRepository,
    private val store: OwnedPairsRepository,
    private val connection: GlassesRepository,
    private val bandPair: BandPairingRepository,
    private val bandLink: BandRepository,
    private val log: EventLogRepository,
    stageDebug: StageDebug,
) : ViewModel(), OnboardingActions {
    private val walk = MutableStateFlow(SetupWalk())
    private val _heard = MutableStateFlow<List<NearbyPair>>(emptyList())
    private val history = mutableListOf<Page>()
    private var bondJob: Job? = null

    val state: StateFlow<OnboardingUiState> = uiState(
        provisioner.status, bandPair.status, walk, login.status, _heard, stageDebug.onboardingPage, stageDebug.demoAt,
    ) {
        OnboardingUiState(
            status = provisioner.status.value,
            band = bandPair.status.value,
            walk = walk.value,
            login = login.status.value,
            heard = _heard.value,
            debugPage = stageDebug.onboardingPage.value,
            debugDemoAt = stageDebug.demoAt.value,
        )
    }

    // The walk's parts, read and set where the setup's logic needs them.
    private var page: Page get() = walk.value.page; set(v) = walk.update { it.copy(page = v) }
    private var asked: Set<Need> get() = walk.value.asked; set(v) = walk.update { it.copy(asked = v) }
    private var bonded: List<NearbyPair> get() = walk.value.bonded; set(v) = walk.update { it.copy(bonded = v) }
    private var setUpHere: Set<String> get() = walk.value.setUpHere; set(v) = walk.update { it.copy(setUpHere = v) }
    private var bluetoothOff: Boolean get() = walk.value.bluetoothOff; set(v) = walk.update { it.copy(bluetoothOff = v) }
    private var chosen: NearbyPair? get() = walk.value.chosen; set(v) = walk.update { it.copy(chosen = v) }
    private var bonding: Boolean get() = walk.value.bonding; set(v) = walk.update { it.copy(bonding = v) }
    private var bondFailure: BondFailed.Why? get() = walk.value.bondFailure; set(v) = walk.update { it.copy(bondFailure = v) }
    private var loginOpened: Boolean get() = walk.value.loginOpened; set(v) = walk.update { it.copy(loginOpened = v) }

    private var watching: Job? = null
    private var firstRun = false
    // Setting a known pair up again: it is taken as soon as it is found, bonded or heard, with nothing to pick.
    private var wanted: String? = null

    private var visit: String? = null

    /**
     * A fresh setup, once per [visit]: from the welcome on the first run, otherwise from the first page with something to
     * do. The model outlives the screen, so each opening of it is a visit of its own; back from the login page is not.
     */
    fun begin(visit: String, welcome: Boolean, changeOwner: Boolean, address: String? = null) {
        if (visit == this.visit) return
        this.visit = visit
        wanted = address
        history.clear()
        asked = emptySet()
        loginOpened = false
        chosen = null
        bondFailure = null
        provisioner.reset()
        login.refresh()
        firstRun = welcome
        page = when {
            welcome -> Page.WELCOME
            // Changing owner starts at the login, whoever is logged in now.
            changeOwner -> Page.LOGIN
            else -> after(Page.WELCOME)
        }
    }

    override fun next() = go(after(page))

    /** [need] was asked for or skipped: the walk moves past it. */
    override fun answered(need: Need) {
        asked += need
    }

    /** Meta's login page opens from here. */
    override fun openLogin() {
        loginOpened = true
        beginLogin()
    }

    /** Back from it, logged in. */
    override fun loggedIn() {
        loginOpened = false
        next()
    }

    fun go(to: Page) {
        if (to == page) return
        // A known pair this phone is bonded to needs no pairing page: straight to linking it.
        val known = if (to == Page.PAIRING && chosen == null) wanted?.let { a ->
            nearby.bonded().firstOrNull { it.address.equals(a, ignoreCase = true) }
        } else null
        history += page
        if (known != null) {
            history += Page.PAIRING
            chosen = known
            page = Page.LINKING
            link()
            return
        }
        page = to
    }

    /** One page back; false when there is none, and the setup should close. */
    override fun back(): Boolean {
        page = history.removeLastOrNull() ?: return false
        return true
    }

    private fun after(from: Page): Page = when {
        from == Page.WELCOME -> if (firstRun || !phone.nearbyAllowed()) Page.ACCESS else after(Page.ACCESS)
        from == Page.ACCESS && login.status.value != LoginStatus.LoggedIn -> Page.LOGIN
        from.ordinal < Page.PAIRING.ordinal -> Page.PAIRING
        else -> Page.LINKING
    }

    /** Listens for glasses while the pairing page is up. */
    override fun watch() {
        watching?.cancel()
        watching = viewModelScope.launch {
            bonded = nearby.bonded()
            setUpHere = runSuspendCatching { store.pairs().map { it.address.uppercase() }.toSet() }.getOrDefault(emptySet())
            takeWanted(bonded)
            var lastError: String? = null
            while (true) {
                if (!nearby.enabled) {
                    bluetoothOff = true
                    _heard.value = emptyList()
                    delay(1_500)
                    continue
                }
                if (bluetoothOff) bonded = nearby.bonded()
                bluetoothOff = false
                try {
                    nearby.scan().collect { found ->
                        _heard.value = found
                        takeWanted(found)
                    }
                } catch (stop: CancellationException) {
                    throw stop
                } catch (failed: Exception) {
                    if (failed.message != lastError) {
                        lastError = failed.message
                        log.add("Setup: scan failed: ${failed.message}")
                    }
                    if (nearby.enabled) delay(3_000)
                }
            }
        }
    }

    private fun takeWanted(found: List<NearbyPair>) {
        val known = wanted?.let { a -> found.firstOrNull { it.address.equals(a, ignoreCase = true) } } ?: return
        if (chosen == null && page == Page.PAIRING) choose(known)
    }

    override fun stopWatching() {
        watching?.cancel()
        watching = null
    }

    override fun choose(pair: NearbyPair) {
        chosen = pair
        go(Page.LINKING)
        link()
    }

    /** The pair is owned by another account: log out and back to the login, with back going to the pairing page. */
    override fun otherAccount() {
        provisioner.reset()
        login.logOut()
        chosen = null
        page = Page.LOGIN
    }

    /** The pair just set up, connected at once so a Display can be told apart and its band paired. */
    override fun connect(target: GlassesTarget) = control.start(target)

    /** True for a Display, false for other glasses, null until the session with [serial] is up. */
    override fun display(serial: String): Flow<Boolean?> = connection.state.map { s ->
        val build = s.buildInfo?.build
        if (s.target?.serial == serial && s.link == LinkState.READY && build != null) build.isDisplayBuild() else null
    }.distinctUntilChanged()

    override fun toBand() {
        bandPair.reset()
        go(Page.BAND)
    }

    /** Bond the chosen pair if it is not, then make this phone its owner. */
    override fun link() {
        val pair = chosen ?: return
        bondFailure = null
        provisioner.reset()
        bondJob = viewModelScope.launch {
            bonding = true
            val address = try {
                nearby.bond(pair.address, newLink = true)
            } catch (failed: BondFailed) {
                bondFailure = failed.why
                return@launch
            } finally {
                bonding = false
            }
            provisioner.start(address)
        }
    }

    /** Gives up a bond still waiting on the glasses. */
    fun stopBond() {
        if (!bonding) return
        bondJob?.cancel()
        chosen?.let { nearby.cancelBond(it.address) }
    }

    override fun resetBand() = bandPair.reset()

    override fun resetSetup() = provisioner.reset()

    fun beginLogin() = login.begin()

    override fun logOut() = login.logOut()

    override suspend fun setWrist(left: Boolean) = bandLink.setWrist(left)

    override fun pairBand() = bandPair.start()
}

/** What the setup's pages can do. */
interface OnboardingActions {
    fun next()
    fun answered(need: Need)
    fun openLogin()
    fun loggedIn()
    fun logOut()
    fun watch()
    fun stopWatching()
    fun choose(pair: NearbyPair)
    fun back(): Boolean
    fun link()
    fun connect(target: GlassesTarget)
    fun display(serial: String): Flow<Boolean?>
    fun resetSetup()
    fun otherAccount()
    fun toBand()
    fun resetBand()
    suspend fun setWrist(left: Boolean): BandOutcome
    fun pairBand()
}

/** What the pairing page shows of the glasses around. */
data class PairingUi(val heard: List<NearbyPair>, val bonded: List<NearbyPair>, val bluetoothOff: Boolean, val setUpHere: Set<String>)
