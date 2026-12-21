package com.macedonga.visor

import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultWakePhraseRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.backup.DefaultBackupRepository
import com.macedonga.visor.data.band.DefaultBandRepository
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.display.DefaultCaptionPackRepository
import com.macedonga.visor.data.display.DefaultCaptionsChoiceRepository
import com.macedonga.visor.data.display.DefaultPrompterScriptRepository
import com.macedonga.visor.data.features.DefaultFeatureRepository
import com.macedonga.visor.data.gallery.DefaultImportChoiceRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.kit.DefaultKitGrantRepository
import com.macedonga.visor.data.kit.DefaultNetworkClientRepository
import com.macedonga.visor.data.kit.DefaultWebAppGrantRepository
import com.macedonga.visor.data.language.DefaultLanguageRepository
import com.macedonga.visor.data.link.DefaultClassicBondRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.live.LiveWifiSession
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.maps.MapsStore
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.notifications.DefaultNotifyAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.pairs.DefaultFrameStyleRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.phone.DefaultCompanionRepository
import com.macedonga.visor.data.phone.DefaultSpotifyRepository
import com.macedonga.visor.data.phone.PhoneActions
import com.macedonga.visor.data.preferences.CardsOnDisplay
import com.macedonga.visor.data.preferences.ConfirmOnDisplay
import com.macedonga.visor.data.preferences.DefaultPinRepository
import com.macedonga.visor.data.preferences.KeepOnGlasses
import com.macedonga.visor.data.preferences.PhoneSteady
import com.macedonga.visor.data.setup.DefaultFirstRunRepository
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.data.update.DefaultStarAskRepository
import com.macedonga.visor.data.update.DefaultUpdateRepository
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.di.Staying
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import okhttp3.OkHttpClient

/** Every class that keeps a setting, and what the tests need to work them; never built into a release. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface StoreReach {
    fun stores(): Stores
    fun httpClient(): OkHttpClient
    fun ktorClient(): HttpClient
    @Staying
    fun stayingKtorClient(): HttpClient
    fun metaGraph(): MetaGraph
    fun assistantRepository(): AssistantRepository
    fun airship(): AirshipReceiver
    fun albums(): DefaultAlbumRepository
    fun answering(): DefaultAssistantRepository
    fun assistantConfig(): DefaultAssistantConfigRepository
    fun backups(): DefaultBackupRepository
    fun band(): DefaultBandRepository
    fun captionPacks(): DefaultCaptionPackRepository
    fun captionsChoices(): DefaultCaptionsChoiceRepository
    fun companions(): DefaultCompanionRepository
    fun cards(): CardsOnDisplay
    fun chatGpt(): DefaultChatGptRepository
    fun classicBond(): DefaultClassicBondRepository
    fun config(): DefaultGlassesConfigRepository
    fun confirm(): ConfirmOnDisplay
    fun connection(): DefaultGlassesRepository
    fun developer(): DefaultDeveloperRepository
    fun features(): DefaultFeatureRepository
    fun firstRun(): DefaultFirstRunRepository
    fun identities(): DefaultOwnedPairsRepository
    fun importChoice(): DefaultImportChoiceRepository
    fun keep(): KeepOnGlasses
    fun kitClients(): DefaultNetworkClientRepository
    fun kitGrants(): DefaultKitGrantRepository
    fun kitWebApps(): DefaultWebAppGrantRepository
    fun languages(): DefaultLanguageRepository
    fun lastSeen(): DefaultLastSeenRepository
    fun live(): DefaultLiveRepository
    fun liveWifi(): LiveWifiSession
    fun liveSettings(): DefaultLiveSettingsRepository
    fun log(): DefaultEventLogRepository
    fun looks(): DefaultFrameStyleRepository
    fun maps(): MapsStore
    fun mcp(): DefaultMcpServerRepository
    fun media(): DefaultMediaImportRepository
    fun metaLogin(): DefaultLoginRepository
    fun notifyApps(): DefaultNotifyAppRepository
    fun notifyChoice(): DefaultNotifyChoiceRepository
    fun phone(): PhoneActions
    fun pins(): DefaultPinRepository
    fun prompter(): DefaultPrompterScriptRepository
    fun settings(): DefaultGlassesSettingsRepository
    fun spotify(): DefaultSpotifyRepository
    fun star(): DefaultStarAskRepository
    fun steady(): PhoneSteady
    fun updates(): DefaultUpdateRepository
    fun wakePhrases(): DefaultWakePhraseRepository
    fun webApps(): DefaultWebAppBluetoothRepository
}
