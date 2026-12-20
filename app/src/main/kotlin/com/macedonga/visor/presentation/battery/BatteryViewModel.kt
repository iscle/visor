package com.macedonga.visor.presentation.battery

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.BatteryHistory
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.repository.glasses.BatteryRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the battery screen shows. */
data class BatteryUiState(
    val history: BatteryHistory,
    val last: LastBattery?,
    /** On charge right now, as the glasses say themselves. */
    val charging: Boolean,
    val wakeAt: Int?,
)

@HiltViewModel
class BatteryViewModel @Inject constructor(
    private val battery: BatteryRepository,
    private val connection: GlassesRepository,
    private val lastSeen: LastSeenRepository,
) : ViewModel() {
    val state: StateFlow<BatteryUiState> = uiState(battery.history, lastSeen.battery, connection.state, battery.wakeAt) {
        BatteryUiState(
            history = battery.history.value,
            last = lastSeen.battery.value,
            charging = connection.state.value.device?.battery?.charging == true,
            wakeAt = battery.wakeAt.value,
        )
    }

    fun refresh() = battery.refresh()

    fun setWakeAt(minute: Int?) = battery.setWakeAt(minute)
}
