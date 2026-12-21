package com.macedonga.visor.presentation.settings

import com.macedonga.visor.domain.model.settings.FlagNote
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.ConfigState
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesConfigRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the flags screen shows. */
data class FlagsUiState(
    val config: ConfigState,
    val notes: Map<String, FlagNote>,
    val glasses: GlassesState,
)

@HiltViewModel
class FlagsViewModel @Inject constructor(
    private val config: GlassesConfigRepository,
    private val connection: GlassesRepository,
) : ViewModel() {
    private val _notes = MutableStateFlow<Map<String, FlagNote>>(emptyMap())

    /** What each checked param does. */
    private val notes: StateFlow<Map<String, FlagNote>> = _notes.asStateFlow()

    val state: StateFlow<FlagsUiState> = uiState(config.state, notes, connection.state) {
        FlagsUiState(config.state.value, notes.value, connection.state.value)
    }
    init {
        viewModelScope.launch { _notes.value = config.notes() }
    }

    fun read(asked: Boolean = false) = config.read(asked)

    fun apply(changes: Map<String, McValue>) = config.apply(changes)

    fun restore() = config.restore()
}
