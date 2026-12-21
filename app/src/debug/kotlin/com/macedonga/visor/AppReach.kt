package com.macedonga.visor

import android.graphics.Bitmap
import com.macedonga.visor.data.account.DefaultAccountLinkRepository
import com.macedonga.visor.data.account.DefaultLinkPromptRepository
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.DefaultVoiceNoteRepository
import com.macedonga.visor.data.assistant.DefaultWakePhraseRepository
import com.macedonga.visor.data.assistant.GlassesPhotos
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.backup.DefaultBackupRepository
import com.macedonga.visor.data.band.DefaultBandPairingRepository
import com.macedonga.visor.data.band.DefaultBandRecordRepository
import com.macedonga.visor.data.band.DefaultBandRepository
import com.macedonga.visor.data.band.DefaultBandSetupRepository
import com.macedonga.visor.data.band.DefaultPairedBandsRepository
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
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.DefaultWifiNetworkRepository
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.connection.Shutter
import com.macedonga.visor.data.glasses.connection.TransportFactory
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.glasses.settings.RlDriveResponder
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.glasses.transport.LinkMeter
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
import com.macedonga.visor.data.live.LiveAppStart
import com.macedonga.visor.data.live.LiveControl
import com.macedonga.visor.data.live.LiveDevice
import com.macedonga.visor.data.live.LiveLadder
import com.macedonga.visor.data.live.LiveNotes
import com.macedonga.visor.data.live.LiveWifiSession
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.live.DefaultScreencastRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.log.DefaultLogExportRepository
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.media.DefaultAutoCaptureRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.notifications.DefaultInstalledAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyAppRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.notifications.RecentChats
import com.macedonga.visor.data.notifications.TextReplies
import com.macedonga.visor.data.pairs.DefaultBatteryRepository
import com.macedonga.visor.data.pairs.DefaultFindMyRepository
import com.macedonga.visor.data.pairs.DefaultFrameStyleRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.pairs.DefaultPairRepository
import com.macedonga.visor.data.phone.DefaultSpotifyRepository
import com.macedonga.visor.data.phone.DefaultThisPhoneRepository
import com.macedonga.visor.data.preferences.DefaultPinRepository
import com.macedonga.visor.data.preferences.DefaultToggleRepository
import com.macedonga.visor.data.reminders.DefaultReminderRepository
import com.macedonga.visor.data.setup.DefaultGlassesScanRepository
import com.macedonga.visor.data.setup.DefaultProvisioningRepository
import com.macedonga.visor.data.update.DefaultStarAskRepository
import com.macedonga.visor.data.update.DefaultUpdateRepository
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.data.webapps.DefaultWebAppRepository
import com.macedonga.visor.data.webapps.DefaultWebAppToolRepository
import com.macedonga.visor.domain.repository.account.AccountLinkRepository
import com.macedonga.visor.domain.repository.account.LinkPromptRepository
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.account.SpotifyRepository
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
import com.macedonga.visor.domain.repository.media.PhotoEditRepository
import com.macedonga.visor.domain.repository.media.ScreencastRepository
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
import com.macedonga.visor.domain.repository.setup.GlassesScanRepository
import com.macedonga.visor.domain.repository.setup.ProvisioningRepository
import com.macedonga.visor.domain.repository.update.StarAskRepository
import com.macedonga.visor.domain.repository.update.UpdateRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * The whole graph for the tests: each class the modules keep one of, as `theX`, and the interface it stands behind,
 * as `theXRepository`; the names stay clear of the other entry points. Never built into a release.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AppReach {
    fun theAccountLinking(): DefaultAccountLinkRepository
    fun theAccountLinkingRepository(): AccountLinkRepository
    fun theAlbums(): DefaultAlbumRepository
    fun theAlbumsRepository(): AlbumRepository
    fun theAssistant(): DefaultAssistantRepository
    fun theAssistantRepository(): AssistantRepository
    fun theAssistantConfigStore(): DefaultAssistantConfigRepository
    fun theAssistantConfigStoreRepository(): AssistantConfigRepository
    fun theBackups(): DefaultBackupRepository
    fun theBackupsRepository(): BackupRepository
    fun theBattery(): DefaultBatteryRepository
    fun theBatteryRepository(): BatteryRepository
    fun theBandLink(): DefaultBandRepository
    fun theBandLinkRepository(): BandRepository
    fun theBandPair(): DefaultBandPairingRepository
    fun theBandPairRepository(): BandPairingRepository
    fun theBandPeers(): DefaultPairedBandsRepository
    fun theBandPeersRepository(): PairedBandsRepository
    fun theBandSetup(): DefaultBandSetupRepository
    fun theBandSetupRepository(): BandSetupRepository
    fun theBands(): DefaultBandRecordRepository
    fun theBandsRepository(): BandRecordRepository
    fun theCaptionPacks(): DefaultCaptionPackRepository
    fun theCaptionPacksRepository(): CaptionPackRepository
    fun theCaptionTranscripts(): DefaultTranscriptRepository
    fun theCaptionTranscriptsRepository(): TranscriptRepository
    fun theCaptions(): DefaultCaptionsRepository
    fun theCaptionsRepository(): CaptionsRepository
    fun theCaptionsChoices(): DefaultCaptionsChoiceRepository
    fun theCaptionsChoicesRepository(): CaptionsChoiceRepository
    fun theChatGptPlan(): DefaultChatGptRepository
    fun theChatGptPlanRepository(): ChatGptRepository
    fun theClassicBond(): DefaultClassicBondRepository
    fun theClassicBondRepository(): ClassicBondRepository
    fun theDeveloperMode(): DefaultDeveloperRepository
    fun theDeveloperModeRepository(): DeveloperRepository
    fun theDiary(): DefaultDiaryRepository
    fun theDiaryRepository(): DiaryRepository
    fun theEventLog(): DefaultEventLogRepository
    fun theEventLogRepository(): EventLogRepository
    fun theFindMy(): DefaultFindMyRepository
    fun theFindMyRepository(): FindMyRepository
    fun theReminders(): DefaultReminderRepository
    fun theRemindersRepository(): ReminderRepository
    fun theVoiceNotes(): DefaultVoiceNoteRepository
    fun theVoiceNotesRepository(): VoiceNoteRepository
    fun theAutoCapture(): DefaultAutoCaptureRepository
    fun theAutoCaptureRepository(): AutoCaptureRepository
    fun theFeatures(): DefaultFeatureRepository
    fun theFeaturesRepository(): FeatureRepository
    fun theGlassesConfig(): DefaultGlassesConfigRepository
    fun theGlassesConfigRepository(): GlassesConfigRepository
    fun theGlassesConnection(): DefaultGlassesRepository
    fun theGlassesConnectionRepository(): GlassesRepository
    fun theGlassesSettings(): DefaultGlassesSettingsRepository
    fun theGlassesSettingsRepository(): GlassesSettingsRepository
    fun theGlassesWifi(): DefaultWifiNetworkRepository
    fun theGlassesWifiRepository(): WifiNetworkRepository
    fun theHearing(): DefaultHearingRepository
    fun theHearingRepository(): HearingRepository
    fun theIdentityStore(): DefaultOwnedPairsRepository
    fun theIdentityStoreRepository(): OwnedPairsRepository
    fun theImportChoice(): DefaultImportChoiceRepository
    fun theImportChoiceRepository(): ImportChoiceRepository
    fun theInstalledApps(): DefaultInstalledAppRepository
    fun theInstalledAppsRepository(): InstalledAppRepository<Bitmap>
    fun theKitGrants(): DefaultKitGrantRepository
    fun theKitGrantsRepository(): KitGrantRepository
    fun theKitNetwork(): DefaultKitNetworkRepository
    fun theKitNetworkRepository(): KitNetworkRepository
    fun theKitWebApps(): DefaultWebAppGrantRepository
    fun theKitWebAppsRepository(): WebAppGrantRepository
    fun theLanguageInstaller(): DefaultLanguageRepository
    fun theLanguageInstallerRepository(): LanguageRepository
    fun theLastSeen(): DefaultLastSeenRepository
    fun theLastSeenRepository(): LastSeenRepository
    fun theLeKeeper(): DefaultLePresenceRepository
    fun theLeKeeperRepository(): LePresenceRepository
    fun theLinkKind(): DefaultLinkKindRepository
    fun theLinkKindRepository(): LinkKindRepository
    fun theLinkPrompt(): DefaultLinkPromptRepository
    fun theLinkPromptRepository(): LinkPromptRepository
    fun theLiveOutputs(): DefaultLiveOutputRepository
    fun theLiveOutputsRepository(): LiveOutputRepository
    fun theLiveSettingsStore(): DefaultLiveSettingsRepository
    fun theLiveSettingsStoreRepository(): LiveSettingsRepository
    fun theLiveStream(): DefaultLiveRepository
    fun theLiveStreamRepository(): LiveRepository
    fun theLogExport(): DefaultLogExportRepository
    fun theLogExportRepository(): LogExportRepository
    fun theLooks(): DefaultFrameStyleRepository
    fun theLooksRepository(): FrameStyleRepository<Bitmap>
    fun theMcpHub(): DefaultMcpRepository
    fun theMcpHubRepository(): McpRepository
    fun theMcpStore(): DefaultMcpServerRepository
    fun theMcpStoreRepository(): McpServerRepository
    fun theMediaImport(): DefaultMediaImportRepository
    fun theMediaImportRepository(): MediaImportRepository
    fun theMetaLogin(): DefaultLoginRepository
    fun theMetaLoginRepository(): LoginRepository
    fun theNearbyGlasses(): DefaultGlassesScanRepository
    fun theNearbyGlassesRepository(): GlassesScanRepository
    fun theNetworkClients(): DefaultNetworkClientRepository
    fun theNetworkClientsRepository(): NetworkClientRepository
    fun theNotifyApps(): DefaultNotifyAppRepository
    fun theNotifyAppsRepository(): NotifyAppRepository
    fun theNotifyChoice(): DefaultNotifyChoiceRepository
    fun theNotifyChoiceRepository(): NotifyChoiceRepository
    fun thePairs(): DefaultPairRepository
    fun thePairsRepository(): PairRepository
    fun thePhoneLibrary(): DefaultPhoneLibraryRepository
    fun thePhoneLibraryRepository(): PhoneLibraryRepository
    fun thePins(): DefaultPinRepository
    fun thePinsRepository(): PinRepository
    fun thePrompterScript(): DefaultPrompterScriptRepository
    fun thePrompterScriptRepository(): PrompterScriptRepository
    fun theProvisioner(): DefaultProvisioningRepository
    fun theProvisionerRepository(): ProvisioningRepository
    fun theRequestLog(): DefaultRequestLogRepository
    fun theRequestLogRepository(): RequestLogRepository
    fun theScreencast(): DefaultScreencastRepository
    fun theScreencastRepository(): ScreencastRepository
    fun theSpotifySearch(): DefaultSpotifyRepository
    fun theSpotifySearchRepository(): SpotifyRepository
    fun theStarAsk(): DefaultStarAskRepository
    fun theStarAskRepository(): StarAskRepository
    fun theStreamReceiver(): DefaultLiveFrameRepository
    fun theStreamReceiverRepository(): LiveFrameRepository
    fun theTeleprompter(): DefaultTeleprompterRepository
    fun theTeleprompterRepository(): TeleprompterRepository
    fun theThisPhone(): DefaultThisPhoneRepository
    fun theThisPhoneRepository(): ThisPhoneRepository
    fun theUpdates(): DefaultUpdateRepository
    fun theUpdatesRepository(): UpdateRepository
    fun theVisorToggles(): DefaultToggleRepository
    fun theVisorTogglesRepository(): ToggleRepository
    fun theWakePhrases(): DefaultWakePhraseRepository
    fun theWakePhrasesRepository(): WakePhraseRepository
    fun theWebAppBluetooth(): DefaultWebAppBluetoothRepository
    fun theWebAppBluetoothRepository(): WebAppBluetoothRepository
    fun theWebAppTools(): DefaultWebAppToolRepository
    fun theWebAppToolsRepository(): WebAppToolRepository
    fun theWebApps(): DefaultWebAppRepository
    fun theWebAppsRepository(): WebAppRepository

    // Behind no interface.
    fun theBrain(): ModelConversation
    fun theTransportFactory(): TransportFactory
    fun theLinkMeter(): LinkMeter
    fun theAirship(): AirshipReceiver
    fun theRlDrive(): RlDriveResponder
    fun theSessionHostFactory(): SessionHostFactory
    fun theTimers(): Timers
    fun theShutter(): Shutter
    fun theGlassesPhotos(): GlassesPhotos
    fun theRecentChats(): RecentChats
    fun theSessionWatchers(): Set<@JvmSuppressWildcards SessionWatcher>
    fun theTextReplies(): TextReplies
    fun theLiveWifi(): LiveWifiSession
    fun theLiveControl(): LiveControl
    fun theLiveLadder(): LiveLadder
    fun theLiveDevice(): LiveDevice
    fun theLiveAppStart(): LiveAppStart
    fun theLiveNotes(): LiveNotes
    fun theDarkroomRepository(): PhotoEditRepository<Bitmap>
}
