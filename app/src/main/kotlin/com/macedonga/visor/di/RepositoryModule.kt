package com.macedonga.visor.di

import android.graphics.Bitmap
import com.macedonga.visor.data.account.DefaultAccountLinkRepository
import com.macedonga.visor.data.account.DefaultLinkPromptRepository
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.DefaultModelServiceRepository
import com.macedonga.visor.data.assistant.DefaultVoiceNoteRepository
import com.macedonga.visor.data.assistant.DefaultWakePhraseRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.backup.DefaultBackupRepository
import com.macedonga.visor.data.band.DefaultBandPairingRepository
import com.macedonga.visor.data.band.DefaultBandRecordRepository
import com.macedonga.visor.data.band.DefaultBandRepository
import com.macedonga.visor.data.band.DefaultBandSetupRepository
import com.macedonga.visor.data.band.DefaultPairedBandsRepository
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.display.DefaultCaptionPackRepository
import com.macedonga.visor.data.display.DefaultCaptionsChoiceRepository
import com.macedonga.visor.data.display.DefaultCaptionsRepository
import com.macedonga.visor.data.display.DefaultPrompterScriptRepository
import com.macedonga.visor.data.display.DefaultTeleprompterRepository
import com.macedonga.visor.data.display.DefaultTranscriptRepository
import com.macedonga.visor.data.features.DefaultFeatureRepository
import com.macedonga.visor.data.gallery.DefaultImportChoiceRepository
import com.macedonga.visor.data.gallery.DefaultPhoneLibraryRepository
import com.macedonga.visor.data.gallery.DefaultPhoneShotRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.DefaultWifiNetworkRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.kit.DefaultKitGrantRepository
import com.macedonga.visor.data.kit.DefaultKitNetworkRepository
import com.macedonga.visor.data.kit.DefaultNetworkClientRepository
import com.macedonga.visor.data.kit.DefaultWebAppGrantRepository
import com.macedonga.visor.data.language.DefaultLanguageRepository
import com.macedonga.visor.data.link.DefaultClassicBondRepository
import com.macedonga.visor.data.link.DefaultLinkKindRepository
import com.macedonga.visor.data.live.DefaultLiveFrameRepository
import com.macedonga.visor.data.live.DefaultLiveOutputRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.live.DefaultScreencastRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.log.DefaultLogExportRepository
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.media.DefaultAutoCaptureRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.media.DefaultSensorRepository
import com.macedonga.visor.data.notifications.DefaultInstalledAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.outside.HomeSurfaces
import com.macedonga.visor.data.pairs.DefaultBatteryRepository
import com.macedonga.visor.data.pairs.DefaultFindMyRepository
import com.macedonga.visor.data.pairs.DefaultFrameStyleRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.pairs.DefaultPairRepository
import com.macedonga.visor.data.phone.DefaultCompanionRepository
import com.macedonga.visor.data.phone.DefaultPhoneUserRepository
import com.macedonga.visor.data.phone.DefaultSpotifyRepository
import com.macedonga.visor.data.phone.DefaultThisPhoneRepository
import com.macedonga.visor.data.preferences.DefaultPinRepository
import com.macedonga.visor.data.preferences.DefaultToggleRepository
import com.macedonga.visor.data.reminders.DefaultReminderRepository
import com.macedonga.visor.data.reminders.MetaReminders
import com.macedonga.visor.data.reminders.ReminderAlarms
import com.macedonga.visor.data.reminders.ReminderBell
import com.macedonga.visor.data.reminders.ReminderServer
import com.macedonga.visor.data.setup.DefaultFirstRunRepository
import com.macedonga.visor.data.setup.DefaultGlassesScanRepository
import com.macedonga.visor.data.setup.DefaultProvisioningRepository
import com.macedonga.visor.data.update.DefaultStarAskRepository
import com.macedonga.visor.data.update.DefaultUpdateRepository
import com.macedonga.visor.data.webapps.DefaultAppCatalogueRepository
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.data.webapps.DefaultWebAppRepository
import com.macedonga.visor.data.webapps.DefaultWebAppToolRepository
import com.macedonga.visor.domain.repository.account.AccountLinkRepository
import com.macedonga.visor.domain.repository.account.LinkPromptRepository
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.account.PhoneUserRepository
import com.macedonga.visor.domain.repository.account.SpotifyRepository
import com.macedonga.visor.domain.repository.apps.AppCatalogueRepository
import com.macedonga.visor.domain.repository.apps.DeveloperRepository
import com.macedonga.visor.domain.repository.apps.KitGrantRepository
import com.macedonga.visor.domain.repository.apps.KitNetworkRepository
import com.macedonga.visor.domain.repository.apps.NetworkClientRepository
import com.macedonga.visor.domain.repository.apps.WebAppBluetoothRepository
import com.macedonga.visor.domain.repository.apps.WebAppGrantRepository
import com.macedonga.visor.domain.repository.apps.WebAppRepository
import com.macedonga.visor.domain.repository.apps.WebAppToolRepository
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.assistant.ChatGptRepository
import com.macedonga.visor.domain.repository.assistant.DiaryRepository
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.repository.assistant.McpRepository
import com.macedonga.visor.domain.repository.assistant.McpServerRepository
import com.macedonga.visor.domain.repository.assistant.ModelServiceRepository
import com.macedonga.visor.domain.repository.assistant.ReminderRepository
import com.macedonga.visor.domain.repository.assistant.VoiceNoteRepository
import com.macedonga.visor.domain.repository.assistant.WakePhraseRepository
import com.macedonga.visor.domain.repository.backup.BackupRepository
import com.macedonga.visor.domain.repository.band.BandPairingRepository
import com.macedonga.visor.domain.repository.band.BandRecordRepository
import com.macedonga.visor.domain.repository.band.BandRepository
import com.macedonga.visor.domain.repository.band.BandSetupRepository
import com.macedonga.visor.domain.repository.band.PairedBandsRepository
import com.macedonga.visor.domain.repository.display.CaptionPackRepository
import com.macedonga.visor.domain.repository.display.CaptionsChoiceRepository
import com.macedonga.visor.domain.repository.display.CaptionsRepository
import com.macedonga.visor.domain.repository.display.PrompterScriptRepository
import com.macedonga.visor.domain.repository.display.TeleprompterRepository
import com.macedonga.visor.domain.repository.display.TranscriptRepository
import com.macedonga.visor.domain.repository.glasses.BatteryRepository
import com.macedonga.visor.domain.repository.glasses.ClassicBondRepository
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.FindMyRepository
import com.macedonga.visor.domain.repository.glasses.FrameStyleRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.glasses.LePresenceRepository
import com.macedonga.visor.domain.repository.glasses.LinkKindRepository
import com.macedonga.visor.domain.repository.glasses.OwnedPairsRepository
import com.macedonga.visor.domain.repository.glasses.PairRepository
import com.macedonga.visor.domain.repository.glasses.WifiNetworkRepository
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.domain.repository.log.LogExportRepository
import com.macedonga.visor.domain.repository.log.RequestLogRepository
import com.macedonga.visor.domain.repository.media.AlbumRepository
import com.macedonga.visor.domain.repository.media.AutoCaptureRepository
import com.macedonga.visor.domain.repository.media.ImportChoiceRepository
import com.macedonga.visor.domain.repository.media.LiveFrameRepository
import com.macedonga.visor.domain.repository.media.LiveOutputRepository
import com.macedonga.visor.domain.repository.media.LiveRepository
import com.macedonga.visor.domain.repository.media.LiveSettingsRepository
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.domain.repository.media.PhoneLibraryRepository
import com.macedonga.visor.domain.repository.media.PhoneShotRepository
import com.macedonga.visor.domain.repository.media.PhotoEditRepository
import com.macedonga.visor.domain.repository.media.ScreencastRepository
import com.macedonga.visor.domain.repository.media.SensorRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.domain.repository.settings.GlassesConfigRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.repository.settings.InstalledAppRepository
import com.macedonga.visor.domain.repository.settings.LanguageRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import com.macedonga.visor.domain.repository.settings.PinRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import com.macedonga.visor.domain.repository.setup.CompanionRepository
import com.macedonga.visor.domain.repository.setup.FirstRunRepository
import com.macedonga.visor.domain.repository.setup.GlassesScanRepository
import com.macedonga.visor.domain.repository.setup.ProvisioningRepository
import com.macedonga.visor.domain.repository.update.StarAskRepository
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.entry.EntryComponents
import com.macedonga.visor.entry.GlassesServiceControl
import com.macedonga.visor.entry.WidgetAndTile
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** What each of domain's interfaces is: the service itself, so the app keeps one of each. */
@Module
@InstallIn(SingletonComponent::class)
interface RepositoryModule {
    @Binds
    fun appComponents(it: EntryComponents): AppComponents
    @Binds
    fun accountLinking(it: DefaultAccountLinkRepository): AccountLinkRepository
    @Binds
    fun albums(it: DefaultAlbumRepository): AlbumRepository
    @Binds
    fun appCatalogue(it: DefaultAppCatalogueRepository): AppCatalogueRepository
    @Binds
    fun assistant(it: DefaultAssistantRepository): AssistantRepository
    @Binds
    fun assistantConfigStore(it: DefaultAssistantConfigRepository): AssistantConfigRepository
    @Binds
    fun backups(it: DefaultBackupRepository): BackupRepository
    @Binds
    fun bandLink(it: DefaultBandRepository): BandRepository
    @Binds
    fun bandPair(it: DefaultBandPairingRepository): BandPairingRepository
    @Binds
    fun bandPeers(it: DefaultPairedBandsRepository): PairedBandsRepository
    @Binds
    fun bandSetup(it: DefaultBandSetupRepository): BandSetupRepository
    @Binds
    fun bands(it: DefaultBandRecordRepository): BandRecordRepository
    @Binds
    fun captionPacks(it: DefaultCaptionPackRepository): CaptionPackRepository
    @Binds
    fun captionTranscripts(it: DefaultTranscriptRepository): TranscriptRepository
    @Binds
    fun captions(it: DefaultCaptionsRepository): CaptionsRepository
    @Binds
    fun captionsChoices(it: DefaultCaptionsChoiceRepository): CaptionsChoiceRepository
    @Binds
    fun chatGptPlan(it: DefaultChatGptRepository): ChatGptRepository
    @Binds
    fun classicBond(it: DefaultClassicBondRepository): ClassicBondRepository
    @Binds
    fun developerMode(it: DefaultDeveloperRepository): DeveloperRepository
    @Binds
    fun diary(it: DefaultDiaryRepository): DiaryRepository
    @Binds
    fun eventLog(it: DefaultEventLogRepository): EventLogRepository
    @Binds
    fun features(it: DefaultFeatureRepository): FeatureRepository
    @Binds
    fun companions(it: DefaultCompanionRepository): CompanionRepository
    @Binds
    fun firstRun(it: DefaultFirstRunRepository): FirstRunRepository
    @Binds
    fun glassesConfig(it: DefaultGlassesConfigRepository): GlassesConfigRepository
    @Binds
    fun glassesConnection(it: DefaultGlassesRepository): GlassesRepository
    @Binds
    fun glassesSettings(it: DefaultGlassesSettingsRepository): GlassesSettingsRepository
    @Binds
    fun glassesWifi(it: DefaultWifiNetworkRepository): WifiNetworkRepository
    @Binds
    fun hearing(it: DefaultHearingRepository): HearingRepository
    @Binds
    fun identityStore(it: DefaultOwnedPairsRepository): OwnedPairsRepository
    @Binds
    fun importChoice(it: DefaultImportChoiceRepository): ImportChoiceRepository
    @Binds
    fun installedApps(it: DefaultInstalledAppRepository): InstalledAppRepository<Bitmap>
    @Binds
    fun kitGrants(it: DefaultKitGrantRepository): KitGrantRepository
    @Binds
    fun kitNetwork(it: DefaultKitNetworkRepository): KitNetworkRepository
    @Binds
    fun kitWebApps(it: DefaultWebAppGrantRepository): WebAppGrantRepository
    @Binds
    fun languageInstaller(it: DefaultLanguageRepository): LanguageRepository
    @Binds
    fun battery(it: DefaultBatteryRepository): BatteryRepository
    @Binds
    fun findMy(it: DefaultFindMyRepository): FindMyRepository

    @Binds
    fun reminders(it: DefaultReminderRepository): ReminderRepository

    @Binds
    fun voiceNotes(it: DefaultVoiceNoteRepository): VoiceNoteRepository

    @Binds
    fun autoCapture(it: DefaultAutoCaptureRepository): AutoCaptureRepository

    @Binds
    fun reminderServer(it: MetaReminders): ReminderServer

    @Binds
    fun reminderBell(it: ReminderAlarms): ReminderBell
    @Binds
    fun lastSeen(it: DefaultLastSeenRepository): LastSeenRepository
    @Binds
    fun leKeeper(it: DefaultLePresenceRepository): LePresenceRepository
    @Binds
    fun linkKind(it: DefaultLinkKindRepository): LinkKindRepository
    @Binds
    fun linkPrompt(it: DefaultLinkPromptRepository): LinkPromptRepository
    @Binds
    fun liveOutputs(it: DefaultLiveOutputRepository): LiveOutputRepository
    @Binds
    fun liveSettingsStore(it: DefaultLiveSettingsRepository): LiveSettingsRepository
    @Binds
    fun liveStream(it: DefaultLiveRepository): LiveRepository
    @Binds
    fun logExport(it: DefaultLogExportRepository): LogExportRepository
    @Binds
    fun looks(it: DefaultFrameStyleRepository): FrameStyleRepository<Bitmap>
    @Binds
    fun mcpHub(it: DefaultMcpRepository): McpRepository
    @Binds
    fun mcpStore(it: DefaultMcpServerRepository): McpServerRepository
    @Binds
    fun mediaImport(it: DefaultMediaImportRepository): MediaImportRepository
    @Binds
    fun metaLogin(it: DefaultLoginRepository): LoginRepository
    @Binds
    fun modelServices(it: DefaultModelServiceRepository): ModelServiceRepository
    @Binds
    fun nearbyGlasses(it: DefaultGlassesScanRepository): GlassesScanRepository
    @Binds
    fun networkClients(it: DefaultNetworkClientRepository): NetworkClientRepository
    @Binds
    fun notifyApps(it: DefaultNotifyAppRepository): NotifyAppRepository
    @Binds
    fun notifyChoice(it: DefaultNotifyChoiceRepository): NotifyChoiceRepository
    @Binds
    fun owner(it: DefaultPhoneUserRepository): PhoneUserRepository
    @Binds
    fun pairs(it: DefaultPairRepository): PairRepository
    @Binds
    fun phoneLibrary(it: DefaultPhoneLibraryRepository): PhoneLibraryRepository
    @Binds
    fun pins(it: DefaultPinRepository): PinRepository
    @Binds
    fun prompterScript(it: DefaultPrompterScriptRepository): PrompterScriptRepository
    @Binds
    fun provisioner(it: DefaultProvisioningRepository): ProvisioningRepository
    @Binds
    fun recentShots(it: DefaultPhoneShotRepository): PhoneShotRepository
    @Binds
    fun requestLog(it: DefaultRequestLogRepository): RequestLogRepository
    @Binds
    fun screencast(it: DefaultScreencastRepository): ScreencastRepository
    @Binds
    fun sensorLogs(it: DefaultSensorRepository): SensorRepository
    @Binds
    fun serviceControl(it: GlassesServiceControl): ConnectionControl
    @Binds
    fun spotifySearch(it: DefaultSpotifyRepository): SpotifyRepository
    @Binds
    fun starAsk(it: DefaultStarAskRepository): StarAskRepository
    @Binds
    fun streamReceiver(it: DefaultLiveFrameRepository): LiveFrameRepository
    @Binds
    fun teleprompter(it: DefaultTeleprompterRepository): TeleprompterRepository
    @Binds
    fun thisPhone(it: DefaultThisPhoneRepository): ThisPhoneRepository
    @Binds
    fun updates(it: DefaultUpdateRepository): UpdateRepository
    @Binds
    fun visorToggles(it: DefaultToggleRepository): ToggleRepository
    @Binds
    fun wakePhrases(it: DefaultWakePhraseRepository): WakePhraseRepository
    @Binds
    fun webAppBluetooth(it: DefaultWebAppBluetoothRepository): WebAppBluetoothRepository
    @Binds
    fun webAppTools(it: DefaultWebAppToolRepository): WebAppToolRepository
    @Binds
    fun widgetAndTile(it: WidgetAndTile): HomeSurfaces
    @Binds
    fun webApps(it: DefaultWebAppRepository): WebAppRepository

    companion object {
        @Provides
        fun darkroom(media: DefaultMediaImportRepository): PhotoEditRepository<Bitmap> = media.darkroom
    }
}
