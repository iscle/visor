package com.macedonga.visor.data.assistant

import android.content.Context
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.assistant.AudioStreamerSpec
import com.macedonga.visor.data.proto.meta.assistant.VoiceMemoStreamHeader
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.InviteToJoin
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.PauseAndResumeRequest
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceMemoDetailsRequest
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceMemoDetailsResponse
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceMemoHistoryRequest
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceNotesSessionProto
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.pauseAndResumeRequest
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceMemoDetailsResponse
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceMemoHistoryResponse
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceMemoSessionMetadata
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceNotesAck
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.assistant.NoteAsk
import com.macedonga.visor.domain.model.assistant.NotePhase
import com.macedonga.visor.domain.model.assistant.NoteSummary
import com.macedonga.visor.domain.model.assistant.VoiceNote
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.repository.assistant.VoiceNoteRepository
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** What writes a note down as it is spoken: the glasses' Opus in, one line at a time out. */
interface NoteEars {
    fun hear(chunk: ByteArray)

    /** The last words go out, then [onDone]; at once when it never heard. */
    fun finish(onDone: () -> Unit)

    /** Everything stops now, last words or not. */
    fun stop()
}

/** [NoteEars] on the phone's own speech recogniser, which [GlassesMicRecognizer] feeds with the glasses' audio. */
class RecognizerEars(
    context: Context,
    models: SpeechModels,
    locale: Locale,
    onLine: (String) -> Unit,
    onProblem: (String) -> Unit,
    scopes: CoroutineScopes,
) : NoteEars {
    // The caller's finish and the recogniser's end, on their own threads, meet under [lock].
    private val lock = Any()
    private var done: (() -> Unit)? = null
    private var gone = false
    private val ears = GlassesMicRecognizer(
        context,
        models,
        locale,
        onUtterance = { text, _, _ -> onLine(text) },
        onProblem = onProblem,
        onDone = {
            synchronized(lock) {
                gone = true
                done
            }?.invoke()
        },
        scopes = scopes,).also { it.start() }

    // 6100 says its framing: a 4-byte LE length before each packet, or one bare packet.
    override fun hear(chunk: ByteArray) = ears.hearPackets(chunk.opusPackets())

    override fun finish(onDone: () -> Unit) {
        val now = synchronized(lock) {
            done = onDone
            gone || !ears.taking
        }
        if (now) onDone() else ears.finish()
    }

    override fun stop() = ears.stop()
}

/**
 * The glasses' voice notes, svc201, which the glasses open. They say the note's state with InviteToJoin (type 1) and
 * its end with type 2, and send the audio on the assistant's stream channel after a 6103 header, which [DefaultAssistantRepository]
 * hands to [onStream]. The phone writes it down with [ears] and, once it ends, has [summarize] (the wearer's own model)
 * give it a title, a summary and action items. It answers the glasses' history (19) and details (21) from what it kept.
 */
class DefaultVoiceNoteRepository(
    private val connection: DefaultGlassesRepository,
    private val file: File,
    private val ears: (Locale, (String) -> Unit, (String) -> Unit) -> NoteEars,
    private val summarize: suspend (String, Locale) -> NoteSummary,
    /** How long a note waits for its glasses to come back after the link went. */
    private val graceMs: Long = GRACE_MS,
    scopes: CoroutineScopes,
) : Responder, VoiceNoteRepository {
    private val snApp = SnApp()

    private val scope = scopes.serialIo("VoiceNotes")

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events.asSharedFlow()

    // A file that does not read is put aside, never written over.
    private val _notes = MutableStateFlow(load())
    override val notes: StateFlow<List<VoiceNote>> = _notes.asStateFlow()

    private val _ask = MutableStateFlow(NoteAsk.IDLE)
    override val ask: StateFlow<NoteAsk> = _ask.asStateFlow()

    /** The note being recorded, its ears and timers, and the glasses' svc201 channels. */
    private class Recording {
        var current: String? = null
        var hearing: NoteEars? = null

        // The note was begun by its audio header, under this request id, before the glasses named the session.
        var fromHeader: String? = null

        // A note begun by its header, by the id the glasses gave it since: its ears still say the first.
        val renamed = HashMap<String, String>()

        // The link went while it recorded; the glasses' word on it brings it back.
        var dropped: Job? = null

        // The glasses' svc201 channels: those they asked to keep (type 6) first, for a pause.
        val kept = LinkedHashSet<Int>()
        val open = LinkedHashSet<Int>()
        var waiting: Job? = null
    }

    // A lock, not an actor or a Mutex: onStream must answer the assistant's reader at once, without suspending.
    // The stream, svc201, the timers and the screen all reach the note only through it.
    private val recording = Guarded(Recording())

    // Lines heard since the last save: on [scope] only, as every save is.
    private var unsaved = 0

    init {
        // A note the app was killed in the middle of ends there, with what it had.
        val cut =
            _notes.value.filter { it.state == NotePhase.RECORDING || it.state == NotePhase.PAUSED || it.state == NotePhase.SUMMARIZING }
        cut.forEach {
            change(it.id) { n ->
                n.copy(
                    state = NotePhase.FAILED,
                    endedAt = n.endedAt ?: n.startedAt
                )
            }
        }
        if (cut.isNotEmpty()) save()
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged()
                .collect { ready -> link(ready) }
        }
    }

    /** The assistant's stream messages a note takes: its header, and the audio after it while one is recorded. */
    fun onStream(type: Int, payload: ByteArray): Boolean = when (type) {
        // At once, not on the scope: the audio comes right behind it.
        MT_HEADER -> {
            header(payload); true
        }

        MT_AUDIO -> {
            // Heard outside the lock: the ears take their time.
            val (taking, ears) = recording { (current != null) to hearing }
            if (taking) ears?.hear(payload)
            taking
        }
        // The note ends on svc201, not with the stream: the glasses stop it to pause.
        MT_AUDIO_END -> recording { current != null }
        else -> false
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val channel = message.info.channelId
        val reply = DataXConnection.mirror(channel)
        val payload = message.payload
        recording { open += channel }
        when (message.info.messageType) {
            MT_KEEP_CHANNEL -> recording { kept += channel }
            // The glasses check that no other phone records before they start: anything but a no lets them.
            MT_ACK -> if (payload.isEmpty()) connection.send(reply, ack(), messageType = MT_ACK)
            MT_VOICE_START -> {
                connection.send(reply, ack(), messageType = MT_ACK)
                note("The glasses were asked for a note by voice")
            }

            MT_STATE -> {
                val invite = runCatching { InviteToJoin.parseFrom(payload) }.getOrNull() ?: return
                // In order, not launched: audio right after it must find its note, not begin a second one.
                state(invite)
            }

            // VoiceNotesSessionProto {1 session_id, 2 end_reason}. As the Meta app: one without a session is not acked.
            MT_END -> {
                val ended = runCatching { VoiceNotesSessionProto.parseFrom(payload) }.getOrNull()
                val session = ended?.sessionId.orEmpty()
                if (session.isEmpty()) return note("The glasses ended a note without naming it; ignored")
                connection.send(reply, ack(), messageType = MT_ACK)
                note("The glasses ended note $session (reason ${ended?.endReason})")
                scope.launch { endSession(session) }
            }

            MT_HISTORY -> {
                val asked =
                    runCatching { VoiceMemoHistoryRequest.parseFrom(payload) }.getOrNull() ?: return
                connection.send(reply, history(asked), messageType = MT_HISTORY + 1)
            }

            MT_DETAILS -> {
                val asked =
                    runCatching { VoiceMemoDetailsRequest.parseFrom(payload) }.getOrNull() ?: return
                connection.send(reply, details(asked), messageType = MT_DETAILS + 1)
            }

            else -> note("svc201 type ${message.info.messageType}, ${payload.size} bytes")
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        recording {
            kept -= channelId
            open -= channelId
        }
    }

    /** The note [session] the glasses ended: the one recorded, or the one its header began before they named it. */
    private fun endSession(session: String) {
        val ours = recording { current != null && (current == session || current == fromHeader) }
        if (ours) end() else note("Note $session is not the one recorded; nothing ended")
    }

    override fun start() = ask(start = true)

    override fun stop() = ask(start = false)

    /** The app manager's start or stop of app 46, as the Meta app sends it: StartApp on the Display, an intent elsewhere. */
    private fun ask(start: Boolean) {
        if (connection.state.value.link != LinkState.READY) {
            _ask.value = NoteAsk.NOT_CONNECTED
            return
        }
        if (start == recording { current != null }) return
        _ask.value = if (start) NoteAsk.STARTING else NoteAsk.STOPPING
        send(start)
        recording {
            waiting?.cancel()
            waiting = scope.launch {
                delay(ANSWER_MS)
                if (_ask.value == NoteAsk.STARTING || _ask.value == NoteAsk.STOPPING) {
                    // Stopped and silent: what was heard is kept all the same.
                    if (_ask.value == NoteAsk.STOPPING) end()
                    _ask.value = NoteAsk.NO_ANSWER
                }
            }
        }
    }

    /** The start or stop itself, without waiting for its answer. */
    private fun send(start: Boolean) {
        val action =
            if (start) "action.speech_voice_memo.start" else "action.speech_voice_memo.stop"
        val request = snApp.data("action.lst_lc.request_id", UUID.randomUUID().toString())
        val display = (connection.state.value.buildInfo?.build).isDisplayBuild()
        connection.submit {
            when {
                !display -> it.sendOnService(
                    SVC_STATUS,
                    SnApp.MT_SNINTENT,
                    snApp.intent(action, listOf(request))
                )

                start -> it.sendOnService(
                    SVC_STATUS, SnApp.MT_START_APP, snApp.app(
                        APP_VOICE_MEMOS, listOf(
                            snApp.data("action.lst_lc.self_lang", tag(Locale.getDefault())),
                            snApp.data("action.lst_lc.other_lang", tag(Locale.getDefault())),
                            request,
                            snApp.data("action.lst_lc.action", action),
                        )
                    )
                )

                else -> it.sendOnService(
                    SVC_STATUS,
                    SnApp.MT_STOP_APP,
                    snApp.stop(
                        APP_VOICE_MEMOS,
                        listOf(snApp.data("action.lst_lc.action", action), request)
                    )
                )
            }
        }
    }

    override fun pause(paused: Boolean) {
        // The channel the glasses asked to keep, else any they opened, as Meta's app does.
        val channels = recording { kept.ifEmpty { open }.toList() }
        if (channels.isEmpty()) return note("No svc201 channel to pause on")
        val body = pauseAndResumeRequest {
            requestType =
                if (paused) PauseAndResumeRequest.RequestType.PAUSE else PauseAndResumeRequest.RequestType.RESUME
        }.toByteArray()
        connection.submit { mux ->
            for (c in channels) mux.send(
                DataXConnection.mirror(c),
                body,
                messageType = MT_PAUSE
            )
        }
    }

    override fun summarize(id: String) {
        scope.launch { sumUp(id) }
    }

    override fun rename(id: String, title: String) {
        scope.launch {
            change(id) { it.copy(title = title.trim()) }
            save()
        }
    }

    override fun delete(id: String) {
        scope.launch {
            if (id == recording { current }) return@launch
            _notes.update { list -> list.filterNot { it.id == id } }
            save()
        }
    }

    private fun state(invite: InviteToJoin) {
        val id = invite.sessionId.ifEmpty { invite.requestId }.ifEmpty { return }
        val paused = invite.status == InviteToJoin.Status.SESSION_STATUS_PAUSED
        recording {
            // The audio came first, under the request's id: the note takes the session's.
            val was = current
            if (was != null && was != id && invite.requestId.isNotEmpty() && invite.requestId == fromHeader) {
                _notes.update { list -> list.map { if (it.id == was) it.copy(id = id) else it } }
                renamed[was] = id
                current = id
            }
            fromHeader = null
            if (id != current) {
                // One that ended here already: the glasses still think it runs, and are told to stop it.
                if (_notes.value.any { it.id == id }) {
                    note("The glasses report note $id, which has ended; stopping it on them")
                    send(start = false)
                    return
                }
                if (current != null) end()
                begin(id, invite.timestampMs.takeIf { it > 0 } ?: System.currentTimeMillis())
            }
            // Back after the link went: it goes on.
            dropped?.cancel()
            dropped = null
            change(id) { it.copy(state = if (paused) NotePhase.PAUSED else NotePhase.RECORDING) }
        }
        scope.launch { save() }
        _ask.value = NoteAsk.IDLE
    }

    private fun header(payload: ByteArray) {
        val header = runCatching { VoiceMemoStreamHeader.parseFrom(payload) }.getOrNull() ?: return
        val spec = header.audioStreamerSpec
        if (spec.channelCount > 1 || spec.audioEncoding !in OPUS) note("note audio: ${spec.audioEncoding}, ${spec.channelCount} channels at ${spec.audioSampleRate} Hz")
        val language = header.language.replace('_', '-').takeIf { it.isNotBlank() }
        recording {
            // A note the link cut, never back: this is a new one.
            if (current != null && dropped != null) end()
            if (current == null) {
                val id = header.requestId.ifEmpty { UUID.randomUUID().toString() }
                begin(id, System.currentTimeMillis())
                fromHeader = id
            }
            val id = current ?: return
            if (language != null) change(id) { it.copy(language = language) }
            if (hearing == null) {
                val locale = Locale.forLanguageTag(
                    language ?: _notes.value.firstOrNull { it.id == id }?.language?.ifBlank { null }
                    ?: Locale.getDefault().toLanguageTag())
                hearing = ears(locale, { heard(id, it) }) { note("note: $it") }
            }
        }
        _ask.value = NoteAsk.IDLE
    }

    private fun Recording.begin(id: String, at: Long) {
        current = id
        hearing = null
        _notes.update { listOf(VoiceNote(id, at)) + it }
        scope.launch { save() }
        note("Note $id started")
    }

    // By id: the last words come after the note has ended.
    private fun heard(id: String, line: String) {
        if (line.isBlank()) return
        scope.launch {
            // Found and written under the lock, so a rename cannot come between the two.
            val stillRecorded = recording {
                val note = renamed[id] ?: id
                change(note) { it.copy(transcript = if (it.transcript.isEmpty()) line.trim() else it.transcript + "\n" + line.trim()) }
                current == note
            }
            // A long note is not written to disk on every line.
            if (++unsaved >= SAVE_EVERY || !stillRecorded) save()
        }
    }

    /** The note ends now; its last words and the summary follow on their own. */
    private fun end() {
        val (id, ears) = recording {
            val id = current ?: return
            val ears = hearing
            current = null
            hearing = null
            fromHeader = null
            dropped?.cancel()
            dropped = null
            id to ears
        }
        _ask.value = NoteAsk.IDLE
        change(id) { it.copy(endedAt = System.currentTimeMillis(), state = NotePhase.SUMMARIZING) }
        note("Note $id ended")
        scope.launch {
            if (ears != null) {
                val done = CompletableDeferred<Unit>()
                ears.finish { done.complete(Unit) }
                if (withTimeoutOrNull(LAST_WORDS_MS) { done.await() } == null) ears.stop()
            }
            sumUp(id)
        }
    }

    // The link went with a note open: the glasses get a while to come back and say it goes on.
    private fun link(ready: Boolean) {
        if (ready) {
            if (_ask.value == NoteAsk.NOT_CONNECTED) _ask.value = NoteAsk.IDLE
            return
        }
        recording {
            kept.clear()
            open.clear()
            if (current == null || dropped != null) return
            dropped = scope.launch {
                delay(graceMs)
                note("The glasses did not come back to the note; it ends here")
                end()
            }
        }
    }

    private suspend fun sumUp(id: String) {
        val note = _notes.value.firstOrNull { it.id == id } ?: return
        if (note.transcript.isBlank()) {
            change(id) { it.copy(state = NotePhase.DONE, problem = null) }
            return save()
        }
        change(id) { it.copy(state = NotePhase.SUMMARIZING, problem = null) }
        val locale =
            note.language.ifBlank { null }?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        val made = runSuspendCatching { summarize(note.transcript, locale) }
        made.onSuccess { s ->
            change(id) {
                it.copy(
                    title = it.title.ifBlank { s.title },
                    summary = s.summary,
                    actions = s.actions,
                    state = NotePhase.DONE
                )
            }
        }
            .onFailure { e ->
                change(id) {
                    it.copy(
                        state = NotePhase.FAILED,
                        problem = e.message
                    )
                }
            }
        save()
    }

    private fun change(id: String, edit: (VoiceNote) -> VoiceNote) {
        _notes.update { list -> list.map { if (it.id == id) edit(it) else it } }
    }

    /** The glasses' list of notes, ten at a time, the cursor as Meta's app writes it. */
    private fun history(asked: VoiceMemoHistoryRequest): ByteArray {
        val recorded = recording { current }
        val done = _notes.value.filter { it.id != recorded }
        val from = runCatching {
            VisorJson.decodeFromString<Cursor>(
                String(
                    Base64.getDecoder().decode(asked.cursor)
                )
            ).offset
        }.getOrDefault(0).coerceAtLeast(0)
        val count = asked.limit.takeIf { it > 0 } ?: 10
        val page = done.drop(from).take(count)
        val more = from + page.size < done.size
        return voiceMemoHistoryResponse {
            requestId = asked.requestId
            sessions += page.map { n ->
                voiceMemoSessionMetadata {
                    sessionId = n.id; timestampMs = n.startedAt; title = n.title; summarySnippet =
                    n.summary.take(100)
                }
            }
            hasMore = more
            if (more) nextCursor = Base64.getEncoder()
                .encodeToString(VisorJson.encodeToString(Cursor(from + page.size)).toByteArray())
        }.toByteArray()
    }

    private fun details(asked: VoiceMemoDetailsRequest): ByteArray {
        val n = _notes.value.firstOrNull { it.id == asked.sessionId }
        return voiceMemoDetailsResponse {
            requestId = asked.requestId
            sessionId = asked.sessionId
            if (n != null) {
                timestampMs = n.startedAt
                title = n.title
                summary = n.summary
                actionItems = n.actions.joinToString("\n")
                summarizationStatus =
                    if (n.summary.isNotBlank()) VoiceMemoDetailsResponse.SummarizationStatus.SUMMARIZATION_STATUS_COMPLETE
                    else VoiceMemoDetailsResponse.SummarizationStatus.SUMMARIZATION_STATUS_PENDING
            }
        }.toByteArray()
    }

    private fun ack() = voiceNotesAck { requestId = ""; isSuccess = true }.toByteArray()

    // Whole or not at all: a write cut by the app's end leaves the last good file. On [scope], or before it runs.
    private fun save() {
        unsaved = 0
        runCatching {
            file.parentFile?.mkdirs()
            val next = File(file.path + ".new")
            next.writeText(VisorJson.encodeToString(_notes.value))
            if (!next.renameTo(file)) error("could not replace ${file.name}")
        }.onFailure { note("Could not save the notes: ${it.message}") }
    }

    private fun load(): List<VoiceNote> {
        if (!file.exists()) return emptyList()
        return runCatching { VisorJson.decodeFromString<List<VoiceNote>>(file.readText()) }.getOrElse {
            // Kept aside, not lost: the next save would write over it.
            file.renameTo(File(file.path + ".bad"))
            note("The notes file did not read and was put aside: ${it.message}")
            emptyList()
        }
    }

    private fun note(text: String) {
        _events.tryEmit(text)
    }

    @Serializable
    private class Cursor(val offset: Int)

    companion object {
        const val SVC = 201
        const val MT_STATE = 1
        const val MT_END = 2
        const val MT_PAUSE = 3
        const val MT_VOICE_START = 4
        const val MT_ACK = 5
        const val MT_KEEP_CHANNEL = 6
        const val MT_HISTORY = 19
        const val MT_DETAILS = 21

        // On the assistant's stream channel.
        const val MT_HEADER = 6103
        const val MT_AUDIO = 6100
        const val MT_AUDIO_END = 6101
        private const val APP_VOICE_MEMOS = CompanionDeviceAppID.VOICE_MEMOS_VALUE
        private val OPUS =
            setOf(AudioStreamerSpec.AudioEncoding.OPUS, AudioStreamerSpec.AudioEncoding.OPUS_4B_LE)

        // Meta's app waits 10 s for the glasses.
        private const val ANSWER_MS = 10_000L
        private const val LAST_WORDS_MS = 5_000L

        // As long as a Bluetooth link's own reconnect ladder takes.
        private const val GRACE_MS = 60_000L
        private const val SAVE_EVERY = 10

        private fun tag(l: Locale) = l.toLanguageTag().replace('-', '_')
    }
}

/** [state], reached only under one lock; re-entrant, as a monitor is. */
private class Guarded<T>(private val state: T) {
    inline operator fun <R> invoke(block: T.() -> R): R = synchronized(this) { state.block() }
}
