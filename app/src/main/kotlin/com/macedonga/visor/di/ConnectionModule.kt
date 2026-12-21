package com.macedonga.visor.di

import android.content.Context
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.assistant.AssistantCamera
import com.macedonga.visor.data.assistant.CloudSpeech
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.DefaultVoiceNoteRepository
import com.macedonga.visor.data.assistant.GlassesPhotos
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.RecognizerEars
import com.macedonga.visor.data.assistant.SVC_ASSISTANT
import com.macedonga.visor.data.assistant.SVC_GLASSES_PHOTO
import com.macedonga.visor.data.assistant.SVC_HEARING
import com.macedonga.visor.data.assistant.SVC_TAR
import com.macedonga.visor.data.assistant.SpeechModels
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.assistant.Voice
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.band.DeviceLease
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.DefaultWifiNetworkRepository
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.RealSessionHostFactory
import com.macedonga.visor.data.glasses.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.TransportFactory
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.data.glasses.protocol.ServiceId
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.glasses.settings.RlDriveResponder
import com.macedonga.visor.data.glasses.settings.SVC_RLDRIVE
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.glasses.transport.FileWireLog
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.http.Http
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.identity.TrustLedger
import com.macedonga.visor.data.internet.BloksRelay
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.internet.InternetSwitch
import com.macedonga.visor.data.internet.PhoneInternet
import com.macedonga.visor.data.kit.KitTools
import com.macedonga.visor.data.kit.KitVoices
import com.macedonga.visor.data.language.PROCESSING_TIMEOUT
import com.macedonga.visor.data.link.AndroidAwareRadios
import com.macedonga.visor.data.link.AndroidTransportFactory
import com.macedonga.visor.data.link.AwareLink
import com.macedonga.visor.data.link.DefaultLinkKindRepository
import com.macedonga.visor.data.link.LeaseService
import com.macedonga.visor.data.link.PeerAppInfo
import com.macedonga.visor.data.live.DefaultLiveFrameRepository
import com.macedonga.visor.data.live.DefaultLiveOutputRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.live.LiveAppStart
import com.macedonga.visor.data.live.LiveControl
import com.macedonga.visor.data.live.LiveDevice
import com.macedonga.visor.data.live.LiveLadder
import com.macedonga.visor.data.live.LiveNotes
import com.macedonga.visor.data.live.LiveWifiSession
import com.macedonga.visor.data.maps.MapsConstellation
import com.macedonga.visor.data.maps.MapsStore
import com.macedonga.visor.data.maps.MapsSupport
import com.macedonga.visor.data.maps.Navigation
import com.macedonga.visor.data.maps.PlaceSearch
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.CaptureState
import com.macedonga.visor.data.media.DefaultAutoCaptureRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.data.notifications.NotifyIcons
import com.macedonga.visor.data.pairs.DefaultBatteryRepository
import com.macedonga.visor.data.phone.LocationShare
import com.macedonga.visor.data.phone.MotionActivityResponder
import com.macedonga.visor.data.phone.PhoneActions
import com.macedonga.visor.data.phone.PhoneCalls
import com.macedonga.visor.data.phone.PhoneLine
import com.macedonga.visor.data.phone.PhoneMedia
import com.macedonga.visor.data.phone.PhoneMessages
import com.macedonga.visor.data.phone.PhoneSensors
import com.macedonga.visor.data.phone.PhoneSharing
import com.macedonga.visor.data.phone.UserLocation
import com.macedonga.visor.data.preferences.WifiAwareChoice
import com.macedonga.visor.data.reminders.DefaultReminderRepository
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.data.webapps.DefaultWebAppRepository
import com.macedonga.visor.data.webapps.Panels
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.settings.asBool
import com.macedonga.visor.domain.repository.media.LiveSettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import java.io.File
import javax.inject.Provider
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.OkHttpClient

/** Where the connection is assembled. */
/** The HTTP client that hands a redirect back rather than follow it. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class Staying

@Module
@InstallIn(SingletonComponent::class)
object ConnectionModule {

    @Provides
    fun httpClient(http: Http): OkHttpClient = http.client

    @Provides
    fun ktorClient(http: Http): HttpClient = http.ktor

    @Provides
    @Staying
    fun stayingKtorClient(http: Http): HttpClient = http.ktorStaying

    /** The sealed store, in the app's own files directory. */
    @Provides
    @Singleton
    fun identityStore(@ApplicationContext context: Context, @IoDispatcher ioDispatcher: CoroutineDispatcher): DefaultOwnedPairsRepository =
        DefaultOwnedPairsRepository(File(context.filesDir, DefaultOwnedPairsRepository.DIRECTORY), KeystoreSealer(), ioDispatcher)

    /**
     * Debug builds append every SDU to `files/wire.log`, in the desktop's format, so a phone run
     * can be diffed against a desktop run.
     */
    @Provides
    @Singleton
    fun transportFactory(
        @ApplicationContext context: Context,
        meter: LinkMeter,
        kind: DefaultLinkKindRepository,
        keeper: DefaultLePresenceRepository,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ): TransportFactory =
        AndroidTransportFactory(
            context,
            ioDispatcher = ioDispatcher,
            wireLog = if (BuildConfig.DEBUG) FileWireLog(
                File(
                    context.filesDir,
                    "wire.log"
                )
            ) else null,
            wifiMeter = meter,
            kind = kind,
            keeper = keeper,
        )

    @Provides
    @Singleton
    fun airship(@ApplicationContext context: Context): AirshipReceiver =
        AirshipReceiver(File(context.cacheDir, "airship"))

    @Provides
    @Singleton
    fun sessionHostFactory(
        transports: TransportFactory,
        airship: AirshipReceiver,
        drive: RlDriveResponder,
        stream: DefaultLiveFrameRepository,
        photos: GlassesPhotos,
        timers: Timers,
        // A Provider, because these need the connection this factory feeds.
        hearing: Provider<DefaultHearingRepository>,
        assistant: Provider<DefaultAssistantRepository>,
        voiceNotes: Provider<DefaultVoiceNoteRepository>,
        autoCapture: Provider<DefaultAutoCaptureRepository>,
        lease: Provider<DeviceLease>,
        battery: Provider<DefaultBatteryRepository>,
        icons: NotifyIcons,
        internet: InternetSwitch,
        fetcher: DataFetcher,
        tunnel: PhoneInternet,
        panels: Panels,
        bloks: BloksRelay,
        location: LocationShare,
        messages: PhoneMessages,
        sharing: PhoneSharing,
        calls: PhoneCalls,
        media: PhoneMedia,
        captureState: CaptureState,
        leases: LeaseService,
        navigation: Navigation,
        placeSearch: PlaceSearch,
        mapsSupport: MapsSupport,
        mapsStore: MapsStore,
        mapsConstellation: MapsConstellation,
        webApps: DefaultWebAppRepository,
        phoneSensors: PhoneSensors,
        userLocation: UserLocation,
        peerAppInfo: PeerAppInfo,
        motionActivity: MotionActivityResponder,
        ledger: TrustLedger,
    ): SessionHostFactory = RealSessionHostFactory(
        transports,
        responders = mapOf(
            SVC_AIRSHIP to airship,
            SVC_RLDRIVE to drive,
            SVC_MEDIA_STREAMING_CONTROL to stream,
            SVC_ASSISTANT to later(assistant),
            SVC_GLASSES_PHOTO to photos,
            SVC_TAR to timers,
            GlassesNotification.SVC to icons,
            InternetSwitch.SVC to internet,
            InternetSwitch.PING_SVC to internet.ping,
            MotionActivityResponder.SVC to motionActivity,
            DataFetcher.SVC to fetcher,
            PhoneInternet.SVC to tunnel,
            Panels.SVC to panels,
            BloksRelay.SVC to bloks,
            LocationShare.SVC to location,
            PhoneMessages.SVC to messages,
            PhoneSharing.SVC to sharing,
            PhoneCalls.SVC to calls,
            PhoneMedia.SVC to media,
            CaptureState.SVC to captureState,
            LeaseService.SVC to leases,
            Navigation.SVC to navigation,
            PlaceSearch.SVC to placeSearch,
            MapsSupport.SVC to mapsSupport,
            MapsStore.SVC to mapsStore,
            MapsConstellation.SVC to mapsConstellation,
            DefaultWebAppRepository.SVC to webApps,
            PhoneSensors.SVC to phoneSensors,
            UserLocation.SVC to userLocation,
            SVC_PEER_BUILD_INFO to peerAppInfo,
            SVC_HEARING to later(hearing),
            DefaultVoiceNoteRepository.SVC to later(voiceNotes),
            DefaultAutoCaptureRepository.SVC to later(autoCapture),
            ServiceId.CONN_DEVICE_LEASE.value to later(lease),
            DefaultBatteryRepository.ADAPTIVE_SVC to later { battery.get().adaptive },
        ),
        ledger = ledger,
    )

    /** [p]'s responder, fetched when a message comes; closes reach it too. */
    private fun later(p: Provider<out Responder>) = object : Responder {
        override suspend fun respond(message: DataXMessage, connection: DataXConnection) =
            p.get().respond(message, connection)

        override suspend fun closed(channelId: Int, connection: DataXConnection) =
            p.get().closed(channelId, connection)
    }

    @Provides
    @Singleton
    // The reminders need the connection this feeds, so they are fetched when the glasses first ask.
    fun timers(@ApplicationContext context: Context, reminders: Provider<DefaultReminderRepository>): Timers =
        Timers(File(context.filesDir, "timers.json")) { reminders.get() }

    @Provides
    @Singleton
    fun diary(@ApplicationContext context: Context, scopes: CoroutineScopes): DefaultDiaryRepository =
        DefaultDiaryRepository(File(context.filesDir, "assistant"), scopes)

    @Provides
    @Singleton
    fun assistant(
        @ApplicationContext context: Context,
        connection: DefaultGlassesRepository,
        config: DefaultAssistantConfigRepository,
        airship: AirshipReceiver,
        live: DefaultLiveRepository,
        photos: GlassesPhotos,
        settings: DefaultGlassesSettingsRepository,
        diary: DefaultDiaryRepository,
        hub: DefaultMcpRepository,
        hearing: DefaultHearingRepository,
        glassesConfig: DefaultGlassesConfigRepository,
        phone: PhoneActions,
        camera: AssistantCamera,
        kitVoices: KitVoices,
        kitTools: KitTools,
        chatGpt: DefaultChatGptRepository,
        line: PhoneLine,
        brain: ModelConversation,
        stores: Stores,
        voiceNotes: Provider<DefaultVoiceNoteRepository>,
        speech: CloudSpeech,
        models: SpeechModels,
        http: OkHttpClient,
        scopes: CoroutineScopes,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    ): DefaultAssistantRepository = DefaultAssistantRepository(
        context, connection, Voice(context, defaultDispatcher), brain, config, airship, diary,
        defaultDispatcher = defaultDispatcher,
        liveSession = live.wifiSession,
        liveFrame = live::frameNow,
        camera = camera,
        glassesPhotos = photos,
        glassesVoice = { settings.value("assistant_voice_id") },
        liveAiDetailed = { settings.value("detailed_responses_live_ai_enabled").asBool() },
        hearing = hearing,
        processingTimeoutS = { glassesConfig.state.value.values[PROCESSING_TIMEOUT]?.long },
        phone = phone,
        display = { (connection.state.value.buildInfo?.build).isDisplayBuild() },
        cameraAction = camera::act,
        apps = kitVoices,
        stores = stores,
        speech = speech,
        models = models,
        http = http,
        voiceNote = { type, payload -> voiceNotes.get().onStream(type, payload) },
        scopes = scopes,
    )

    @Provides
    @Singleton
    fun brain(
        config: DefaultAssistantConfigRepository,
        diary: DefaultDiaryRepository,
        hub: DefaultMcpRepository,
        phone: PhoneActions,
        kitTools: KitTools,
        chatGpt: DefaultChatGptRepository,
        line: PhoneLine,
        http: HttpClient,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ): ModelConversation = ModelConversation(config, diary, hub, phone, kitTools, chatGpt, line, http, ioDispatcher)

    @Provides
    @Singleton
    fun voiceNotes(
        @ApplicationContext context: Context,
        connection: DefaultGlassesRepository,
        brain: ModelConversation,
        models: SpeechModels,
        scopes: CoroutineScopes,
    ): DefaultVoiceNoteRepository = DefaultVoiceNoteRepository(
        connection,
        File(context.filesDir, "notes/notes.json"),
        ears = { locale, onLine, onProblem -> RecognizerEars(context, models, locale, onLine, onProblem, scopes) },
        summarize = brain::noteSummary,
        scopes = scopes,
    )

    @Provides
    @Singleton
    fun awareLink(@ApplicationContext context: Context, connection: DefaultGlassesRepository, choice: WifiAwareChoice): AwareLink =
        AwareLink(connection, choice, AndroidAwareRadios(context))

    @Provides
    @Singleton
    fun liveWifi(
        @ApplicationContext context: Context,
        connection: DefaultGlassesRepository,
        store: DefaultOwnedPairsRepository,
        hosts: SessionHostFactory,
        meter: LinkMeter,
        lastFrequency: LastFrequency,
        networks: DefaultWifiNetworkRepository,
        device: LiveDevice,
        appStart: LiveAppStart,
        notes: LiveNotes,
        scopes: CoroutineScopes,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        aware: AwareLink,
    ): LiveWifiSession = LiveWifiSession(
        context,
        connection,
        store,
        hosts,
        meter,
        lastFrequency,
        networks,
        device,
        appStart,
        notes,
        scopes,
        ioDispatcher = ioDispatcher,
        aware = aware,
    )

    @Provides
    @Singleton
    fun liveStream(
        @ApplicationContext context: Context,
        connection: DefaultGlassesRepository,
        receiver: DefaultLiveFrameRepository,
        outputs: DefaultLiveOutputRepository,
        meter: LinkMeter,
        wifi: LiveWifiSession,
        control: LiveControl,
        ladder: LiveLadder,
        device: LiveDevice,
        appStart: LiveAppStart,
        notes: LiveNotes,
        liveSettings: LiveSettingsRepository,
        scopes: CoroutineScopes,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ): DefaultLiveRepository = DefaultLiveRepository(
        context,
        connection,
        receiver,
        outputs,
        meter,
        wifi,
        control,
        ladder,
        device,
        appStart,
        notes,
        liveSettings,
        scopes,
        ioDispatcher = ioDispatcher,
    )

    @Provides
    @Singleton
    fun glassesConnection(
        store: DefaultOwnedPairsRepository,
        hosts: SessionHostFactory,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ): DefaultGlassesRepository = DefaultGlassesRepository(store, hosts, ioDispatcher = ioDispatcher)

}
