@file:OptIn(KitInternal::class)

package com.macedonga.visor.data.toolkit

import android.content.Context
import com.macedonga.visor.data.glasses.protocol.Dat
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.GlassesSession
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.session.SessionCommand
import com.macedonga.visor.data.glasses.transport.BluetoothLeTransport
import com.macedonga.visor.data.identity.ConstellationTrustExchange
import com.macedonga.visor.data.kit.DefaultKitGrantRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.dat.DisplayEventPayload
import com.macedonga.visor.data.proto.dat.DwaApiResponse
import com.macedonga.visor.data.proto.dat.DwaEvent
import com.macedonga.visor.data.proto.dat.DwaRequestBody
import com.macedonga.visor.data.proto.dat.InputEvent
import com.macedonga.visor.data.proto.dat.InputEventPayload
import com.macedonga.visor.data.proto.dat.VideoPlaybackEvent
import com.macedonga.visor.data.proto.meta.coreux.session.experimental.proto.SessionInput
import com.macedonga.visor.data.proto.meta.coreux.session.proto.SessionStartResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutAlign
import com.macedonga.visor.kit.protocol.LayoutClick
import com.macedonga.visor.kit.protocol.LayoutEnd
import com.macedonga.visor.kit.protocol.LayoutIconName
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutState
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.protocol.LayoutVideoEvent
import com.macedonga.visor.kit.protocol.LayoutVideoState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The toolkit session apps share: an app link of Visor's own to the active pair (its app key proved on svc79), a
 * svc7009 session, and Meta's toolkit app on svc6500, which draws the layouts. It opens on the first app that needs
 * it and closes a little after the last one leaves; the wearer ends it by going back on the glasses. Every session
 * forwards the wearer's band and touchpad gestures: with no layout to show, one without the toolkit app does, so the
 * screen stays as it was and the band stays on the Display. Motion does not use it:
 * [com.macedonga.visor.data.kit.GlassesMotion] reads the glasses' sensors with nothing on their screen.
 */
@Singleton
class ToolkitSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val toolkit: Toolkit,
    private val grants: DefaultKitGrantRepository,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val dat: Dat,
    private val datLayout: DatLayout,
) {
    private val scope = scopes.default("ToolkitSession")
    private val opening = Mutex()

    // One navigation change at a time, so a release in flight cannot undo a start that came after it.
    private val steering = Mutex()
    private var live: Live? = null
    private var closing: Job? = null

    private val owner = MutableStateFlow<String?>(null)

    // The session the shown layout holds open; a layout holds one use of it, whoever shows it.
    private var layoutSession: Live? = null
    private val states =
        MutableSharedFlow<Pair<String, LayoutState>>(replay = 0, extraBufferCapacity = 16)
    private val clicks = MutableSharedFlow<Pair<String, LayoutClick>>(extraBufferCapacity = 64)
    private val videos = MutableSharedFlow<Pair<String, LayoutVideoEvent>>(extraBufferCapacity = 16)

    // Whether the shown layout is a video, which the toolkit app plays alone on the screen.
    @Volatile
    private var showingVideo = false

    private val inputs = MutableSharedFlow<SessionInput>(extraBufferCapacity = 64)
    private var inputUsers = 0
    private var keeper: Job? = null

    // The toolkit app's navigation (nav, select, back, drags), heard while a layout shows; who keeps back for itself.
    private val navigations = MutableSharedFlow<InputEvent>(extraBufferCapacity = 64)

    // The toolkit app's speech recognition, with the session that heard it.
    private val speeches = MutableSharedFlow<Pair<Live, Dat.Speech>>(extraBufferCapacity = 64)
    private var navigationUsers = 0
    private var backKeepers = 0

    /** True while the shown layout's session gives the toolkit app's navigation, which also covers the swipes. */
    val navigating: Boolean get() = layoutSession?.let { !it.ended.isCompleted && it.navigation != null } == true

    /**
     * The toolkit app's navigation while a layout shows: nav, select, back and drags, from the touchpad and the band.
     * With [keepBack] back comes here and the layout stays.
     */
    fun navigation(keepBack: Boolean): Flow<InputEvent> = flow {
        opening.withLock {
            navigationUsers++
            if (keepBack) backKeepers++
        }
        scope.launch { layoutSession?.let { navigate(it) } }
        try {
            navigations.collect { emit(it) }
        } finally {
            withContext(NonCancellable) {
                opening.withLock {
                    navigationUsers--
                    if (keepBack) backKeepers--
                }
                layoutSession?.let { navigate(it) }
            }
        }
    }

    // Gives [session] the input capability while someone listens, with back kept as the listeners want it.
    private suspend fun navigate(session: Live): Unit = steering.withLock {
        if (!session.dam || session.ended.isCompleted) return@withLock
        val (wanted, keep) = opening.withLock { (navigationUsers > 0) to (backKeepers > 0) }
        val now = session.navigation
        // Nobody listens any more: the input capability goes, so the glasses keep their gestures.
        if (!wanted) {
            if (now == null) return@withLock
            runSuspendCatching { session.remove(Dat.INPUT) }
                .onSuccess { session.navigation = null }
                .onFailure { if (!session.ended.isCompleted) log.add("Toolkit: no release of the toolkit app's navigation: ${it.message}") }
            return@withLock
        }
        if (now == keep) return@withLock
        runSuspendCatching {
            if (Dat.INPUT !in session.capabilities) session.add(Dat.INPUT)
            session.request(
                Dat.INPUT,
                dat.inputStart(listOf(Dat.NAV_TOUCHPAD, Dat.NAV_BAND, Dat.NAV_BAND_DRAG), keep)
            )
            session.navigation = keep
        }.onFailure { log.add("Toolkit: no navigation from the toolkit app: ${it.message}") }
    }

    /**
     * What the wearer says, recognised on the Display by the toolkit app, while collected: DAT's speech, in the
     * Display's own language, which comes first. The toolkit app must be on the screen: unless [app] shows a layout,
     * a Listening screen naming [label] does, so the wearer knows who listens. Going back on the glasses ends it, and
     * the flow with `closed`.
     */
    fun speech(app: String, label: String): Flow<SpeechHeard> = channelFlow {
        val session = acquire(app)
        var listening = false
        try {
            if (Dat.SPEECH !in session.capabilities) session.add(Dat.SPEECH)
            if (owner.value == null) {
                if (Dat.DISPLAY !in session.capabilities) session.add(Dat.DISPLAY)
                session.request(
                    Dat.DISPLAY,
                    dat.displayContent(datLayout.payload(listeningScreen(label)))
                )
                listening = true
            }
            launch {
                speeches.filter { it.first === session }
                    .collect { send(SpeechHeard.Event(it.second)) }
            }
            // One recognition serves every app that listens: the first starts it, the last stops it.
            val first = opening.withLock { session.listeners++ == 0 }
            if (first) session.locale =
                dat.speechLocale(session.request(Dat.SPEECH, dat.speechStart()))
            send(SpeechHeard.Language(session.locale))
            log.add(
                "Toolkit: $label hears the Display's speech${
                    session.locale?.let { " in $it" }.orEmpty()
                }"
            )
            val why = session.ended.await()
            throw KitException(
                ErrorCode.CLOSED,
                "The toolkit session ended: $why.",
                reason = "back"
            )
        } finally {
            withContext(NonCancellable) {
                val last = opening.withLock { session.listeners > 0 && --session.listeners == 0 }
                if (!session.ended.isCompleted) {
                    if (last) runSuspendCatching { session.request(Dat.SPEECH, dat.speechStop()) }
                    if (listening && last && owner.value == null) runSuspendCatching {
                        session.request(
                            Dat.DISPLAY,
                            dat.displayClear()
                        )
                    }
                }
                release(session)
            }
        }
    }

    /** What [speech] brings: the language the toolkit app hears in, then its events. */
    sealed interface SpeechHeard {
        class Language(val tag: String?) : SpeechHeard
        class Event(val speech: Dat.Speech) : SpeechHeard
    }

    // A screen of its own while an app listens with no layout of its own on the Display.
    private fun listeningScreen(label: String) = Layout {
        padding = 48
        gap = 16
        align = LayoutAlign.CENTER
        icon(LayoutIconName.THREE_DOT_SPEECH_BUBBLE) { size = 64; alignSelf = LayoutAlign.CENTER }
        text("Listening") { style = LayoutStyle.HEADING; align = LayoutAlign.CENTER }
        text(label) { style = LayoutStyle.META; align = LayoutAlign.CENTER; maxLines = 1 }
    }

    /** The wearer's gestures, from the band and the touchpad, while collected; [app] names the request to set up. */
    fun inputs(app: String): Flow<SessionInput> = flow {
        opening.withLock { if (inputUsers++ == 0) keeper = scope.launch { keep(app) } }
        try {
            inputs.collect { emit(it) }
        } finally {
            withContext(NonCancellable) {
                opening.withLock {
                    if (--inputUsers == 0) {
                        keeper?.cancel()
                        keeper = null
                        live?.takeIf { it.users <= 0 }?.let {
                            it.stop()
                            live = null
                        }
                    }
                }
            }
        }
    }

    // A session without the toolkit app ends when another app comes to the front, and starts only while the glasses
    // are worn: while an app listens, a session is opened again.
    private suspend fun keep(app: String) {
        while (true) {
            val session = runSuspendCatching {
                opening.withLock {
                    live?.takeIf { !it.ended.isCompleted } ?: openSession(app, dam = false)
                }
            }
                .onFailure { log.add("Toolkit: no session for gestures yet: ${it.message}") }
                .getOrNull()
            session?.ended?.await()
            delay(REOPEN_MS)
        }
    }

    /**
     * Shows [layout] for [app], in place of the one shown before, which goes with the reason `replaced`. A layout with a
     * video is that video alone, as on DAT: the toolkit app fetches the URL and plays it.
     */
    suspend fun show(app: String, layout: Layout) {
        val video = layout.root.all().firstOrNull { it.type == LayoutType.VIDEO }?.let { node ->
            node.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: throw KitException(
                    ErrorCode.INVALID_PARAMS,
                    "A video needs an https:// URL.",
                    reason = "invalid_url"
                )
        }
        val session = acquire(app)
        try {
            if (Dat.DISPLAY !in session.capabilities) session.add(Dat.DISPLAY)
            if (showingVideo && video == null) session.request(Dat.DISPLAY, dat.videoStop())
            session.request(
                Dat.DISPLAY,
                if (video != null) dat.videoView(video) else dat.displayContent(
                    datLayout.payload(layout)
                )
            )
        } catch (e: KitException) {
            release(session)
            throw e
        }
        showingVideo = video != null
        if (video != null) videos.tryEmit(
            app to LayoutVideoEvent(
                LayoutVideoState.STARTING,
                time = now()
            )
        )
        val before = owner.value
        layoutSession?.let(::release)
        layoutSession = session
        owner.value = app
        navigate(session)
        if (before != app) {
            before?.let {
                states.tryEmit(
                    it to LayoutState(
                        showing = false,
                        reason = LayoutEnd.REPLACED,
                        time = now()
                    )
                )
            }
            states.tryEmit(app to LayoutState(showing = true, time = now()))
        }
    }

    /** Empties [app]'s layout, back to the toolkit app's black screen. */
    suspend fun close(app: String) {
        if (owner.value != app) return
        owner.value = null
        states.tryEmit(app to LayoutState(showing = false, reason = LayoutEnd.CLOSED, time = now()))
        val session = layoutSession ?: return
        layoutSession = null
        if (!session.ended.isCompleted) {
            if (showingVideo) runSuspendCatching { session.request(Dat.DISPLAY, dat.videoStop()) }
            runSuspendCatching { session.request(Dat.DISPLAY, dat.displayClear()) }
        }
        showingVideo = false
        release(session)
    }

    fun clicks(app: String): Flow<LayoutClick> = clicks.filter { it.first == app }.map { it.second }

    /** The video in [app]'s layout as it starts, ends or fails. */
    fun video(app: String): Flow<LayoutVideoEvent> =
        videos.filter { it.first == app }.map { it.second }

    fun state(app: String): Flow<LayoutState> =
        states.filter { it.first == app }.map { it.second }
            .onStart { emit(LayoutState(showing = owner.value == app, time = now())) }

    private suspend fun acquire(app: String): Live = opening.withLock {
        closing?.cancel()
        live?.takeIf { !it.ended.isCompleted && it.dam }?.let { it.users++; return it }
        // A session without the toolkit app cannot draw: it gives way to one with it, which forwards gestures too.
        live?.takeIf { !it.ended.isCompleted }?.stop()
        val session = openSession(app, dam = true)
        session.users++
        session
    }

    // Under [opening].
    private suspend fun openSession(app: String, dam: Boolean): Live {
        val ready = toolkit.ready(grants.labelOf(app))
        val session = Live(open(ready), dam)
        live = session
        session.start()
        return session
    }

    private fun release(session: Live) {
        if (--session.users > 0) return
        // A short pause first, so an app that shows layout after layout does not reopen the session each time.
        closing = scope.launch {
            delay(IDLE_MS)
            opening.withLock {
                if (live === session && session.users <= 0) {
                    session.stop()
                    live = null
                }
            }
        }
    }

    private fun open(ready: ToolkitReady): GlassesSession = GlassesSession(
        BluetoothLeTransport(context, ready.address, ioDispatcher = ioDispatcher),
        ConstellationTrustExchange(ready.appKey, ready.appPublicKey, ready.version, ready.salt),
    )

    private fun ended(session: Live, why: String) {
        if (!session.ended.complete(why)) return
        log.add("Toolkit: session ended ($why)")
        if (layoutSession === session) {
            owner.value?.let {
                states.tryEmit(
                    it to LayoutState(
                        showing = false,
                        reason = LayoutEnd.BACK,
                        time = now()
                    )
                )
            }
            owner.value = null
            layoutSession = null
        }
        scope.launch { opening.withLock { if (live === session) live = null } }
        // An ended session's link goes too: left up, it reconnects with no session, and the glasses close it each time.
        session.close()
    }

    /** One open session: the link, the toolkit app's channel ([dam]: launched), and the requests waiting for answers. */
    private inner class Live(val link: GlassesSession, val dam: Boolean) {
        private val dat = Dat()

        var users = 0
        val capabilities: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        // Null until the input capability runs; then whether it keeps back for the app.
        @Volatile
        var navigation: Boolean? = null

        // The apps that hear the Display's speech, under [opening], and the language it hears in.
        var listeners = 0

        @Volatile
        var locale: String? = null
        val ended = CompletableDeferred<String>()
        private val started = CompletableDeferred<SessionStartResponse>()
        private val answers = ConcurrentHashMap<String, CompletableDeferred<DwaApiResponse>>()
        private val ids = AtomicInteger()
        private val sessionId = UUID.randomUUID().toString()

        @Volatile
        private var channel: Int? = null
        private var events: Job? = null

        suspend fun start() {
            events = scope.launch { link.events.collect { heard(it) } }
            link.start(scope)
            val result = withTimeoutOrNull(START_MS) { started.await() }
            if (result?.statusValue != Dat.START_OK) {
                stop()
                throw KitException(
                    ErrorCode.FAILED,
                    "The glasses did not start the toolkit session (status ${result?.statusValue}).",
                    reason = "session_failed"
                )
            }
            log.add(if (dam) "Toolkit: session open, toolkit app ${result.dwaVersionName}" else "Toolkit: session open without the toolkit app")
        }

        /** Adds [capability], retrying while the toolkit app comes up after its launch. */
        suspend fun add(capability: Int) {
            var last: Throwable? = null
            repeat(ADD_TRIES) {
                val outcome = runSuspendCatching { request(capability, dat.addCapability(capability)) }
                if (outcome.isSuccess) {
                    capabilities += capability
                    return
                }
                last = outcome.exceptionOrNull()
                delay(ADD_RETRY_MS)
            }
            throw KitException(
                ErrorCode.FAILED,
                "The toolkit app did not take the capability: ${last?.message}",
                reason = "toolkit_app"
            )
        }

        /** Removes [capability] once nothing uses it. */
        suspend fun remove(capability: Int) {
            request(capability, dat.removeCapability(capability))
            capabilities -= capability
        }

        suspend fun request(capability: Int, payload: ByteArray): DwaApiResponse =
            ask { id -> dat.requests(id, capability, payload, System.currentTimeMillis()) }

        private suspend fun request(capability: Int, body: DwaRequestBody): DwaApiResponse =
            ask { id -> listOf(dat.request(id, capability, body, System.currentTimeMillis())) }

        private suspend fun ask(frames: (String) -> List<ByteArray>): DwaApiResponse {
            if (ended.isCompleted) throw KitException(
                ErrorCode.CLOSED,
                "The toolkit session ended.",
                reason = "back"
            )
            val id = "v${ids.incrementAndGet()}"
            val answer = CompletableDeferred<DwaApiResponse>().also { answers[id] = it }
            frames(id).forEach(::send)
            val response = withTimeoutOrNull(ANSWER_MS) { answer.await() }
            answers.remove(id)
            when {
                response == null -> throw KitException(
                    ErrorCode.TIMEOUT,
                    "The toolkit app did not answer."
                )

                response.status != Dat.STATUS_OK -> throw KitException(
                    ErrorCode.FAILED,
                    "The toolkit app refused: ${refusal(response)}",
                    reason = "toolkit_app",
                )
            }
            return response
        }

        private fun refusal(r: DwaApiResponse): Any = when {
            r.hasError() -> "${r.error.code}: ${r.error.message}"
            r.hasCapabilityDenied() -> r.capabilityDenied.reason
            else -> r.status
        }

        // Only a channel's first frame names its service: a frame that names it again opens it anew.
        private fun send(frame: ByteArray) = link.submit(
            SessionCommand { s ->
                val connection = s.connection ?: return@SessionCommand
                val open = channel
                if (open != null) return@SessionCommand connection.send(
                    open,
                    frame,
                    messageType = Dat.REQUEST
                )
                val opened = connection.openChannel(Dat.DWA_SERVICE).also { channel = it }
                connection.send(
                    opened,
                    frame,
                    messageType = Dat.REQUEST,
                    serviceId = Dat.DWA_SERVICE
                )
            },
        )

        private fun heard(event: Any) {
            when (event) {
                is LinkStateChanged -> when (event.state) {
                    LinkState.READY -> log.add("Toolkit: app link ready, trust ${link.trustResult}")
                        .also {
                            send7009(
                                Dat.SESSION_START_REQUEST,
                                dat.sessionStart(
                                    context.packageName,
                                    sessionId,
                                    "Visor",
                                    SDK_VERSION,
                                    usesDam = dam
                                )
                            )
                        }
                    // Before the session starts, a lost link reconnects on its own: [start] waits for it.
                    LinkState.LOST, LinkState.DISCONNECTED -> if (started.isCompleted) ended(
                        this,
                        "link ${event.state.name.lowercase()}"
                    )

                    else -> Unit
                }
                // The toolkit app was not up yet: the next request opens a new channel.
                is DataXError -> if (event.serviceId == Dat.DWA_SERVICE) channel = null
                is ProtocolError -> log.add("Toolkit: app link: ${event.detail}")
                // A message that cannot be read must not end the session.
                is ServiceData -> runCatching { heard(event) }
                    .onFailure { log.add("Toolkit: unreadable svc${event.serviceId} type ${event.messageType}: ${it.message}") }
            }
        }

        private fun heard(event: ServiceData) {
            when (event.serviceId) {
                Dat.SESSION_SERVICE -> when (event.messageType) {
                    Dat.SESSION_START_RESPONSE -> started.complete(
                        SessionStartResponse.parseFrom(
                            event.payload
                        )
                    )

                    Dat.SESSION_STOP -> ended(
                        this,
                        if (dam) "the wearer left the toolkit app" else "the glasses ended it"
                    )

                    Dat.SESSION_INPUT -> input(SessionInput.parseFrom(event.payload))
                }

                Dat.DWA_SERVICE -> when (event.messageType) {
                    Dat.RESPONSE -> DwaApiResponse.parseFrom(event.payload)
                        .let { answers[it.requestMessageId]?.complete(it) }

                    Dat.EVENT -> event(DwaEvent.parseFrom(event.payload))
                }
            }
        }

        private fun event(e: DwaEvent) {
            if (!e.hasCapabilityEventPayload()) return
            val payload = e.capabilityEventPayload
            when (e.capability) {
                Dat.INPUT -> InputEventPayload.parseFrom(payload).inputData.eventsList.forEach {
                    navigations.tryEmit(
                        it
                    )
                }

                Dat.SPEECH -> dat.speech(payload)?.let { heard ->
                    // The toolkit app hears one utterance a start, as DAT's: while apps listen, Visor starts the next.
                    if (heard.done && listeners > 0) {
                        scope.launch {
                            delay(SPEECH_RESTART_MS)
                            if (listeners > 0 && !ended.isCompleted) runSuspendCatching {
                                request(
                                    Dat.SPEECH,
                                    dat.speechStart()
                                )
                            }
                        }
                    }
                    speeches.tryEmit(this to heard)
                }

                Dat.DISPLAY -> {
                    val app = owner.value ?: return
                    val shown = DisplayEventPayload.parseFrom(payload)
                    if (shown.displayEvent.hasClick()) clicks.tryEmit(
                        app to LayoutClick(
                            shown.displayEvent.click.identifier,
                            now()
                        )
                    )
                    if (shown.hasVideoEvent()) videoEvent(shown.videoEvent)?.let {
                        videos.tryEmit(
                            app to it
                        )
                    }
                    if (shown.displayEvent.hasBack() && layoutSession === this) {
                        owner.value = null
                        layoutSession = null
                        states.tryEmit(
                            app to LayoutState(
                                showing = false,
                                reason = LayoutEnd.BACK,
                                time = now()
                            )
                        )
                        release(this)
                    }
                }
            }
        }

        private fun send7009(type: Int, payload: ByteArray) =
            link.submit(SessionCommand { s ->
                s.connection?.sendOnService(
                    Dat.SESSION_SERVICE,
                    type,
                    payload
                )
            })

        fun stop() {
            ended.complete("closed")
            send7009(Dat.SESSION_STOP_REQUEST, dat.sessionStop(sessionId))
            close()
        }

        fun close() {
            scope.launch {
                delay(STOP_GRACE_MS)
                link.stop()
                events?.cancel()
            }
        }
    }

    // One gesture comes as several key codes (the finger's or the touchpad's, and the generic one) within milliseconds.
    @Volatile
    private var lastInput: SessionInput? = null

    private fun input(input: SessionInput) {
        val repeat = lastInput?.let {
            it.sourceValue == input.sourceValue && it.gestureValue == input.gestureValue && it.actuatorValue == input.actuatorValue && input.timestampMs - it.timestampMs in 0..REPEAT_MS
        } == true
        lastInput = input
        if (!repeat) inputs.tryEmit(input)
    }

    private fun LayoutNode.all(): List<LayoutNode> = listOf(this) + children.flatMap { it.all() }

    // The toolkit app's VideoPlaybackEvent as the VDK names it; stopped means our own stop.
    private fun videoEvent(event: VideoPlaybackEvent): LayoutVideoEvent? = when (event.type) {
        Dat.VIDEO_STARTED -> LayoutVideoEvent(LayoutVideoState.PLAYING, time = now())
        Dat.VIDEO_ENDED, Dat.VIDEO_STOPPED -> LayoutVideoEvent(LayoutVideoState.ENDED, time = now())
        Dat.VIDEO_ERROR -> LayoutVideoEvent(
            LayoutVideoState.FAILED,
            VIDEO_ERRORS[event.error] ?: "playback_failed",
            now()
        )

        else -> null
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val SDK_VERSION = "1.0.1"
        const val START_MS = 15_000L
        const val ANSWER_MS = 5_000L
        const val ADD_TRIES = 8
        const val ADD_RETRY_MS = 700L
        const val IDLE_MS = 5_000L
        const val STOP_GRACE_MS = 500L
        const val REOPEN_MS = 3_000L
        const val REPEAT_MS = 30L
        const val SPEECH_RESTART_MS = 300L

        // By VideoPlaybackEvent's error.
        val VIDEO_ERRORS = mapOf(
            1 to "invalid_url",
            2 to "playback_failed",
            3 to "playback_failed",
            4 to "invalid_dimensions"
        )
    }
}
