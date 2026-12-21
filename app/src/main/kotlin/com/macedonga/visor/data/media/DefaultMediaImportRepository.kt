package com.macedonga.visor.data.media

import android.content.Context
import com.macedonga.visor.data.features.steadiedOnGlasses
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.WifiUnavailable
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.media.MediaNotes.Companion.now
import com.macedonga.visor.data.preferences.KeepOnGlasses
import com.macedonga.visor.data.preferences.PhoneSteady
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.hasCamera
import com.macedonga.visor.domain.model.glasses.productId
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.ImportFailure
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.Transfer
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.util.wifiDirectAllowed
import com.macedonga.visor.util.wifiIsOn
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lists the captures on the glasses, fetches them over Wi-Fi Direct, and saves them to the gallery.
 * Bluetooth is only the fallback when Wi-Fi Direct fails. What each way of fetching does is in [WifiImport],
 * [BluetoothImport] and [PreviewFetcher]; this decides which runs when, and what comes of each file.
 */
@Singleton
class DefaultMediaImportRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    albums: DefaultAlbumRepository,
    private val connection: DefaultGlassesRepository,
    private val receiver: AirshipReceiver,
    settings: DefaultGlassesSettingsRepository,
    private val steady: PhoneSteady,
    private val keepOnGlasses: KeepOnGlasses,
    private val list: CaptureList,
    private val previewFetcher: PreviewFetcher,
    private val wifi: WifiImport,
    private val bluetooth: BluetoothImport,
    private val bugReports: BugReports,
    private val mediaNotes: MediaNotes,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : MediaImportRepository {
    private val scope = scopes.io("MediaImport")

    override val captures: StateFlow<List<Capture>> = list.all

    override val transfers: StateFlow<List<Transfer>> get() = receiver.transfers

    private val _saved = MutableStateFlow(0)
    override val saved: StateFlow<Int> = _saved.asStateFlow()

    private val _problem = MutableStateFlow<ImportFailure?>(null)
    override val problem: StateFlow<ImportFailure?> = _problem.asStateFlow()

    override val overBluetooth: StateFlow<Boolean> = bluetooth.active

    private val _importing = MutableStateFlow(false)
    override val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _inFlight = MutableStateFlow<Set<String>>(emptySet())

    override val inFlight: StateFlow<Set<String>> = _inFlight.asStateFlow()

    // Asked for while another import ran: they go next. Guarded by this, with running and inFlight's additions.
    private val queued = LinkedHashSet<String>()

    // Captures that are not media, logged once each.
    private val noticed = Collections.synchronizedSet(HashSet<String>())

    // The import running.
    @Volatile
    private var running: Job? = null

    override val index = GalleryIndex(context)

    override val fresh: StateFlow<List<Capture>> =
        combine(captures, index.entries, index.dismissed) { list, kept, dismissed ->
            list.filter { isFresh(it, kept, dismissed) }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val progressOf = ImportProgress()

    override val progress: StateFlow<Map<String, Float?>> =
        combine(inFlight, receiver.transfers, captures, progressOf::of)
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    // Deletes asked for on this Bluetooth session, so a second listing does not ask again.
    private val deleteAsked = Collections.synchronizedSet(HashSet<String>())

    /** Where the phone was when the glasses took something. */
    val places = PlaceLog(context)

    val darkroom = Darkroom(context, index, ioDispatcher = ioDispatcher)

    private val _imported = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Each capture as it lands in the gallery, by handle; [index] says where. */
    val imported: SharedFlow<String> = _imported.asSharedFlow()

    private val steadiedOnGlasses = settings.steadiedOnGlasses()

    private val assembly = Assembly(
        context, albums, index, places, mediaNotes::say,
        onSaved = { handle ->
            _saved.update { it + 1 }
            _imported.tryEmit(handle)
            _inFlight.update { it - handle }
            // A problem about captures that have now arrived is no longer one.
            _problem.update { p ->
                p?.copy(handles = p.handles - handle)?.takeIf { it.handles.isNotEmpty() }
            }
            deleteFromGlasses(handle)
        },
        onFailed = { handle, _ -> report(handle, ImportFailure.Kind.NOT_SAVED) },
        steadyOnPhone = { steady.on.value },
        scopes = scopes,
        steadiedOnGlasses = steadiedOnGlasses,
    )

    /** [handle] is no longer coming: it joins the problem on show, or starts one of [kind]. */
    private fun report(handle: String, kind: ImportFailure.Kind) {
        _inFlight.update { it - handle }
        _problem.update { p ->
            p?.copy(handles = p.handles + handle) ?: ImportFailure(
                kind,
                setOf(handle)
            )
        }
    }

    override val previews: StateFlow<Map<String, File>> = previewFetcher.files

    @Volatile
    private var lastAutoRefresh = 0L

    /** Every status line, for the event log. */
    val notes: SharedFlow<String> = mediaNotes.lines

    init {
        receiver.describe = list::describe
        // Pieces left from a transfer that was cut short, for longer than any transfer runs.
        scope.launch { assembly.saveStragglers(olderThanMs = 10 * 60_000L) }
        scope.launch { receiver.notes.collect(mediaNotes::say) }
        scope.launch { receiver.received.collect(::keep) }
        scope.launch {
            connection.serviceData.collect { data ->
                runCatching<Unit> {
                    when (data.serviceId) {
                        SVC_MEDIA -> onMedia(data)
                        BugReports.SVC -> bugReports.onMessage(data)
                    }
                }.onFailure { mediaNotes.say("Could not read svc${data.serviceId} type ${data.messageType}: ${it.message}") }
            }
        }
        scope.launch {
            connection.state.map { it.link }.distinctUntilChanged().collect { link ->
                when (link) {
                    LinkState.READY -> {
                        // Another pair's captures are not on these glasses.
                        if (list.listFor(connection.state.value.target?.serial)) following = null
                        previewFetcher.newSession()
                        deleteAsked.clear()
                        refresh()
                    }

                    LinkState.LOST, LinkState.DISCONNECTED -> if (!wifi.onWifi) receiver.abandon()
                    else -> Unit
                }
            }
        }
    }

    override fun refresh() {
        // Glasses with no camera keep no captures.
        if (!((connection.state.value.buildInfo?.build).productId()).hasCamera()) return
        connection.submit { it.enumerateCaptures() }
    }

    // Handles asked for since the person last chose "import all new": what is taken meanwhile follows on its own.
    @Volatile
    private var following: Set<String>? = null

    override fun importAllNew() {
        val fresh = captures.value.filter { isFresh(it) }
        following = fresh.map { it.handle }.toSet()
        import(fresh)
    }

    private fun isFresh(
        c: Capture,
        kept: Map<String, Kept> = index.entries.value,
        dismissed: Set<String> = index.dismissed.value
    ) =
        c.isNew && c.isMedia && c.handle !in kept && c.handle !in dismissed

    /**
     * Delete from the glasses what is on this phone, as the Meta app does once it has a capture, and what the person
     * deleted here. Each handle once per Bluetooth session; dropped while Wi-Fi has the glasses, so the listing after
     * catches up.
     */
    private fun deleteFromGlasses(handle: String) {
        if (keepOnGlasses.on.value || !deleteAsked.add(handle)) return
        connection.submit { it.deleteCapture(handle) }
    }

    /** The glasses no longer have [handle]: it leaves the list, and its preview this phone. */
    private fun gone(handle: String) {
        val capture = list.remove(handle) ?: return
        capture.preview?.let { previewFetcher.forget(it.id) }
    }

    /** After an "import all new", what was taken while it ran is imported too, each capture once. */
    private fun followUp() {
        val asked = following ?: return
        if (_importing.value) return
        val more = captures.value.filter { isFresh(it) && it.handle !in asked }
        following = if (more.isEmpty()) null else asked + more.map { it.handle }
        if (more.isEmpty()) return
        mediaNotes.say("${more.size} more taken meanwhile")
        import(more)
    }

    override fun import(captures: List<Capture>) {
        if (captures.isEmpty()) return
        synchronized(this) {
            _inFlight.update { it + captures.map { c -> c.handle } }
            val busy = running?.isActive == true
            // A silent import gives way after STUCK_MILLIS; one waiting on Bluetooth never does.
            if (busy && (overBluetooth.value || now() - maxOf(
                    mediaNotes.lastProgress,
                    receiver.lastActivity
                ) < STUCK_MILLIS)
            ) {
                queued += captures.map { it.handle }
                return
            }
            val stuck = running.takeIf { busy }
            _importing.value = true
            mediaNotes.progressed()
            val job = scope.launch(start = CoroutineStart.LAZY) { importNow(captures, stuck) }
            running = job
            job.start()
        }
    }

    private suspend fun importNow(captures: List<Capture>, stuck: Job?) {
        if (stuck != null) {
            mediaNotes.say("The last import stopped answering: starting again")
            withTimeoutOrNull(STUCK_JOIN_MILLIS) { stuck.cancelAndJoin() }
        }
        val self = currentCoroutineContext()[Job]
        val handles = captures.map { it.handle }.toSet()
        _problem.value = null
        mediaNotes.say(mediaNotes.grants())
        try {
            when {
                !context.wifiIsOn() -> {
                    mediaNotes.say("Turn on Wi-Fi first: media comes over Wi-Fi Direct")
                    _problem.value = ImportFailure(ImportFailure.Kind.WIFI_OFF, handles = handles)
                }

                !context.wifiDirectAllowed() -> {
                    mediaNotes.say("Allow Wi-Fi Direct first")
                    _problem.value =
                        ImportFailure(ImportFailure.Kind.NOT_ALLOWED, handles = handles)
                }

                else -> if (!wifi.fetch(captures)) {
                    val missing =
                        handles.filterTo(HashSet()) { it in _inFlight.value && !assembly.hasMain(it) }
                    if (missing.isNotEmpty()) {
                        mediaNotes.say("${missing.size} did not come: the glasses went quiet")
                        _problem.update { p ->
                            ImportFailure(
                                ImportFailure.Kind.CUT_OFF,
                                handles = missing + p?.handles.orEmpty()
                            )
                        }
                    }
                }
            }
        } catch (unavailable: WifiUnavailable) {
            mediaNotes.say("${unavailable.message}. Falling back to Bluetooth, which is slow")
            // Said only if Bluetooth does not bring them either: while it might, the import is still running.
            val why = ImportFailure(unavailable.kind, handles)
            if (!bluetooth.fetch(captures, _inFlight)) {
                // Glasses that are gone are the thing to fix, whatever Wi-Fi did.
                val gone = connection.state.value.link != LinkState.READY
                _problem.update { p ->
                    (if (gone) ImportFailure(ImportFailure.Kind.CUT_OFF) else why).copy(handles = (handles intersect _inFlight.value) + p?.handles.orEmpty())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mediaNotes.say("Import failed: ${error.message}")
            _problem.value = ImportFailure(ImportFailure.Kind.FAILED, handles)
        } finally {
            bluetooth.end()
            // After STRAGGLER_MILLIS, a capture still missing a piece is saved with what it has.
            scope.launch {
                delay(STRAGGLER_MILLIS)
                assembly.saveStragglers(olderThanMs = STRAGGLER_MILLIS / 2)
            }
            // A capture with pieces here stays in flight until put together; the rest are no longer coming.
            _inFlight.update {
                it - captures.map { c -> c.handle }.filterNot(assembly::hasMain).toSet()
            }
            // Only the import still in charge clears the flag and runs the queue.
            val next = synchronized(this) {
                if (running !== self) return@synchronized emptySet<String>()
                running = null
                _importing.value = false
                val queuedNow = queued.toSet().also { queued.clear() }
                if (queuedNow.isEmpty()) _inFlight.update {
                    it.filterTo(
                        HashSet(),
                        assembly::hasMain
                    )
                }
                queuedNow
            }
            if (next.isNotEmpty()) {
                val more = this@DefaultMediaImportRepository.captures.value.filter { it.handle in next }
                _inFlight.update { it - (next - more.map { c -> c.handle }.toSet()) }
                import(more)
            }
        }
    }

    override suspend fun stop() {
        synchronized(this) {
            _inFlight.update { it - queued }
            queued.clear()
        }
        running?.cancelAndJoin()
    }

    private fun onMedia(data: ServiceData) {
        when (data.messageType) {
            MT_CAPTURE -> data.payload.parseCapture()?.let { capture ->
                if (!capture.isMedia && noticed.add(capture.handle)) {
                    mediaNotes.say("Skipped a capture of kind ${capture.kindCode}: no photo or video in it, assets ${capture.assets.map { it.kind }}")
                }
                list.put(capture)
            }

            MT_LIST_DONE -> {
                val kept = index.entries.value
                val dismissed = index.dismissed.value
                for (c in captures.value) if (c.handle in kept || c.handle in dismissed) deleteFromGlasses(
                    c.handle
                )
                previewFetcher.fetch(captures.value)
                followUp()
            }

            MT_DELETE_OK -> data.payload.decodeToString().trimEnd('\u0000').let { handle ->
                gone(handle)
                mediaNotes.say("Deleted ${handle.take(8)} from the glasses")
            }
            // "<handle>:<reason>"; a capture they no longer have is as good as deleted.
            MT_DELETE_FAIL -> data.payload.decodeToString().trimEnd('\u0000').let { text ->
                val handle = text.substringBefore(':')
                val reason = text.substringAfter(':', "").trim()
                if (reason.contains("No such capture")) gone(handle)
                else mediaNotes.say("The glasses kept ${handle.take(8)}: ${reason.ifEmpty { "no reason given" }}")
            }

            MT_ASSET_GONE -> mediaNotes.say("The glasses could not send a preview")
            MT_LINK_CHANGE_OK -> mediaNotes.say("The glasses queued ${data.payload.decodeToString().take(8)}")
            MT_CAPTURE_GONE -> mediaNotes.say("The glasses no longer have that capture")
            else -> if (data.messageType >= 0x8000) mediaNotes.say(
                "The glasses refused the request (0x%04x)".format(
                    data.messageType
                )
            )
        }
    }

    /** Gets each bug report zip before it goes to Download/Visor. */
    var bugReportReader: ((File) -> Unit)?
        get() = bugReports.reader
        set(value) {
            bugReports.reader = value
        }

    /** [input] steadied or cut as an import would, into [output], with the logs kept for [handle]: for checking by hand. */
    suspend fun finishAgain(
        input: File,
        handle: String,
        output: File,
        landscape: Boolean,
        steadiness: Int
    ): String {
        val logs = index.originals(handle)
        val done = context.finishVideo(input,
            output,
            File(logs, Assembly.IMU),
            File(logs, Assembly.FRAMES),
            steadiness,
            landscape,
            { steady.on.value },
            steadiedOnGlasses
        )
        return done?.let { "steadied ${it.steadied}, landscape ${it.landscape}, hyperlapsed ${it.hyperlapsed}" }
            ?: "nothing to do"
    }

    override fun requestBugReport(mode: Int?) = bugReports.request(mode)

    private fun keep(received: Received) {
        if (received.offer.namespace == NAMESPACE_BUGREPORT) {
            bugReports.keep(received)
            return
        }
        try {
            val capture = list.owning(received.offer.uuid)
            val ext = extension(received.file)
            // Every capture's small JPEG is kept for the list, whatever else happens to the file.
            if (received.verified && ext == "jpg" && received.offer.size < PREVIEW_MAX_BYTES) {
                previewFetcher.keep(received)
                // A preview for a capture not in the list is one just taken.
                if (capture == null && now() - lastAutoRefresh > 3_000) {
                    lastAutoRefresh = now()
                    refresh()
                }
            }
            val asked = capture?.takeIf { c -> c.wanted.any { it.id == received.offer.uuid } }
            when {
                !received.verified -> {
                    mediaNotes.say("A file arrived damaged and was not saved${list.describe(received.offer.uuid)}")
                    if (asked != null) {
                        // Delivered as far as the glasses know: the next import asks for it by name.
                        list.markDelivered(asked.handle, received.offer.uuid)
                        report(asked.handle, ImportFailure.Kind.DAMAGED)
                    }
                }

                asked != null -> {
                    assembly.take(asked, received.offer.uuid, received.file)
                    list.markDelivered(asked.handle, received.offer.uuid)
                }

                capture != null -> Unit
                // Not in the list: the full still is always HEIC and the video MP4, the thumbnail JPEG.
                ext == "heic" || ext == "mp4" -> {
                    val where = assembly.saveLoose(received.file, video = ext == "mp4")
                    _saved.update { it + 1 }
                    mediaNotes.say(if (ext == "mp4") "Saved a video: $where" else "Saved a photo: $where")
                }

                ext == null -> mediaNotes.say("Skipped a ${received.offer.size.sizeWords()} file nothing asked for")
            }
        } catch (error: Exception) {
            mediaNotes.say("Could not save a file: ${error.message}")
        } finally {
            received.file.delete()
            wifi.arrived(received.offer.uuid)
        }
    }

    private companion object {
        const val STUCK_MILLIS = 90_000L
        const val STUCK_JOIN_MILLIS = 15_000L
        const val PREVIEW_MAX_BYTES = 500_000L
        const val STRAGGLER_MILLIS = 90_000L

        val HEIF_BRANDS = setOf("heic", "heix", "hevc", "mif1", "msf1", "heim", "heis")

        /** jpg, heic or mp4 from the first bytes, or null for anything else (the sensor logs). */
        fun extension(file: File): String? {
            val head = ByteArray(12)
            val n = file.inputStream().use { it.read(head) }
            if (n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) return "jpg"
            if (n >= 12 && String(head, 4, 4, Charsets.US_ASCII) == "ftyp") {
                return if (String(head, 8, 4, Charsets.US_ASCII) in HEIF_BRANDS) "heic" else "mp4"
            }
            return null
        }
    }
}
