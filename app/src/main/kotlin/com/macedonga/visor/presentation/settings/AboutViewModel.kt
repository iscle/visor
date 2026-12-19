package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.update.Release
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the about screen shows. */
data class AboutUiState(
    val glasses: GlassesState,
    val newer: Release?,
    val looking: Boolean,
)

@HiltViewModel
class AboutViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val updates: UpdateRepository,
) : ViewModel() {
    val state: StateFlow<AboutUiState> = uiState(connection.state, updates.newer, updates.enabled) {
        AboutUiState(connection.state.value, updates.newer.value, updates.enabled.value)
    }

    fun setEnabled(on: Boolean) = updates.setEnabled(on)
}
