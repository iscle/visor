package com.macedonga.visor.presentation.settings.components

import androidx.compose.runtime.key
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.repository.settings.PinRepository
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What every settings page stands on; [product] is the selected pair's model: as read now, else as it last said. */
data class SettingsHostUiState(
    val glasses: GlassesState,
    val settings: SettingsState,
    val product: Int?,
)

@HiltViewModel
class SettingsHostViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val settings: GlassesSettingsRepository,
    private val pins: PinRepository,
    private val toggles: ToggleRepository,
    private val lastSeen: LastSeenRepository,
) : ViewModel() {
    val state: StateFlow<SettingsHostUiState> = uiState(connection.state, settings.state, lastSeen.product) {
        SettingsHostUiState(connection.state.value, settings.state.value, settings.state.value.product ?: lastSeen.product.value)
    }

    /** Each state of the glasses' settings, for what answers to one following another. */
    val settingsState: StateFlow<SettingsState> = settings.state
    val map: SettingsMap get() = settings.map

    fun value(key: String) = settings.value(key)

    fun write(key: String, value: String) = settings.write(key, value)

    /** What moved since the last read, all of it the first time. */
    fun readSettings() = settings.read(full = settings.state.value.readAt == null)

    fun isPinned(id: String) = pins.has(id)

    fun togglePin(id: String) = pins.toggle(id)

    fun toggle(id: String) = toggles.byId(id)
}
