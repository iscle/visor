package com.macedonga.visor

import android.graphics.Bitmap
import com.macedonga.visor.data.account.AccountLinking
import com.macedonga.visor.data.account.LinkPrompt
import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.assistant.Brain
import com.macedonga.visor.data.assistant.ChatGptPlan
import com.macedonga.visor.data.assistant.Diary
import com.macedonga.visor.data.assistant.GlassesPhotos
import com.macedonga.visor.data.assistant.Hearing
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.assistant.VoiceNotes
import com.macedonga.visor.data.assistant.WakePhrases
import com.macedonga.visor.data.assistant.mcp.McpHub
import com.macedonga.visor.data.assistant.mcp.McpStore
import com.macedonga.visor.data.backup.Backups
import com.macedonga.visor.data.band.BandLink
import com.macedonga.visor.data.band.BandPair
import com.macedonga.visor.data.band.BandPeers
import com.macedonga.visor.data.band.BandSetup
import com.macedonga.visor.data.band.Bands
import com.macedonga.visor.data.developer.DeveloperMode
import com.macedonga.visor.data.display.CaptionPacks
import com.macedonga.visor.data.display.CaptionTranscripts
import com.macedonga.visor.data.display.Captions
import com.macedonga.visor.data.display.CaptionsChoices
import com.macedonga.visor.data.display.PrompterScript
import com.macedonga.visor.data.display.Teleprompter
import com.macedonga.visor.data.features.Features
import com.macedonga.visor.data.gallery.ImportChoice
import com.macedonga.visor.data.gallery.PhoneLibrary
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.GlassesWifi
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.connection.Shutter
import com.macedonga.visor.data.glasses.connection.TransportFactory
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.glasses.settings.RlDriveResponder
import com.macedonga.visor.data.glasses.transport.LeKeeper
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.identity.IdentityStore
import com.macedonga.visor.data.internet.RequestLog
import com.macedonga.visor.data.kit.KitGrants
import com.macedonga.visor.data.kit.KitNetwork
import com.macedonga.visor.data.kit.KitWebApps
import com.macedonga.visor.data.kit.NetworkClients
import com.macedonga.visor.data.language.LanguageInstaller
import com.macedonga.visor.data.link.ClassicBond
import com.macedonga.visor.data.link.LinkKind
import com.macedonga.visor.data.live.LiveOutputs
import com.macedonga.visor.data.live.LiveSettingsStore
import com.macedonga.visor.data.live.LiveStream
import com.macedonga.visor.data.live.Screencast
import com.macedonga.visor.data.live.StreamReceiver
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.log.LogExport
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.Albums
import com.macedonga.visor.data.media.AutoCapture
import com.macedonga.visor.data.media.GlassesConfig
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.data.notifications.InstalledApps
import com.macedonga.visor.data.notifications.NotifyApps
import com.macedonga.visor.data.notifications.NotifyChoice
import com.macedonga.visor.data.notifications.RecentChats
import com.macedonga.visor.data.notifications.TextReplies
import com.macedonga.visor.data.pairs.Battery
import com.macedonga.visor.data.pairs.FindMy
import com.macedonga.visor.data.pairs.LastSeen
import com.macedonga.visor.data.pairs.Looks
import com.macedonga.visor.data.pairs.Pairs
import com.macedonga.visor.data.phone.SpotifySearch
import com.macedonga.visor.data.phone.ThisPhone
import com.macedonga.visor.data.preferences.Pins
import com.macedonga.visor.data.preferences.VisorToggles
import com.macedonga.visor.data.reminders.Reminders
import com.macedonga.visor.data.setup.NearbyGlasses
import com.macedonga.visor.data.setup.Provisioner
import com.macedonga.visor.data.update.StarAsk
import com.macedonga.visor.data.update.Updates
import com.macedonga.visor.data.webapps.WebAppBluetooth
import com.macedonga.visor.data.webapps.WebAppTools
import com.macedonga.visor.data.webapps.WebApps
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
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.IdentityRepository
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.glasses.LinkKindRepository
import com.macedonga.visor.domain.repository.glasses.LookRepository
import com.macedonga.visor.domain.repository.glasses.NearbyRepository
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
import com.macedonga.visor.domain.repository.settings.InstalledAppRepository
import com.macedonga.visor.domain.repository.settings.LanguageRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import com.macedonga.visor.domain.repository.settings.PinRepository
import com.macedonga.visor.domain.repository.settings.SettingsRepository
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
    fun theAccountLinking(): AccountLinking
    fun theAccountLinkingRepository(): AccountLinkRepository
    fun theAlbums(): Albums
    fun theAlbumsRepository(): AlbumRepository
    fun theAssistant(): Assistant
    fun theAssistantRepository(): AssistantRepository
    fun theAssistantConfigStore(): AssistantConfigStore
    fun theAssistantConfigStoreRepository(): AssistantConfigRepository
    fun theBackups(): Backups
    fun theBackupsRepository(): BackupRepository
    fun theBattery(): Battery
    fun theBatteryRepository(): BatteryRepository
    fun theBandLink(): BandLink
    fun theBandLinkRepository(): BandRepository
    fun theBandPair(): BandPair
    fun theBandPairRepository(): BandPairingRepository
    fun theBandPeers(): BandPeers
    fun theBandPeersRepository(): PairedBandsRepository
    fun theBandSetup(): BandSetup
    fun theBandSetupRepository(): BandSetupRepository
    fun theBands(): Bands
    fun theBandsRepository(): BandRecordRepository
    fun theCaptionPacks(): CaptionPacks
    fun theCaptionPacksRepository(): CaptionPackRepository
    fun theCaptionTranscripts(): CaptionTranscripts
    fun theCaptionTranscriptsRepository(): TranscriptRepository
    fun theCaptions(): Captions
    fun theCaptionsRepository(): CaptionsRepository
    fun theCaptionsChoices(): CaptionsChoices
    fun theCaptionsChoicesRepository(): CaptionsChoiceRepository
    fun theChatGptPlan(): ChatGptPlan
    fun theChatGptPlanRepository(): ChatGptRepository
    fun theClassicBond(): ClassicBond
    fun theClassicBondRepository(): ClassicBondRepository
    fun theDeveloperMode(): DeveloperMode
    fun theDeveloperModeRepository(): DeveloperRepository
    fun theDiary(): Diary
    fun theDiaryRepository(): DiaryRepository
    fun theEventLog(): EventLog
    fun theEventLogRepository(): EventLogRepository
    fun theFindMy(): FindMy
    fun theFindMyRepository(): FindMyRepository
    fun theReminders(): Reminders
    fun theRemindersRepository(): ReminderRepository
    fun theVoiceNotes(): VoiceNotes
    fun theVoiceNotesRepository(): VoiceNoteRepository
    fun theAutoCapture(): AutoCapture
    fun theAutoCaptureRepository(): AutoCaptureRepository
    fun theFeatures(): Features
    fun theFeaturesRepository(): FeatureRepository
    fun theGlassesConfig(): GlassesConfig
    fun theGlassesConfigRepository(): GlassesConfigRepository
    fun theGlassesConnection(): GlassesConnection
    fun theGlassesConnectionRepository(): GlassesRepository
    fun theGlassesSettings(): GlassesSettings
    fun theGlassesSettingsRepository(): SettingsRepository
    fun theGlassesWifi(): GlassesWifi
    fun theGlassesWifiRepository(): WifiNetworkRepository
    fun theHearing(): Hearing
    fun theHearingRepository(): HearingRepository
    fun theIdentityStore(): IdentityStore
    fun theIdentityStoreRepository(): IdentityRepository
    fun theImportChoice(): ImportChoice
    fun theImportChoiceRepository(): ImportChoiceRepository
    fun theInstalledApps(): InstalledApps
    fun theInstalledAppsRepository(): InstalledAppRepository<Bitmap>
    fun theKitGrants(): KitGrants
    fun theKitGrantsRepository(): KitGrantRepository
    fun theKitNetwork(): KitNetwork
    fun theKitNetworkRepository(): KitNetworkRepository
    fun theKitWebApps(): KitWebApps
    fun theKitWebAppsRepository(): WebAppGrantRepository
    fun theLanguageInstaller(): LanguageInstaller
    fun theLanguageInstallerRepository(): LanguageRepository
    fun theLastSeen(): LastSeen
    fun theLastSeenRepository(): LastSeenRepository
    fun theLeKeeper(): LeKeeper
    fun theLeKeeperRepository(): NearbyRepository
    fun theLinkKind(): LinkKind
    fun theLinkKindRepository(): LinkKindRepository
    fun theLinkPrompt(): LinkPrompt
    fun theLinkPromptRepository(): LinkPromptRepository
    fun theLiveOutputs(): LiveOutputs
    fun theLiveOutputsRepository(): LiveOutputRepository
    fun theLiveSettingsStore(): LiveSettingsStore
    fun theLiveSettingsStoreRepository(): LiveSettingsRepository
    fun theLiveStream(): LiveStream
    fun theLiveStreamRepository(): LiveRepository
    fun theLogExport(): LogExport
    fun theLogExportRepository(): LogExportRepository
    fun theLooks(): Looks
    fun theLooksRepository(): LookRepository<Bitmap>
    fun theMcpHub(): McpHub
    fun theMcpHubRepository(): McpRepository
    fun theMcpStore(): McpStore
    fun theMcpStoreRepository(): McpServerRepository
    fun theMediaImport(): MediaImport
    fun theMediaImportRepository(): MediaImportRepository
    fun theMetaLogin(): MetaLogin
    fun theMetaLoginRepository(): LoginRepository
    fun theNearbyGlasses(): NearbyGlasses
    fun theNearbyGlassesRepository(): GlassesScanRepository
    fun theNetworkClients(): NetworkClients
    fun theNetworkClientsRepository(): NetworkClientRepository
    fun theNotifyApps(): NotifyApps
    fun theNotifyAppsRepository(): NotifyAppRepository
    fun theNotifyChoice(): NotifyChoice
    fun theNotifyChoiceRepository(): NotifyChoiceRepository
    fun thePairs(): Pairs
    fun thePairsRepository(): PairRepository
    fun thePhoneLibrary(): PhoneLibrary
    fun thePhoneLibraryRepository(): PhoneLibraryRepository
    fun thePins(): Pins
    fun thePinsRepository(): PinRepository
    fun thePrompterScript(): PrompterScript
    fun thePrompterScriptRepository(): PrompterScriptRepository
    fun theProvisioner(): Provisioner
    fun theProvisionerRepository(): ProvisioningRepository
    fun theRequestLog(): RequestLog
    fun theRequestLogRepository(): RequestLogRepository
    fun theScreencast(): Screencast
    fun theScreencastRepository(): ScreencastRepository
    fun theSpotifySearch(): SpotifySearch
    fun theSpotifySearchRepository(): SpotifyRepository
    fun theStarAsk(): StarAsk
    fun theStarAskRepository(): StarAskRepository
    fun theStreamReceiver(): StreamReceiver
    fun theStreamReceiverRepository(): LiveFrameRepository
    fun theTeleprompter(): Teleprompter
    fun theTeleprompterRepository(): TeleprompterRepository
    fun theThisPhone(): ThisPhone
    fun theThisPhoneRepository(): ThisPhoneRepository
    fun theUpdates(): Updates
    fun theUpdatesRepository(): UpdateRepository
    fun theVisorToggles(): VisorToggles
    fun theVisorTogglesRepository(): ToggleRepository
    fun theWakePhrases(): WakePhrases
    fun theWakePhrasesRepository(): WakePhraseRepository
    fun theWebAppBluetooth(): WebAppBluetooth
    fun theWebAppBluetoothRepository(): WebAppBluetoothRepository
    fun theWebAppTools(): WebAppTools
    fun theWebAppToolsRepository(): WebAppToolRepository
    fun theWebApps(): WebApps
    fun theWebAppsRepository(): WebAppRepository

    // Behind no interface.
    fun theBrain(): Brain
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
    fun theDarkroomRepository(): PhotoEditRepository<Bitmap>
}
