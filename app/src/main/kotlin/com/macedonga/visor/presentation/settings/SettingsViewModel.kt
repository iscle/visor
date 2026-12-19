package com.macedonga.visor.presentation.settings

import androidx.compose.runtime.key
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.apps.KitGrant
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.model.apps.WebApp
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.band.PairedBand
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.settings.FeaturesState
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.model.settings.VisorToggle
import com.macedonga.visor.domain.model.update.Release
import com.macedonga.visor.domain.repository.apps.KitGrantRepository
import com.macedonga.visor.domain.repository.apps.NetworkClientRepository
import com.macedonga.visor.domain.repository.apps.WebAppRepository
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import com.macedonga.visor.domain.repository.backup.BackupRepository
import com.macedonga.visor.domain.repository.band.PairedBandsRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.media.ImportChoiceRepository
import com.macedonga.visor.domain.repository.media.LiveSettingsRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import com.macedonga.visor.domain.repository.settings.PinRepository
import com.macedonga.visor.domain.repository.settings.SettingsRepository
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the settings screen shows. */
data class SettingsUiState(
    val glasses: GlassesState,
    val settings: SettingsState,
    val product: Int?,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val connection: GlassesRepository,
    private val importChoice: ImportChoiceRepository,
    private val notifyChoice: NotifyChoiceRepository,
    private val apps: NotifyAppRepository,
    private val assistant: AssistantConfigRepository,
    private val live: LiveSettingsRepository,
    private val pins: PinRepository,
    private val toggles: ToggleRepository,
    private val backups: BackupRepository,
    private val updates: UpdateRepository,
    private val features: FeatureRepository,
    private val lastSeen: LastSeenRepository,
    private val bandPeers: PairedBandsRepository,
    private val kitGrants: KitGrantRepository,
    private val networkClients: NetworkClientRepository,
    private val webApps: WebAppRepository,
) : ViewModel() {
    val grants: StateFlow<Map<String, KitGrant>> = kitGrants.all
    val programs: StateFlow<List<NetworkClient>> = networkClients.all
    val networkOn: StateFlow<Boolean> = networkClients.on
    val webAppList: StateFlow<List<WebApp>> = webApps.apps
    val lastBackup: StateFlow<Long?> = backups.last
    val newer: StateFlow<Release?> = updates.newer
    val lastBattery: StateFlow<LastBattery?> = lastSeen.battery
    val pinned: StateFlow<List<String>> = pins.ids
    val unoffered: StateFlow<Set<String>> = toggles.unoffered
    val featuresState: StateFlow<FeaturesState> = features.state
    val config: StateFlow<AssistantConfig> = assistant.config
    val sessionVoices: StateFlow<Set<String>> = assistant.sessionVoices
    val notificationsOn: StateFlow<Boolean> = notifyChoice.enabled
    val mutedApps: StateFlow<Set<String>> = apps.muted
    val glasses: StateFlow<GlassesState> = connection.state
    val pairedBands: StateFlow<List<PairedBand>?> = bandPeers.bands
    val importMode: StateFlow<AutoImport> = importChoice.mode
    val liveSettings: StateFlow<LiveSettings> = live.settings
    val allToggles: List<VisorToggle> get() = toggles.all

    val product: StateFlow<Int?> = selectedProduct(settings, lastSeen)

    val state: StateFlow<SettingsUiState> = uiState(connection.state, settings.state, product) {
        SettingsUiState(connection.state.value, settings.state.value, product.value)
    }
    val map: SettingsMap get() = settings.map

    fun toggle(id: String) = toggles.byId(id)

    fun checkFeatures() = features.check()

    fun movePin(from: Int, to: Int) = pins.move(from, to)

    fun value(key: String) = settings.value(key)

    suspend fun askBands() = bandPeers.ask()
}
