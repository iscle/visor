package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the advanced screen shows. */
data class AdvancedUiState(
    val glasses: GlassesState,
    val settings: SettingsState,
    val product: Int?,
)

/** What the settings group screen shows. */
data class SettingsGroupUiState(
    val settings: SettingsState,
    val product: Int?,
)

@HiltViewModel
class AdvancedViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val settings: GlassesSettingsRepository,
    private val lastSeen: LastSeenRepository,
    private val media: MediaImportRepository,
) : ViewModel() {
    val product: StateFlow<Int?> = selectedProduct(settings, lastSeen)

    val state: StateFlow<AdvancedUiState> = uiState(connection.state, settings.state, product) {
        AdvancedUiState(connection.state.value, settings.state.value, product.value)
    }

    val groupState: StateFlow<SettingsGroupUiState> = uiState(settings.state, product) {
        SettingsGroupUiState(settings.state.value, product.value)
    }
    val map: SettingsMap get() = settings.map

    fun read(full: Boolean = false) = settings.read(full)

    fun requestBugReport(mode: Int? = null) = media.requestBugReport(mode)
}
