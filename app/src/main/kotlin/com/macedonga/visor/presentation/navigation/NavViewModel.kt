package com.macedonga.visor.presentation.navigation

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.setup.CompanionRepository
import com.macedonga.visor.domain.repository.setup.FirstRunRepository
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the app's frame shows. */
data class NavUiState(
    /** The Bluetooth address of the glasses while they are connected. */
    val connectedAddress: String?,
)

@HiltViewModel
class NavViewModel @Inject constructor(
    private val glasses: GlassesRepository,
    private val setup: FirstRunRepository,
    private val control: ConnectionControl,
    private val companions: CompanionRepository,
    private val updates: UpdateRepository,
) : ViewModel() {
    val firstRun: Boolean get() = setup.pending

    val state: StateFlow<NavUiState> = uiState(glasses.state) {
        val s = glasses.state.value
        NavUiState((s.target?.link as? GlassesLink.Bluetooth)?.address?.takeIf { s.link == LinkState.READY })
    }

    /** Where the newer version is, if there is one. */
    val updatePage: String? get() = updates.newer.value?.url

    /** The setup was finished or closed: the app opens on the home from now on. */
    fun onboarded() = setup.done()

    fun connect(target: GlassesTarget) = control.start(target)

    /** Visor is in front, also after Android's companion dialog, which returns here. */
    fun resumed() {
        companions.observe()
        control.hearInBackground()
    }

    fun asksForCompanion(address: String): Boolean = companions.firstAsk(address)
}
