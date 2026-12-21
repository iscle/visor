package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.apps.AddResult
import com.macedonga.visor.domain.model.apps.CatalogueApp
import com.macedonga.visor.domain.model.apps.WebApp
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.repository.apps.AppCatalogueRepository
import com.macedonga.visor.domain.repository.apps.WebAppBluetoothRepository
import com.macedonga.visor.domain.repository.apps.WebAppGrantRepository
import com.macedonga.visor.domain.repository.apps.WebAppRepository
import com.macedonga.visor.domain.repository.apps.WebAppToolRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.util.uiState
import com.macedonga.visor.util.webOrigin
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the web apps section shows. */
data class WebAppsUiState(
    val glasses: GlassesState,
    val apps: List<WebApp>,
    val note: Int?,
    val catalogue: CatalogueState,
    val access: Map<String, Set<Scope>>,
    val scanning: Set<String>,
)

@HiltViewModel
class WebAppsViewModel @Inject constructor(
    private val webApps: WebAppRepository,
    private val connection: GlassesRepository,
    private val meta: AppCatalogueRepository,
    private val bluetooth: WebAppBluetoothRepository,
    private val kit: WebAppGrantRepository,
    private val tools: WebAppToolRepository,
) : ViewModel() {
    /** Whether web apps' tools reach the assistant; null before the glasses' configuration was read. */
    val toolsOn: StateFlow<Boolean?> = tools.on.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _toolsSaving = MutableStateFlow(false)
    val toolsSaving: StateFlow<Boolean> = _toolsSaving.asStateFlow()
    private val _toolsProblem = MutableStateFlow<String?>(null)
    val toolsProblem: StateFlow<String?> = _toolsProblem.asStateFlow()

    fun setTools(on: Boolean) {
        if (_toolsSaving.value) return
        _toolsSaving.value = true
        _toolsProblem.value = null
        viewModelScope.launch {
            try {
                _toolsProblem.value = tools.set(on)
            } finally {
                _toolsSaving.value = false
            }
        }
    }

    private val apps: StateFlow<List<WebApp>> = webApps.apps

    /** The VDK scopes each web app's origin holds. */
    val access: StateFlow<Map<String, Set<Scope>>> = kit.grants

    /** The origins allowed to scan for Bluetooth devices. */
    val bluetoothOrigins: StateFlow<Set<String>> = bluetooth.allowed

    /** What the glasses' configuration is busy with while a save waits on it. */
    val configBusy: StateFlow<ConfigBusy?> = bluetooth.configBusy.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    // Why the last save did not reach the glasses.
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /**
     * Saves what [app] may do: Visor access reaches Visor through Bluetooth scans, so any scope turns Bluetooth on too.
     * [saved] names the app once the glasses have it. It runs on in the model, so a sheet closed meanwhile cuts no write short.
     */
    fun save(app: WebApp, scan: Boolean, scopes: Set<Scope>) {
        val origin = app.url.webOrigin() ?: return
        if (_saving.value) return
        _saving.value = true
        _problem.value = null
        viewModelScope.launch {
            try {
                val why = bluetooth.allow(app.url, scan || scopes.isNotEmpty())
                if (why != null) {
                    _problem.value = why
                    return@launch
                }
                kit.setScopes(origin, scopes)
                _saved.value = app.key
            } finally {
                _saving.value = false
            }
        }
    }

    // The key of the app whose save last reached the glasses: state, so a screen made again after rotation still closes its sheet.
    private val _saved = MutableStateFlow<String?>(null)
    val saved: StateFlow<String?> = _saved.asStateFlow()

    fun savedSeen() {
        _saved.value = null
    }

    fun clearProblem() {
        _problem.value = null
    }

    // The words for what the last action came to, as a string id.
    private val _note = MutableStateFlow<Int?>(null)
    private val note: StateFlow<Int?> = _note.asStateFlow()

    private val _catalogue = MutableStateFlow<CatalogueState>(CatalogueState.Loading)
    private val catalogue: StateFlow<CatalogueState> = _catalogue.asStateFlow()

    val state: StateFlow<WebAppsUiState> = uiState(connection.state, apps, note, catalogue, access, bluetoothOrigins) {
        WebAppsUiState(connection.state.value, apps.value, note.value, catalogue.value, access.value, bluetoothOrigins.value)
    }
    fun add(name: String, url: String) {
        _note.value = noteOf(webApps.add(name, url))
    }

    fun clearNote() {
        _note.value = null
    }

    /** Fetch Meta's list for these glasses, with the user's Meta login. */
    fun browse() {
        _note.value = null
        val info = connection.state.value.buildInfo
        if (info == null || info.wearablesRelease.isEmpty()) {
            _catalogue.value = CatalogueState.Failed
            return
        }
        _catalogue.value = CatalogueState.Loading
        viewModelScope.launch {
            _catalogue.value = runSuspendCatching {
                meta.fetch(info.serial, info.wearablesRelease)
            }.fold({ CatalogueState.Loaded(it) }, { CatalogueState.Failed })
        }
    }

    fun addFromCatalogue(app: CatalogueApp) {
        _note.value = noteOf(webApps.add(app.name, app.url, app.manifest))
    }

    /** Takes [app] off the glasses, and what it was allowed with it once no other app shares its origin. */
    fun remove(app: WebApp) {
        if (!webApps.remove(app.key)) {
            _note.value = R.string.connect_first
            return
        }
        _note.value = null
        val origin = app.url.webOrigin() ?: return
        if (apps.value.any { it.key != app.key && it.url.webOrigin() == origin }) return
        kit.setScopes(origin, emptySet())
        if (origin in bluetooth.allowed.value) viewModelScope.launch { bluetooth.allow(app.url, false) }
    }

    private fun noteOf(result: AddResult): Int? = when (result) {
        AddResult.ADDED, AddResult.EXISTS -> null
        AddResult.NOT_HTTPS -> R.string.webapps_not_https
        AddResult.FULL -> R.string.webapps_full
        AddResult.NOT_CONNECTED -> R.string.connect_first
        AddResult.UNREADABLE -> R.string.webapps_unreadable
    }
}
