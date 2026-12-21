package com.macedonga.visor.data.assistant

import android.util.Base64
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.smartglasses.tar.CreateTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.DeleteTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.QueryTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.Result
import com.macedonga.visor.data.proto.meta.smartglasses.tar.ResultSuccess
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TAR
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARAlertResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARQuery
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARSyncOnDemandRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.UpdateTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.copy
import com.macedonga.visor.data.proto.meta.smartglasses.tar.createTARResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.deleteTARResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.queryTARResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.result
import com.macedonga.visor.data.proto.meta.smartglasses.tar.resultError
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tARSyncOnDemandResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tARSyncRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.updateTARResponse
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/** The phone's timers and alarms service ("tar"), which the glasses open when they are asked for a timer. */
const val SVC_TAR = 53210

/** A TAR the phone keeps, handed back as the glasses sent it: what Visor does not name stays in [tar]. */
private class KeptTar(val tar: TAR) {
    val id: String get() = tar.id
    val type: TAR.Type get() = tar.type
    val title: String get() = tar.title
    val completed: Boolean get() = tar.isCompleted

    /** When it goes off, by the wall clock; null for a paused timer or a weekly alarm. */
    val fireAt: Long? = when {
        tar.hasDate() -> tar.date.triggerTimestampMs
        tar.hasDuration() -> tar.duration.let { d -> if (d.startTimestampMs > 0 && d.stateValue != DURATION_PAUSED) d.startTimestampMs + d.durationMs else null }
        else -> null
    }

    /** A timer's full length. */
    val durationMs: Long? get() = if (tar.hasDuration()) tar.duration.durationMs else null

    /** Goes off again: an alarm set for days of the week. */
    val repeats: Boolean get() = tar.hasDays()

    /** The same TAR under [id]. */
    fun withId(id: String): KeptTar = KeptTar(tar.copy { this.id = id })

    private companion object {
        const val DURATION_PAUSED = 2
    }
}

/** The phone's reminders, which go to the glasses with the timers and are kept elsewhere. */
interface ReminderTars {
    /** Those still to ring at [now]. */
    fun tars(now: Long): List<TAR>

    /** The glasses rang [id] and the wearer let it go. */
    fun dismissed(id: String)

    companion object {
        val NONE = object : ReminderTars {
            override fun tars(now: Long) = emptyList<TAR>()
            override fun dismissed(id: String) = Unit
        }
    }
}

/**
 * The glasses' timers and alarms, kept on the phone as the Meta app keeps them: the glasses send create, update,
 * delete and query requests on svc 53210 and wait a few seconds for each answer; after every change the phone sends
 * them the whole list (TARSyncRequest, type 1100), and they ring each one themselves when its time comes.
 */
class Timers(
    private val file: File,
    private val reminders: () -> ReminderTars = { ReminderTars.NONE }
) : Responder {
    // Everything kept, oldest first.
    @Volatile
    private var kept: List<KeptTar> = load()

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    // The glasses' requests and the phone's own syncs come on different coroutines.
    private val lock = Mutex()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) =
        lock.withLock { answer(message, connection) }

    private suspend fun answer(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_CREATE -> {
                val request = runCatching { CreateTARRequest.parseFrom(message.payload) }.getOrElse { e ->
                    return unreadable(connection, reply, MT_CREATE, ERROR_CREATE, e) { createTARResponse { result = it }.toByteArray() }
                }
                if (request.`object`.isReminder()) return refuse(
                    connection,
                    reply,
                    MT_CREATE,
                    createTARResponse { result = noReminders }.toByteArray()
                )
                val sent = KeptTar(request.`object`)
                val new = if (sent.id.isEmpty()) sent.withId(UUID.randomUUID().toString()) else sent
                keep(kept.filterNot { it.id == new.id } + new)
                connection.send(
                    reply,
                    createTARResponse { result = done; tar = new.tar }.toByteArray(),
                    messageType = MT_CREATE + 1
                )
                note("Glasses created ${words(new)}")
                syncNow(connection)
            }

            MT_UPDATE -> {
                val request = runCatching { UpdateTARRequest.parseFrom(message.payload) }.getOrElse { e ->
                    return unreadable(connection, reply, MT_UPDATE, ERROR_UPDATE, e) { updateTARResponse { result = it }.toByteArray() }
                }
                if (request.`object`.isReminder()) return refuse(
                    connection,
                    reply,
                    MT_UPDATE,
                    updateTARResponse { result = noReminders }.toByteArray()
                )
                val tar = KeptTar(request.`object`)
                val known = kept.any { it.id == tar.id }
                if (known) keep(kept.map { if (it.id == tar.id) tar else it })
                connection.send(
                    reply,
                    updateTARResponse {
                        result = if (known) done else failed(ERROR_UPDATE, "no such id")
                    }.toByteArray(),
                    messageType = MT_UPDATE + 1
                )
                note("Glasses updated ${words(tar)}")
                if (known) syncNow(connection)
            }

            MT_DELETE -> {
                val request = runCatching { DeleteTARRequest.parseFrom(message.payload) }.getOrElse { e ->
                    return unreadable(connection, reply, MT_DELETE, ERROR_DELETE, e) { deleteTARResponse { result = it }.toByteArray() }
                }
                if (request.query.hasType() && request.query.type == TAR.Type.REMINDER) return refuse(
                    connection,
                    reply,
                    MT_DELETE,
                    deleteTARResponse { result = noReminders }.toByteArray()
                )
                val gone = matching(request.query)
                keep(kept - gone.toSet())
                connection.send(
                    reply,
                    deleteTARResponse {
                        result = if (gone.isEmpty()) failed(
                            ERROR_NO_MATCHES,
                            "nothing matches"
                        ) else done
                    }.toByteArray(),
                    messageType = MT_DELETE + 1
                )
                note("Glasses deleted ${gone.size}: ${gone.joinToString { words(it) }}")
                if (gone.isNotEmpty()) syncNow(connection)
            }

            MT_QUERY -> {
                val request = runCatching { QueryTARRequest.parseFrom(message.payload) }.getOrElse { e ->
                    return unreadable(connection, reply, MT_QUERY, ERROR_QUERY, e) { queryTARResponse { result = it }.toByteArray() }
                }
                if (request.query.hasType() && request.query.type == TAR.Type.REMINDER) return refuse(
                    connection,
                    reply,
                    MT_QUERY,
                    queryTARResponse { result = noReminders }.toByteArray()
                )
                val found = matching(request.query)
                connection.send(
                    reply,
                    queryTARResponse {
                        result = done; objects += found.map { it.tar }
                    }.toByteArray(),
                    messageType = MT_QUERY + 1
                )
                note("Glasses asked for timers: ${found.size} found")
            }

            MT_ALERT -> {
                // It rang: a timer or a one-off alarm is done with; a weekly alarm stays. A reminder is the phone's own.
                // Meta's app answers no alert it cannot read either.
                val alert = runCatching { TARAlertResponse.parseFrom(message.payload) }.getOrElse { e ->
                    return note("Glasses sent an alert that could not be read: ${e.message}")
                }
                val id = alert.tarId
                // A timer of the glasses' own is theirs whatever the type says: REMINDER is also type 0, the default.
                if (alert.hasType() && alert.type == TAR.Type.REMINDER && kept.none { it.id == id }) {
                    if (alert.status == TARAlertResponse.Status.DISMISSED) reminders().dismissed(id)
                    return note("Reminder let go on the glasses: $id")
                }
                val over = kept.filter { it.id == id && !it.repeats }
                if (over.isNotEmpty()) {
                    keep(kept - over.toSet())
                    syncNow(connection)
                }
                note("Rang on the glasses: ${over.joinToString { words(it) }.ifEmpty { id }}")
            }

            MT_SYNC_ON_DEMAND -> {
                runCatching { TARSyncOnDemandRequest.parseFrom(message.payload) }.getOrElse { e ->
                    return unreadable(connection, reply, MT_SYNC_ON_DEMAND, ERROR_UNSPECIFIED, e) { tARSyncOnDemandResponse { result = it }.toByteArray() }
                }
                connection.send(
                    reply,
                    tARSyncOnDemandResponse { result = done }.toByteArray(),
                    messageType = MT_SYNC_ON_DEMAND + 1
                )
                syncNow(connection)
            }

            else -> note("message type ${message.info.messageType} not handled")
        }
    }

    /** As Meta's app answers: reminders are made by the assistant's server, not on the glasses. */
    private suspend fun refuse(
        connection: DataXConnection,
        reply: Int,
        type: Int,
        body: ByteArray
    ) {
        connection.send(reply, body, messageType = type + 1)
        note("Glasses asked for a reminder change, which only the phone makes")
    }

    /** As Meta's app answers a request it cannot read: an error with the parser's words. */
    private suspend fun unreadable(
        connection: DataXConnection,
        reply: Int,
        type: Int,
        code: Int,
        e: Throwable,
        body: (Result) -> ByteArray
    ) {
        val why = e.message ?: "Unknown error"
        connection.send(reply, body(failed(code, why)), messageType = type + 1)
        note("Glasses sent a request (type $type) that could not be read: $why")
    }

    // REMINDER is type 0: a TAR that names no type is no reminder.
    private fun TAR.isReminder() = hasType() && type == TAR.Type.REMINDER

    private val noReminders
        get() = failed(
            ERROR_REMINDERS_NOT_ENABLED,
            "Reminders not supported on this code path"
        )

    /** The whole list to the glasses, the phone's reminders with it, without what rang over a minute ago. */
    suspend fun sync(connection: DataXConnection) = lock.withLock { syncNow(connection) }

    private suspend fun syncNow(connection: DataXConnection) {
        val now = System.currentTimeMillis()
        keep(kept.filterNot { t -> t.completed || (t.fireAt != null && !t.repeats && t.fireAt < now - STALE_MS) })
        val body = tARSyncRequest {
            tars += (kept.map { it.tar } + reminders().tars(now)).map { it.fitted() }
            syncSessionId = UUID.randomUUID().toString()
        }.toByteArray()
        connection.sendOnService(SVC_TAR, MT_SYNC_TO_GLASSES, body)
    }

    /** As Meta's app sends a TAR: its id cut to 127 bytes and its title to 255, where a character starts. */
    private fun TAR.fitted(): TAR {
        val shortId = id.cut(MAX_ID_BYTES)
        val shortTitle = title.cut(MAX_TITLE_BYTES)
        if (shortId === id && shortTitle === title) return this
        return copy { id = shortId; title = shortTitle }
    }

    private fun String.cut(max: Int): String {
        val bytes = toByteArray(Charsets.UTF_8)
        if (bytes.size <= max) return this
        var end = max
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    /** What [q] picks out. */
    private fun matching(q: TARQuery): List<KeptTar> {
        if (q.idsCount > 0) return kept.filter { it.id in q.idsList }
        val title = q.title.query.trim().lowercase()
        return kept.filter { t -> (!q.hasType() || t.type == q.type) && (title.isEmpty() || title in t.title.lowercase()) }
    }

    private val done = result { success = ResultSuccess.getDefaultInstance() }

    private fun failed(code: Int, why: String) =
        result { failure = resultError { this.codeValue = code; this.message = why } }

    private fun keep(list: List<KeptTar>) {
        kept = list
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(VisorJson.encodeToString(list.map {
                StoredTar(
                    Base64.encodeToString(
                        it.tar.toByteArray(),
                        Base64.NO_WRAP
                    )
                )
            }))
        }
    }

    private fun load(): List<KeptTar> = runCatching {
        VisorJson.decodeFromString<List<StoredTar>>(file.readText())
            .map { KeptTar(TAR.parseFrom(Base64.decode(it.raw, Base64.NO_WRAP))) }
    }.getOrDefault(emptyList())

    @Serializable
    private class StoredTar(val raw: String)

    private fun words(t: KeptTar): String = listOfNotNull(
        t.type.name.lowercase(),
        t.title.takeIf { it.isNotEmpty() }?.let { "\"$it\"" },
        t.durationMs?.let { "${it / 1000}s" },
    ).joinToString(" ")

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    private companion object {
        const val MT_CREATE = 1
        const val MT_UPDATE = 3
        const val MT_DELETE = 5
        const val MT_QUERY = 7
        const val MT_ALERT = 9
        const val MT_SYNC_ON_DEMAND = 10
        const val MT_SYNC_TO_GLASSES = 1100
        const val ERROR_UNSPECIFIED = 0
        const val ERROR_CREATE = 3
        const val ERROR_UPDATE = 4
        const val ERROR_QUERY = 5
        const val ERROR_NO_MATCHES = 7
        const val ERROR_DELETE = 8
        const val ERROR_REMINDERS_NOT_ENABLED = 10
        // A TAR that rang a minute ago is let go, as in Meta's app.
        const val STALE_MS = 60_000L
        const val MAX_ID_BYTES = 127
        const val MAX_TITLE_BYTES = 255
    }
}
