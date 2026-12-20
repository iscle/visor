package com.macedonga.visor.presentation.settings

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.account.LoginStatus
import com.macedonga.visor.domain.model.glasses.GlassesLook
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.KnownPair
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LookProblem
import com.macedonga.visor.domain.model.glasses.PairSeen
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.glasses.BatteryRepository
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.FindMyRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.IdentityRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.glasses.LinkKindRepository
import com.macedonga.visor.domain.repository.glasses.LookRepository
import com.macedonga.visor.domain.repository.settings.SettingsRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the glasses screen shows. */
data class GlassesPageUiState(
    val glasses: GlassesState,
    val running: Boolean,
    val bundles: List<KnownPair>,
    val seen: Map<String, PairSeen>,
    val allLooks: Map<String, GlassesLook>,
    val loginStatus: LoginStatus,
    val overLe: Boolean,
    val settings: SettingsState,
    val look: GlassesLook?,
    val lookAsking: Boolean,
    val lookProblem: LookProblem?,
)

@HiltViewModel
class GlassesPageViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val control: ConnectionControl,
    private val settings: SettingsRepository,
    private val loginRepository: LoginRepository,
    private val kind: LinkKindRepository,
    private val store: IdentityRepository,
    private val lookRepository: LookRepository<ImageBitmap>,
    private val lastSeen: LastSeenRepository,
    private val battery: BatteryRepository,
    private val findMy: FindMyRepository,
) : ViewModel() {
    val lastBattery: StateFlow<LastBattery?> = lastSeen.battery

    private val _glasses = MutableStateFlow<List<KnownPair>>(emptyList())

    /** The glasses set up on this phone. */
    val glasses: StateFlow<List<KnownPair>> = _glasses.asStateFlow()

    val state: StateFlow<GlassesPageUiState> = uiState(
        connection.state,
        connection.running,
        glasses,
        lastSeen.seen,
        lookRepository.all,
        loginRepository.status,
        kind.overLe,
        settings.state,
        lookRepository.look,
        lookRepository.asking,
        lookRepository.problem,
    ) {
        GlassesPageUiState(
            glasses = connection.state.value,
            running = connection.running.value,
            bundles = glasses.value,
            seen = lastSeen.seen.value,
            allLooks = lookRepository.all.value,
            loginStatus = loginRepository.status.value,
            overLe = kind.overLe.value,
            settings = settings.state.value,
            look = lookRepository.look.value,
            lookAsking = lookRepository.asking.value,
            lookProblem = lookRepository.problem.value,
        )
    }
    fun refresh() {
        loginRepository.refresh()
        // The page asks Meta again for a look it does not have yet.
        if (lookRepository.look.value == null && !lookRepository.asking.value) lookRepository.retry()
        viewModelScope.launch(Dispatchers.IO) { reload() }
    }

    fun connect(target: GlassesTarget? = null) = control.start(target)

    fun disconnect() = control.disconnect()

    fun forget(serial: String, then: () -> Unit) {
        control.stop()
        viewModelScope.launch(Dispatchers.IO) {
            store.remove(serial)
            lastSeen.forget(serial)
            battery.forget(serial)
            findMy.forget(serial)
            reload()
            withContext(Dispatchers.Main) { then() }
        }
    }

    private fun reload() {
        _glasses.value = runCatching { store.pairs() }.getOrDefault(emptyList())
    }

    fun lensChoice(serial: String) = lookRepository.lensChoice(serial)

    fun setLens(serial: String, lens: String?) = lookRepository.setLens(serial, lens)

    fun rename(serial: String, name: String) = lastSeen.rename(serial, name)

    fun retryLook() = lookRepository.retry()

    fun logOut() = loginRepository.logOut()

    fun beginLogin() = loginRepository.begin()
}
