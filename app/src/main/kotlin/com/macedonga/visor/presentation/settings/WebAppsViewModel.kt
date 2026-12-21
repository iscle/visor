package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.apps.AddResult
import com.macedonga.visor.domain.model.apps.CatalogueApp
import com.macedonga.visor.domain.model.apps.WebApp
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.ConfigBusy
import com.macedonga.visor.domain.model.settings.ConfigWrite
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the web apps section shows. */
data class WebAppsUiState(
    val glasses: GlassesState,
    val apps: List<WebApp>,
    val note: Int?,
    val catalogue: CatalogueState,
    val access: Map<String, Set<Scope>>,
    val scanning: Set<String>,
    val toolsOn: Boolean?,
    val toolsSave: Save,
    val configBusy: ConfigBusy?,
    /** The last save of an app's sheet: [Save.Saved] names the app once the glasses have it. */
    val save: Save,
)

/** A change written to the glasses' configuration. */
sealed interface Save {
    data object Idle : Save
    data object Saving : Save
    data class Saved(val key: String) : Save

    /** Why it did not reach the glasses. */
    data class Failed(val why: String) : Save
}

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
    private val toolsOn: StateFlow<Boolean?> = tools.on.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _toolsSave = MutableStateFlow<Save>(Save.Idle)

    fun setTools(on: Boolean) {
        if (_toolsSave.value == Save.Saving) return
        _toolsSave.value = Save.Saving
        viewModelScope.launch {
            try {
                _toolsSave.value = when (val write = tools.set(on)) {
                    ConfigWrite.Sent -> Save.Idle
                    is ConfigWrite.Failed -> Save.Failed(write.why)
                }
            } finally {
                _toolsSave.compareAndSet(Save.Saving, Save.Idle)
            }
        }
    }

    private val apps: StateFlow<List<WebApp>> = webApps.apps

    /** The VDK scopes each web app's origin holds. */
    private val access: StateFlow<Map<String, Set<Scope>>> = kit.grants

    /** The origins allowed to scan for Bluetooth devices. */
    private val bluetoothOrigins: StateFlow<Set<String>> = bluetooth.allowed

    /** What the glasses' configuration is busy with while a save waits on it. */
    private val configBusy: StateFlow<ConfigBusy?> = bluetooth.configBusy.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // A state, so a screen made again after rotation still closes its sheet.
    private val _save = MutableStateFlow<Save>(Save.Idle)

    /**
     * Saves what [app] may do: Visor access reaches Visor through Bluetooth scans, so any scope turns Bluetooth on too.
     * It runs on in the model, so a sheet closed meanwhile cuts no write short.
     */
    fun save(app: WebApp, scan: Boolean, scopes: Set<Scope>) {
        val origin = app.url.webOrigin() ?: return
        if (_save.value == Save.Saving) return
        _save.value = Save.Saving
        viewModelScope.launch {
            try {
                when (val write = bluetooth.allow(app.url, scan || scopes.isNotEmpty())) {
                    is ConfigWrite.Failed -> _save.value = Save.Failed(write.why)
                    ConfigWrite.Sent -> {
                        kit.setScopes(origin, scopes)
                        _save.value = Save.Saved(app.key)
                    }
                }
            } finally {
                _save.compareAndSet(Save.Saving, Save.Idle)
            }
        }
    }

    fun savedSeen() {
        _save.update { if (it is Save.Saved) Save.Idle else it }
    }

    fun clearProblem() {
        _save.update { if (it is Save.Failed) Save.Idle else it }
    }

    // The words for what the last action came to, as a string id.
    private val _note = MutableStateFlow<Int?>(null)
    private val note: StateFlow<Int?> = _note.asStateFlow()

    private val _catalogue = MutableStateFlow<CatalogueState>(CatalogueState.Loading)
    private val catalogue: StateFlow<CatalogueState> = _catalogue.asStateFlow()

    val state: StateFlow<WebAppsUiState> = uiState(
        connection.state, apps, note, catalogue, access, bluetoothOrigins, toolsOn, _toolsSave, configBusy, _save,
    ) {
        WebAppsUiState(
            glasses = connection.state.value,
            apps = apps.value,
            note = note.value,
            catalogue = catalogue.value,
            access = access.value,
            scanning = bluetoothOrigins.value,
            toolsOn = toolsOn.value,
            toolsSave = _toolsSave.value,
            configBusy = configBusy.value,
            save = _save.value,
        )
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
