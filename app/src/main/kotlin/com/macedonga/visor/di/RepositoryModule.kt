package com.macedonga.visor.di

import android.graphics.Bitmap
import com.macedonga.visor.data.account.AccountLinking
import com.macedonga.visor.data.account.LinkPrompt
import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.assistant.ChatGptPlan
import com.macedonga.visor.data.assistant.Diary
import com.macedonga.visor.data.assistant.Hearing
import com.macedonga.visor.data.assistant.ModelServices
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
import com.macedonga.visor.data.components.AppComponents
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
import com.macedonga.visor.data.gallery.RecentShots
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.GlassesWifi
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.glasses.transport.LeKeeper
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
import com.macedonga.visor.data.media.Albums
import com.macedonga.visor.data.media.AutoCapture
import com.macedonga.visor.data.media.GlassesConfig
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.data.media.SensorLogs
import com.macedonga.visor.data.notifications.InstalledApps
import com.macedonga.visor.data.notifications.NotifyApps
import com.macedonga.visor.data.notifications.NotifyChoice
import com.macedonga.visor.data.outside.OutsideSurfaces
import com.macedonga.visor.data.pairs.Battery
import com.macedonga.visor.data.pairs.FindMy
import com.macedonga.visor.data.pairs.LastSeen
import com.macedonga.visor.data.pairs.Looks
import com.macedonga.visor.data.pairs.Pairs
import com.macedonga.visor.data.phone.Companions
import com.macedonga.visor.data.phone.Owner
import com.macedonga.visor.data.phone.SpotifySearch
import com.macedonga.visor.data.phone.ThisPhone
import com.macedonga.visor.data.preferences.Pins
import com.macedonga.visor.data.preferences.VisorToggles
import com.macedonga.visor.data.reminders.MetaReminders
import com.macedonga.visor.data.reminders.ReminderAlarms
import com.macedonga.visor.data.reminders.ReminderBell
import com.macedonga.visor.data.reminders.ReminderServer
import com.macedonga.visor.data.reminders.Reminders
import com.macedonga.visor.data.setup.FirstRun
import com.macedonga.visor.data.setup.NearbyGlasses
import com.macedonga.visor.data.setup.Provisioner
import com.macedonga.visor.data.update.StarAsk
import com.macedonga.visor.data.update.Updates
import com.macedonga.visor.data.webapps.AppCatalogue
import com.macedonga.visor.data.webapps.WebAppBluetooth
import com.macedonga.visor.data.webapps.WebAppTools
import com.macedonga.visor.data.webapps.WebApps
import com.macedonga.visor.domain.repository.account.AccountLinkRepository
import com.macedonga.visor.domain.repository.account.LinkPromptRepository
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.account.OwnerRepository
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
import com.macedonga.visor.domain.repository.media.PhoneShotRepository
import com.macedonga.visor.domain.repository.media.PhotoEditRepository
import com.macedonga.visor.domain.repository.media.ScreencastRepository
import com.macedonga.visor.domain.repository.media.SensorRepository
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
import com.macedonga.visor.domain.repository.setup.CompanionRepository
import com.macedonga.visor.domain.repository.setup.FirstRunRepository
import com.macedonga.visor.domain.repository.setup.GlassesScanRepository
import com.macedonga.visor.domain.repository.setup.ProvisioningRepository
import com.macedonga.visor.domain.repository.update.StarAskRepository
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.entry.EntryComponents
import com.macedonga.visor.entry.ServiceControl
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
    fun accountLinking(it: AccountLinking): AccountLinkRepository
    @Binds
    fun albums(it: Albums): AlbumRepository
    @Binds
    fun appCatalogue(it: AppCatalogue): AppCatalogueRepository
    @Binds
    fun assistant(it: Assistant): AssistantRepository
    @Binds
    fun assistantConfigStore(it: AssistantConfigStore): AssistantConfigRepository
    @Binds
    fun backups(it: Backups): BackupRepository
    @Binds
    fun bandLink(it: BandLink): BandRepository
    @Binds
    fun bandPair(it: BandPair): BandPairingRepository
    @Binds
    fun bandPeers(it: BandPeers): PairedBandsRepository
    @Binds
    fun bandSetup(it: BandSetup): BandSetupRepository
    @Binds
    fun bands(it: Bands): BandRecordRepository
    @Binds
    fun captionPacks(it: CaptionPacks): CaptionPackRepository
    @Binds
    fun captionTranscripts(it: CaptionTranscripts): TranscriptRepository
    @Binds
    fun captions(it: Captions): CaptionsRepository
    @Binds
    fun captionsChoices(it: CaptionsChoices): CaptionsChoiceRepository
    @Binds
    fun chatGptPlan(it: ChatGptPlan): ChatGptRepository
    @Binds
    fun classicBond(it: ClassicBond): ClassicBondRepository
    @Binds
    fun developerMode(it: DeveloperMode): DeveloperRepository
    @Binds
    fun diary(it: Diary): DiaryRepository
    @Binds
    fun eventLog(it: EventLog): EventLogRepository
    @Binds
    fun features(it: Features): FeatureRepository
    @Binds
    fun companions(it: Companions): CompanionRepository
    @Binds
    fun firstRun(it: FirstRun): FirstRunRepository
    @Binds
    fun glassesConfig(it: GlassesConfig): GlassesConfigRepository
    @Binds
    fun glassesConnection(it: GlassesConnection): GlassesRepository
    @Binds
    fun glassesSettings(it: GlassesSettings): SettingsRepository
    @Binds
    fun glassesWifi(it: GlassesWifi): WifiNetworkRepository
    @Binds
    fun hearing(it: Hearing): HearingRepository
    @Binds
    fun identityStore(it: IdentityStore): IdentityRepository
    @Binds
    fun importChoice(it: ImportChoice): ImportChoiceRepository
    @Binds
    fun installedApps(it: InstalledApps): InstalledAppRepository<Bitmap>
    @Binds
    fun kitGrants(it: KitGrants): KitGrantRepository
    @Binds
    fun kitNetwork(it: KitNetwork): KitNetworkRepository
    @Binds
    fun kitWebApps(it: KitWebApps): WebAppGrantRepository
    @Binds
    fun languageInstaller(it: LanguageInstaller): LanguageRepository
    @Binds
    fun battery(it: Battery): BatteryRepository
    @Binds
    fun findMy(it: FindMy): FindMyRepository

    @Binds
    fun reminders(it: Reminders): ReminderRepository

    @Binds
    fun voiceNotes(it: VoiceNotes): VoiceNoteRepository

    @Binds
    fun autoCapture(it: AutoCapture): AutoCaptureRepository

    @Binds
    fun reminderServer(it: MetaReminders): ReminderServer

    @Binds
    fun reminderBell(it: ReminderAlarms): ReminderBell
    @Binds
    fun lastSeen(it: LastSeen): LastSeenRepository
    @Binds
    fun leKeeper(it: LeKeeper): NearbyRepository
    @Binds
    fun linkKind(it: LinkKind): LinkKindRepository
    @Binds
    fun linkPrompt(it: LinkPrompt): LinkPromptRepository
    @Binds
    fun liveOutputs(it: LiveOutputs): LiveOutputRepository
    @Binds
    fun liveSettingsStore(it: LiveSettingsStore): LiveSettingsRepository
    @Binds
    fun liveStream(it: LiveStream): LiveRepository
    @Binds
    fun logExport(it: LogExport): LogExportRepository
    @Binds
    fun looks(it: Looks): LookRepository<Bitmap>
    @Binds
    fun mcpHub(it: McpHub): McpRepository
    @Binds
    fun mcpStore(it: McpStore): McpServerRepository
    @Binds
    fun mediaImport(it: MediaImport): MediaImportRepository
    @Binds
    fun metaLogin(it: MetaLogin): LoginRepository
    @Binds
    fun modelServices(it: ModelServices): ModelServiceRepository
    @Binds
    fun nearbyGlasses(it: NearbyGlasses): GlassesScanRepository
    @Binds
    fun networkClients(it: NetworkClients): NetworkClientRepository
    @Binds
    fun notifyApps(it: NotifyApps): NotifyAppRepository
    @Binds
    fun notifyChoice(it: NotifyChoice): NotifyChoiceRepository
    @Binds
    fun owner(it: Owner): OwnerRepository
    @Binds
    fun pairs(it: Pairs): PairRepository
    @Binds
    fun phoneLibrary(it: PhoneLibrary): PhoneLibraryRepository
    @Binds
    fun pins(it: Pins): PinRepository
    @Binds
    fun prompterScript(it: PrompterScript): PrompterScriptRepository
    @Binds
    fun provisioner(it: Provisioner): ProvisioningRepository
    @Binds
    fun recentShots(it: RecentShots): PhoneShotRepository
    @Binds
    fun requestLog(it: RequestLog): RequestLogRepository
    @Binds
    fun screencast(it: Screencast): ScreencastRepository
    @Binds
    fun sensorLogs(it: SensorLogs): SensorRepository
    @Binds
    fun serviceControl(it: ServiceControl): ConnectionControl
    @Binds
    fun spotifySearch(it: SpotifySearch): SpotifyRepository
    @Binds
    fun starAsk(it: StarAsk): StarAskRepository
    @Binds
    fun streamReceiver(it: StreamReceiver): LiveFrameRepository
    @Binds
    fun teleprompter(it: Teleprompter): TeleprompterRepository
    @Binds
    fun thisPhone(it: ThisPhone): ThisPhoneRepository
    @Binds
    fun updates(it: Updates): UpdateRepository
    @Binds
    fun visorToggles(it: VisorToggles): ToggleRepository
    @Binds
    fun wakePhrases(it: WakePhrases): WakePhraseRepository
    @Binds
    fun webAppBluetooth(it: WebAppBluetooth): WebAppBluetoothRepository
    @Binds
    fun webAppTools(it: WebAppTools): WebAppToolRepository
    @Binds
    fun widgetAndTile(it: WidgetAndTile): OutsideSurfaces
    @Binds
    fun webApps(it: WebApps): WebAppRepository

    companion object {
        @Provides
        fun darkroom(media: MediaImport): PhotoEditRepository<Bitmap> = media.darkroom
    }
}
