package com.macedonga.visor.presentation.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.account.LoginStatus
import com.macedonga.visor.domain.model.band.BandErrand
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
import com.macedonga.visor.domain.repository.glasses.IdentityRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.domain.repository.setup.GlassesScanRepository
import com.macedonga.visor.domain.repository.setup.ProvisioningRepository
import com.macedonga.visor.presentation.settings.Need
import com.macedonga.visor.presentation.stage.StageDebug
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the onboarding screen shows. */
data class OnboardingUiState(
    val status: ProvisionStatus,
    val band: BandPairStatus,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val phone: ThisPhoneRepository,
    private val control: ConnectionControl,
    private val login: LoginRepository,
    private val provisioner: ProvisioningRepository,
    private val nearby: GlassesScanRepository,
    private val store: IdentityRepository,
    private val connection: GlassesRepository,
    private val bandPair: BandPairingRepository,
    private val bandLink: BandRepository,
    private val log: EventLogRepository,
    stageDebug: StageDebug,
) : ViewModel(), OnboardingActions {
    /** The page and the pairing story's second the debug receiver holds the setup on. */
    val debugPage: StateFlow<String?> = stageDebug.onboardingPage.asStateFlow()
    val debugDemoAt: StateFlow<Float?> = stageDebug.demoAt.asStateFlow()

    val state: StateFlow<OnboardingUiState> = uiState(provisioner.status, bandPair.status) {
        OnboardingUiState(provisioner.status.value, bandPair.status.value)
    }

    val loginStatus: StateFlow<LoginStatus> = login.status
    val bandStatus: StateFlow<BandPairStatus> = bandPair.status

    var page by mutableStateOf(Page.WELCOME)
        private set
    private val history = mutableListOf<Page>()

    /** Needs already asked for once on the access page: the walk moves past them, granted or not. */
    var asked by mutableStateOf(emptySet<Need>())
        private set
    private val _heard = MutableStateFlow<List<NearbyPair>>(emptyList())
    val heard: StateFlow<List<NearbyPair>> = _heard.asStateFlow()
    var bonded by mutableStateOf(emptyList<NearbyPair>())
        private set
    var setUpHere by mutableStateOf(emptySet<String>())
        private set
    var bluetoothOff by mutableStateOf(false)
        private set
    var chosen by mutableStateOf<NearbyPair?>(null)
        private set
    var bonding by mutableStateOf(false)
        private set
    private var bondJob: Job? = null
    var bondFailure by mutableStateOf<BondFailed.Why?>(null)
        private set
    /** Meta's login page was opened from here: once logged in, the setup goes on by itself. */
    var loginOpened by mutableStateOf(false)
        private set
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
            bonded = withContext(Dispatchers.IO) { nearby.bonded() }
            setUpHere = withContext(Dispatchers.IO) { runCatching { store.pairs().map { it.address.uppercase() }.toSet() }.getOrDefault(emptySet()) }
            takeWanted(bonded)
            var lastError: String? = null
            while (true) {
                if (!nearby.enabled) {
                    bluetoothOff = true
                    _heard.value = emptyList()
                    delay(1_500)
                    continue
                }
                if (bluetoothOff) bonded = withContext(Dispatchers.IO) { nearby.bonded() }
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
        val build = s.info?.build
        if (s.target?.serial == serial && s.link == LinkState.READY && build != null) isDisplayBuild(build) else null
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
    suspend fun setWrist(left: Boolean): BandErrand
    fun pairBand()
}

/** What the pairing page shows of the glasses around. */
data class PairingUi(val heard: List<NearbyPair>, val bonded: List<NearbyPair>, val bluetoothOff: Boolean, val setUpHere: Set<String>)
