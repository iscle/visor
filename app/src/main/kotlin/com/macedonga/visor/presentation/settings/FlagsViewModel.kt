package com.macedonga.visor.presentation.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.ConfigState
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesConfigRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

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
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _notes = MutableStateFlow<Map<String, FlagNote>>(emptyMap())

    /** What each checked param does. */
    val notes: StateFlow<Map<String, FlagNote>> = _notes.asStateFlow()

    val state: StateFlow<FlagsUiState> = uiState(config.state, notes, connection.state) {
        FlagsUiState(config.state.value, notes.value, connection.state.value)
    }
    init {
        viewModelScope.launch(Dispatchers.IO) { _notes.value = runCatching { parseNotes() }.getOrDefault(emptyMap()) }
    }

    private fun parseNotes(): Map<String, FlagNote> {
        val json = JSONObject(context.assets.open("mobileconfig_notes.json").bufferedReader().use { it.readText() })
        return json.keys().asSequence().associateWith { k ->
            json.getJSONObject(k).let { FlagNote(it.getString("product"), it.getString("does"), it.optString("change").ifEmpty { null }) }
        }
    }

    fun read(asked: Boolean = false) = config.read(asked)

    fun apply(changes: Map<String, Any>) = config.apply(changes)

    fun restore() = config.restore()
}

class FlagNote(val product: String, val does: String, val change: String?)
