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
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import com.macedonga.visor.domain.repository.settings.PinRepository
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
    private val settings: GlassesSettingsRepository,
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
) : ViewModel(), TileActions, SettingsSummaries {
    override val grants: StateFlow<Map<String, KitGrant>> = kitGrants.all
    override val programs: StateFlow<List<NetworkClient>> = networkClients.all
    override val networkOn: StateFlow<Boolean> = networkClients.on
    override val webAppList: StateFlow<List<WebApp>> = webApps.apps
    val lastBackup: StateFlow<Long?> = backups.last
    val newer: StateFlow<Release?> = updates.newer
    val lastBattery: StateFlow<LastBattery?> = lastSeen.battery
    val pinned: StateFlow<List<String>> = pins.ids
    override val unoffered: StateFlow<Set<String>> = toggles.unoffered
    override val featuresState: StateFlow<FeaturesState> = features.state
    override val config: StateFlow<AssistantConfig> = assistant.config
    override val sessionVoices: StateFlow<Set<String>> = assistant.sessionVoices
    override val notificationsOn: StateFlow<Boolean> = notifyChoice.enabled
    override val mutedApps: StateFlow<Set<String>> = apps.muted
    override val glasses: StateFlow<GlassesState> = connection.state
    override val pairedBands: StateFlow<List<PairedBand>?> = bandPeers.bands
    override val importMode: StateFlow<AutoImport> = importChoice.mode
    override val liveSettings: StateFlow<LiveSettings> = live.settings
    override val allToggles: List<VisorToggle> get() = toggles.all

    val product: StateFlow<Int?> = selectedProduct(settings, lastSeen)

    val state: StateFlow<SettingsUiState> = uiState(connection.state, settings.state, product) {
        SettingsUiState(connection.state.value, settings.state.value, product.value)
    }
    override val map: SettingsMap get() = settings.map

    override fun toggle(id: String): VisorToggle? = toggles.byId(id)

    override fun checkFeatures() = features.check()

    override fun movePin(from: Int, to: Int) = pins.move(from, to)

    override fun value(key: String): String? = settings.value(key)

    override suspend fun askBands() = bandPeers.ask()
}

/** What the pinned tiles can do. */
interface TileActions {
    fun toggle(id: String): VisorToggle?
    fun checkFeatures()
    fun movePin(from: Int, to: Int)
}

/** What the pinned tiles show. */
data class TilesUi(val pinned: List<String>, val unoffered: Set<String>, val features: FeaturesState)

/** What the settings' summaries and search read: each collects only what its own topic shows. */
interface SettingsSummaries {
    val allToggles: List<VisorToggle>
    val config: StateFlow<AssistantConfig>
    val featuresState: StateFlow<FeaturesState>
    val glasses: StateFlow<GlassesState>
    val grants: StateFlow<Map<String, KitGrant>>
    val importMode: StateFlow<AutoImport>
    val liveSettings: StateFlow<LiveSettings>
    val map: SettingsMap
    val mutedApps: StateFlow<Set<String>>
    val networkOn: StateFlow<Boolean>
    val notificationsOn: StateFlow<Boolean>
    val pairedBands: StateFlow<List<PairedBand>?>
    val programs: StateFlow<List<NetworkClient>>
    val sessionVoices: StateFlow<Set<String>>
    val unoffered: StateFlow<Set<String>>
    val webAppList: StateFlow<List<WebApp>>
    fun value(key: String): String?
    suspend fun askBands()
}
