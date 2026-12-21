package com.macedonga.visor

import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.backup.DefaultBackupRepository
import com.macedonga.visor.data.band.DefaultBandRecordRepository
import com.macedonga.visor.data.band.DefaultBandRepository
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.display.DefaultCaptionsRepository
import com.macedonga.visor.data.display.DefaultTranscriptRepository
import com.macedonga.visor.data.features.DefaultFeatureRepository
import com.macedonga.visor.data.gallery.DefaultImportChoiceRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.internet.BloksRelay
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.kit.DefaultKitGrantRepository
import com.macedonga.visor.data.kit.DefaultKitNetworkRepository
import com.macedonga.visor.data.kit.DefaultNetworkClientRepository
import com.macedonga.visor.data.kit.DefaultWebAppGrantRepository
import com.macedonga.visor.data.kit.KitRoutes
import com.macedonga.visor.data.kit.KitTools
import com.macedonga.visor.data.kit.KitWebhooks
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.maps.MapsConstellation
import com.macedonga.visor.data.maps.PlaceSearch
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.notifications.DefaultNotifyAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.pairs.DefaultFrameStyleRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.pairs.DefaultPairRepository
import com.macedonga.visor.data.phone.DefaultSpotifyRepository
import com.macedonga.visor.data.phone.PhoneCalls
import com.macedonga.visor.data.preferences.DefaultPinRepository
import com.macedonga.visor.data.toolkit.BriefingCards
import com.macedonga.visor.data.toolkit.ToolkitStore
import com.macedonga.visor.data.update.DefaultUpdateRepository
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.data.webapps.Panels
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** What the JSON tests take from the graph; never built into a release. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface JsonReach {
    fun backups(): DefaultBackupRepository
    fun assistantConfigStore(): DefaultAssistantConfigRepository
    fun identityStore(): DefaultOwnedPairsRepository
    fun diary(): DefaultDiaryRepository
    fun mcpHub(): DefaultMcpRepository
    fun mcpStore(): DefaultMcpServerRepository
    fun chatGptPlan(): DefaultChatGptRepository
    fun timers(): Timers
    fun glassesConnection(): DefaultGlassesRepository
    fun glassesConfig(): DefaultGlassesConfigRepository
    fun glassesSettings(): DefaultGlassesSettingsRepository
    fun mediaImport(): DefaultMediaImportRepository
    fun bands(): DefaultBandRecordRepository
    fun toolkitStore(): ToolkitStore
    fun networkClients(): DefaultNetworkClientRepository
    fun kitNetwork(): DefaultKitNetworkRepository
    fun kitRoutes(): KitRoutes
    fun bandLink(): DefaultBandRepository
    fun kitGrants(): DefaultKitGrantRepository
    fun kitWebApps(): DefaultWebAppGrantRepository
    fun kitTools(): KitTools
    fun kitWebhooks(): KitWebhooks
    fun looks(): DefaultFrameStyleRepository
    fun lastSeen(): DefaultLastSeenRepository
    fun captionTranscripts(): DefaultTranscriptRepository
    fun captions(): DefaultCaptionsRepository
    fun metaLogin(): DefaultLoginRepository
    fun spotifySearch(): DefaultSpotifyRepository
    fun panels(): Panels
    fun bloksRelay(): BloksRelay
    fun dataFetcher(): DataFetcher
    fun phoneCalls(): PhoneCalls
    fun placeSearch(): PlaceSearch
    fun mapsConstellation(): MapsConstellation
    fun webAppBluetooth(): DefaultWebAppBluetoothRepository
    fun updates(): DefaultUpdateRepository
    fun briefingCards(): BriefingCards
    fun developerMode(): DefaultDeveloperRepository
    fun pins(): DefaultPinRepository
    fun notifyApps(): DefaultNotifyAppRepository
    fun notifyChoice(): DefaultNotifyChoiceRepository
    fun albums(): DefaultAlbumRepository
    fun features(): DefaultFeatureRepository
    fun liveSettingsStore(): DefaultLiveSettingsRepository
    fun importChoice(): DefaultImportChoiceRepository
    fun eventLog(): DefaultEventLogRepository
    fun pairs(): DefaultPairRepository
    fun metaAssistant(): DefaultAssistantRepository
}
