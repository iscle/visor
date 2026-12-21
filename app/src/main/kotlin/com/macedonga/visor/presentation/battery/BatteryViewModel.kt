package com.macedonga.visor.presentation.battery

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.BatteryHistory
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.Standing
import com.macedonga.visor.domain.repository.glasses.BatteryRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/** What the battery screen shows. */
data class BatteryUiState(
    val history: BatteryHistory,
    val last: LastBattery?,
    /** On charge right now, as the glasses say themselves. */
    val charging: Boolean,
    val wakeAt: Int?,
    val adaptiveCharging: Boolean,
    /** The glasses' firmware has adaptive charging, so they ask when the day starts; on older firmware they never do. */
    val adaptiveAsked: Boolean,
    /** The chart's right edge, moved on each minute even when the level holds. */
    val now: Long,
)

@HiltViewModel
class BatteryViewModel @Inject constructor(
    private val battery: BatteryRepository,
    private val connection: GlassesRepository,
    private val lastSeen: LastSeenRepository,
    private val features: FeatureRepository,
) : ViewModel() {
    private val clock = flow { while (true) { emit(System.currentTimeMillis()); delay(60_000) } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), System.currentTimeMillis())

    val state: StateFlow<BatteryUiState> = uiState(battery.history, lastSeen.battery, connection.state, battery.wakeAt, battery.adaptiveCharging, features.state, clock) {
        BatteryUiState(
            history = battery.history.value,
            last = lastSeen.battery.value,
            charging = connection.state.value.deviceState?.battery?.charging == true,
            wakeAt = battery.wakeAt.value,
            adaptiveCharging = battery.adaptiveCharging.value,
            adaptiveAsked = features.state.value.standings[Feature.ADAPTIVE_CHARGING] != Standing.ABSENT,
            now = clock.value,
        )
    }

    fun refresh() = battery.refresh()

    fun setWakeAt(minute: Int?) = battery.setWakeAt(minute)

    fun setAdaptiveCharging(on: Boolean) = battery.setAdaptiveCharging(on)
}
