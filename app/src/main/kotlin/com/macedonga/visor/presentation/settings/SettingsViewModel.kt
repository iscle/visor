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

/** What the settings screen shows, its summaries and search included. */
data class SettingsUiState(
    val glasses: GlassesState,
    val settings: SettingsState,
    val product: Int?,
    val grants: Map<String, KitGrant>,
    val programs: List<NetworkClient>,
    val networkOn: Boolean,
    val webApps: List<WebApp>,
    val lastBackup: Long?,
    val newer: Release?,
    val lastBattery: LastBattery?,
    val pinned: List<String>,
    val unoffered: Set<String>,
    val features: FeaturesState,
    val config: AssistantConfig,
    val sessionVoices: Set<String>,
    val notificationsOn: Boolean,
    val mutedApps: Set<String>,
    val pairedBands: List<PairedBand>?,
    val importMode: AutoImport,
    val liveSettings: LiveSettings,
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
    private val product: StateFlow<Int?> = selectedProduct(settings, lastSeen)

    val state: StateFlow<SettingsUiState> = uiState(
        connection.state, settings.state, product, kitGrants.all, networkClients.all, networkClients.on, webApps.apps,
        backups.last, updates.newer, lastSeen.battery, pins.ids, toggles.unoffered, features.state, assistant.config,
        assistant.sessionVoices, notifyChoice.enabled, apps.muted, bandPeers.bands, importChoice.mode, live.settings,
    ) {
        SettingsUiState(
            glasses = connection.state.value,
            settings = settings.state.value,
            product = product.value,
            grants = kitGrants.all.value,
            programs = networkClients.all.value,
            networkOn = networkClients.on.value,
            webApps = webApps.apps.value,
            lastBackup = backups.last.value,
            newer = updates.newer.value,
            lastBattery = lastSeen.battery.value,
            pinned = pins.ids.value,
            unoffered = toggles.unoffered.value,
            features = features.state.value,
            config = assistant.config.value,
            sessionVoices = assistant.sessionVoices.value,
            notificationsOn = notifyChoice.enabled.value,
            mutedApps = apps.muted.value,
            pairedBands = bandPeers.bands.value,
            importMode = importChoice.mode.value,
            liveSettings = live.settings.value,
        )
    }

    override val allToggles: List<VisorToggle> get() = toggles.all

    override val map: SettingsMap get() = settings.map

    override fun toggle(id: String): VisorToggle? = toggles.byId(id)

    override fun checkFeatures() = features.check()

    override fun movePin(from: Int, to: Int) = pins.move(from, to)

    override fun value(key: String): String? = settings.value(key)

    override suspend fun askBands() = bandPeers.ask()
}

/** What the pinned tiles can do. */
interface TileActions {
    val map: SettingsMap
    fun toggle(id: String): VisorToggle?
    fun checkFeatures()
    fun movePin(from: Int, to: Int)
}

/** What the pinned tiles show. */
data class TilesUi(val pinned: List<String>, val unoffered: Set<String>, val features: FeaturesState, val product: Int?)

/** What the settings' summaries and search ask of the settings, beside what [SettingsUiState] holds. */
interface SettingsSummaries {
    val allToggles: List<VisorToggle>
    val map: SettingsMap
    fun value(key: String): String?
    suspend fun askBands()
}
