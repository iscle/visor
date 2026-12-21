package com.macedonga.visor.data.assistant

import android.content.Context
import com.macedonga.visor.data.assistant.svc15.ActionFulfilment
import com.macedonga.visor.data.assistant.svc15.Answering
import com.macedonga.visor.data.assistant.svc15.AssistantLanguage
import com.macedonga.visor.data.assistant.svc15.GlassesToolCalls
import com.macedonga.visor.data.assistant.svc15.LiveAudioPlayout
import com.macedonga.visor.data.assistant.svc15.LiveTurns
import com.macedonga.visor.data.assistant.svc15.MicListener
import com.macedonga.visor.data.assistant.svc15.PhoneQuestions
import com.macedonga.visor.data.assistant.svc15.QuestionPhotos
import com.macedonga.visor.data.assistant.svc15.ResourceSync
import com.macedonga.visor.data.assistant.svc15.Svc15Inbound
import com.macedonga.visor.data.assistant.svc15.Svc15Registration
import com.macedonga.visor.data.assistant.svc15.Svc15Session
import com.macedonga.visor.data.assistant.svc15.Svc15Wire
import com.macedonga.visor.data.assistant.svc15.TurnBook
import com.macedonga.visor.data.assistant.svc15.VoiceActions
import com.macedonga.visor.data.assistant.svc15.WakePhrase
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.proto.meta.assistant.voiceStreamHeader
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.LiveAiPhase
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** "Hey Meta" answered by this phone: svc15 registration on each link, then every turn answered with the user's model. */
class DefaultAssistantRepository(
    private val context: Context,
    private val connection: DefaultGlassesRepository,
    voice: Voice,
    private val brain: ModelConversation,
    private val store: DefaultAssistantConfigRepository,
    airship: AirshipReceiver,
    override val diary: DefaultDiaryRepository,
    /** The Live view's Wi-Fi session while there is one: "Hey Meta" keeps working on it. */
    liveSession: Flow<DataXConnection?>,
    /** The Live view's picture now, when one runs: the image for every question asked meanwhile. */
    liveFrame: suspend () -> ByteArray?,
    /** The camera stream for Live AI: on, off, and whether frames are coming. */
    private val camera: LiveAiCamera,
    /** The photos the glasses take for questions, on svc53. */
    glassesPhotos: GlassesPhotos,
    /** The voice the glasses speak in (assistant_voice_id), for answers in their own voice. */
    private val glassesVoice: () -> String?,
    /** The wearer asked the glasses for detailed Live AI answers (detailed_responses_live_ai_enabled). */
    liveAiDetailed: () -> Boolean,
    /** Conversation focus, which the phone starts when the wearer asks for it by voice. */
    hearing: DefaultHearingRepository,
    /** How long the glasses wait for an answer (assistant_on_sn.default_processing_timeout_s), when known. */
    processingTimeoutS: () -> Long?,
    /** The phone's player, for pausing, resuming and skipping by voice. */
    phone: Phone,
    /** The connected glasses have a display: each answer then comes with a card for it. */
    private val display: () -> Boolean,
    cameraAction: suspend (CameraAction) -> Boolean,
    /** Apps that answer the questions naming them, through the VDK. */
    apps: AppVoices,
    stores: Stores,
    /** The cloud voice, when the wearer chose one. */
    speech: CloudSpeech,
    /** The phone's speech models, which hear the glasses. */
    private val models: SpeechModels,
    /** The app's HTTP client, which the live models' WebSocket is made from. */
    http: OkHttpClient,
    /** A voice note's audio, which comes on this stream: true when the note took it. */
    voiceNote: (Int, ByteArray) -> Boolean = { _, _ -> false },
    scopes: CoroutineScopes,
    defaultDispatcher: CoroutineDispatcher,
) : Responder, AssistantRepository {
    private val oxide = Svc15Codec()

    private val thrift = Thrift()

    private val liveSocket by lazy { http.liveSocket() }

    private val _notes = MutableSharedFlow<String>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    // A send on a channel the glasses closed, or after the link went, throws: it is logged, not a crash.
    private val scope =
        scopes.default("Assistant") { say("Failed: $it") }

    /** Every turn, oldest first. */
    val turns: StateFlow<List<TurnRecord>> = diary.turns

    private val language: AssistantLanguage = AssistantLanguage(
        context, store, models,
        // The glasses' last language, kept so the speech model can be fetched at launch, before they connect.
        glassesLanguage = stores.part(Shelf.SETTINGS, "glasses_language", ""),
        glassesVoice = glassesVoice,
        link = { session.link },
        say = ::say,
    )
    private val session: Svc15Session = Svc15Session(glassesVoice, language::chosenLocale)
    private val wake = WakePhrase { brain.wakePhrase = it }
    private val wire = Svc15Wire(oxide, thrift, session, display, glassesVoice, ::say)
    private val registration = Svc15Registration(session, wire, connection, scope, ::say)
    private val book = TurnBook(
        context, diary, store, brain, processingTimeoutS,
        link = { session.link },
        appLocale = language::appLocale,
        scope = scope,
        say = ::say,
    )
    private val photos = QuestionPhotos(store, glassesPhotos, oxide, scope, ::say)
    private val tools = GlassesToolCalls(oxide, thrift, wire, display, ::say)
    private val answering = Answering(
        context, store, brain, session, wire, photos, book, language, wake, voice, oxide, speech, liveFrame,
        cameraAction, display, scope, defaultDispatcher, ::say,
    )
    private val liveTurns = LiveTurns(
        store, brain, answering, book, language, liveFrame, liveAiDetailed,
        liveSocket = { liveSocket },
        playout = { LiveAudioPlayout(session, wire, book, diary, ::liveSessionId, scope, ::say) },
        liveSession = ::liveSessionId,
        scope = scope,
        say = ::say,
    )

    override val phase: StateFlow<AssistantPhase> = session.phase

    /** The wearer's own wake phrase, enrolled on the glasses: the phone hears it and leaves it out like "Hey Meta". */
    override var customWakePhrase: String?
        get() = wake.phrase
        set(value) {
            wake.phrase = value
        }

    override val wakeWord = CustomWakeWord(
        send = { id, body ->
            val l = session.link
            val m0 = l?.m0
            if (l == null || m0 == null) false
            else runSuspendCatching { wire.sendNetEvent(l, m0, oxide.netEvent(id, body)) }
                .onFailure { say("Custom wake word: event $id did not go: ${it.message}") }
                .isSuccess
        },
        headset = { ms, note, peak ->
            context.headsetTake((connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address,
                ms,
                note,
                peak
            )
        },
    )

    private val liveAi = LiveAi(context, models, scope, object : LiveAiHost {
        override suspend fun event(id: Int, body: ByteArray) {
            val l = session.link ?: return
            val m0 = l.m0 ?: return
            wire.sendNetEvent(l, m0, oxide.netEvent(id, body))
        }

        override suspend fun answer(subInteraction: String, question: String, audio: ByteArray?) {
            session.link?.let { liveTurns.answer(it, subInteraction, question, audio) }
        }

        override fun wantAudio(): Boolean = answering.wantAudio()

        override val useLiveModel: Boolean
            get() = store.config.value.hasLiveModel

        override suspend fun openLiveSession(
            locale: Locale,
            onFailed: () -> Unit
        ): LiveModelSession? =
            liveTurns.openSession(locale, onFailed)

        override fun cameraOn() {
            camera.on()
        }

        override fun cameraOff() {
            camera.off()
        }

        override fun note(text: String) = say(text)
    }, display,
    scopes = scopes,)

    override val liveAiPhase: StateFlow<LiveAiPhase> = liveAi.phase

    private val pace = stores.part(Shelf.SETTINGS, "speech_pace", 15f)
    override var speechPace: Float
        get() = pace.value
        set(value) = pace.update { value }

    private val actions = VoiceActions(
        connection, brain, diary, session, wire, answering, book, tools, hearing, phone, apps, display, scope, ::say,
    )
    private val listener = MicListener(context, store, models, session, answering, language, wake, oxide, scopes, scope, ::say)
    private val questions = PhoneQuestions(connection, diary, brain, session, book, language, oxide, liveTurns::note, display, scope, ::say)
    private val inbound = Svc15Inbound(
        store, diary, session, language, wake, wire, photos, tools, book, answering, actions, listener, questions,
        liveAi, wakeWord, ActionFulfilment({ brain.handset }, ::say), ResourceSync(::say), voiceNote, display, oxide, thrift,
        scope, ::say,
    )

    /** The phone's messaging, for replies by voice and the model's message tools; set by the notification listener. */
    var messaging: Messaging?
        get() = actions.messaging
        set(value) {
            actions.messaging = value
        }

    init {
        airship.extras += photos.extras
        scope.launch {
            combine(
                connection.state.map { it.link == LinkState.READY }.distinctUntilChanged(),
                store.config.map { it.enabled }.distinctUntilChanged(),
            ) { ready, enabled -> ready to enabled }.collectLatest { (ready, enabled) ->
                // Every change drops the link, as before: a newer one arriving while this waits for the owner must not skip it.
                withContext(NonCancellable) { session.drop() }
                // A pause is the Live view's move to Wi-Fi, which Live AI's own camera causes.
                if (!ready && !connection.paused) liveAi.end("the glasses disconnected")
                session.show(
                    when {
                        !enabled -> AssistantPhase.OFF
                        !ready -> AssistantPhase.WAITING
                        else -> AssistantPhase.REGISTERING
                    }
                )
                if (ready && enabled) connection.submit { mux -> scope.launch { registration.bringUp(mux) } }
            }
        }
        scope.launch { camera.frames.collect { if (it) liveAi.onFirstFrame() } }
        // A language switch restarts the glasses' assistant, which closes our channels: register again once it settles.
        scope.launch {
            connection.errors.collect { e ->
                if (e.serviceId == SVC_ASSISTANT && e.errorId in CHANNEL_GONE) session.link?.let {
                    registration.registerAgain(
                        it,
                        e.channelId
                    )
                }
            }
        }
        // Before the glasses connect, prepare the language last heard from them.
        scope.launch {
            language.prepareSpeech(
                session.link?.let(language::spoken) ?: language.chosenLocale()
            ?: store.config.value.speechLanguage.takeIf { it.isNotEmpty() }
                ?.let(Locale::forLanguageTag)
            ?: language.glassesLanguage.value.takeIf { it.isNotEmpty() }?.let(Locale::forLanguageTag)
            ?: language.phoneLocale
            )
        }
        // A speech language of the wearer's own needs the phone's model for it.
        scope.launch {
            store.config.map { it.speechLanguage }.distinctUntilChanged().collect { tag ->
                if (tag.isNotEmpty() && language.chosenLocale() == null) language.prepareSpeech(
                    Locale.forLanguageTag(
                        tag
                    )
                )
            }
        }
        scope.launch {
            glassesPhotos.arrived.collect { (id, bytes) -> photos.arrived(id, bytes) }
        }
        scope.launch { book.keepLinesWritten() }
        // While the Live runs over Wi-Fi the Bluetooth session is paused; the assistant registers on the Wi-Fi one.
        scope.launch {
            liveSession.collectLatest { mux ->
                if (mux != null && store.config.value.enabled) {
                    say("Moving the assistant onto the Live view's Wi-Fi session")
                    registration.bringUp(mux)
                }
            }
        }
    }

    private fun say(text: String) {
        _notes.tryEmit(text)
    }

    private fun liveSessionId(): String = liveAi.sessionId.ifEmpty { liveAi.interaction }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        val l = session.link ?: return
        if (connection === l.mux) registration.registerAgain(l, channelId)
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) =
        inbound.respond(message, connection)

    override suspend fun ask(question: String): String = brain.answer(question, language.locale).text

    override fun askFromPhone(question: String, conversation: String?): String =
        questions.askFromPhone(question, conversation)

    override fun askOnDisplay(question: String, conversation: String?): String? =
        questions.askOnDisplay(question, conversation)

    override fun askAgain(id: String) = questions.askAgain(id)

    override fun openConversation(): String? = questions.openConversation()

    override fun writeLines(date: LocalDate) = book.writeLines(date)

    companion object {
        // svc15's statuses for a channel its restarted assistant closed.
        private val CHANNEL_GONE = setOf(0xc002, 0xc010)

        /** The header of an answer's audio; an empty [streamId] is left out. */
        fun streamHeader(streamId: String, interaction: String): ByteArray = voiceStreamHeader {
            if (streamId.isNotEmpty()) this.streamId = streamId
            interactionId = interaction
            audioEncodingValue = 1
            isInterruptible = true
            ttsUseCaseValue = 1
        }.toByteArray()
    }
}
