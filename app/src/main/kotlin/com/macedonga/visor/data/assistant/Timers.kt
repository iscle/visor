package com.macedonga.visor.data.assistant

import android.util.Base64
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.smartglasses.tar.CreateTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.DeleteTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.QueryTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.ResultSuccess
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TAR
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARAlertResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARQuery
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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable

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

/**
 * The glasses' timers and alarms, kept on the phone as the Meta app keeps them: the glasses send create, update,
 * delete and query requests on svc 53210 and wait a few seconds for each answer; after every change the phone sends
 * them the whole list (TARSyncRequest, type 1100), and they ring each one themselves when its time comes.
 */
class Timers(private val file: File) : Responder {
    // Everything kept, oldest first.
    @Volatile
    private var kept: List<KeptTar> = load()

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_CREATE -> {
                val request = runCatching { CreateTARRequest.parseFrom(message.payload) }.getOrNull() ?: return
                val sent = KeptTar(request.`object`)
                val new = if (sent.id.isEmpty()) sent.withId(UUID.randomUUID().toString()) else sent
                keep(kept.filterNot { it.id == new.id } + new)
                connection.send(reply, createTARResponse { result = done; tar = new.tar }.toByteArray(), messageType = MT_CREATE + 1)
                note("Glasses created ${words(new)}")
                sync(connection)
            }
            MT_UPDATE -> {
                val request = runCatching { UpdateTARRequest.parseFrom(message.payload) }.getOrNull() ?: return
                val tar = KeptTar(request.`object`)
                val known = kept.any { it.id == tar.id }
                if (known) keep(kept.map { if (it.id == tar.id) tar else it })
                connection.send(reply, updateTARResponse { result = if (known) done else failed(ERROR_UPDATE, "no such id") }.toByteArray(), messageType = MT_UPDATE + 1)
                note("Glasses updated ${words(tar)}")
                if (known) sync(connection)
            }
            MT_DELETE -> {
                val request = runCatching { DeleteTARRequest.parseFrom(message.payload) }.getOrNull() ?: return
                val gone = matching(request.query)
                keep(kept - gone.toSet())
                connection.send(reply, deleteTARResponse { result = if (gone.isEmpty()) failed(ERROR_NO_MATCHES, "nothing matches") else done }.toByteArray(), messageType = MT_DELETE + 1)
                note("Glasses deleted ${gone.size}: ${gone.joinToString { words(it) }}")
                if (gone.isNotEmpty()) sync(connection)
            }
            MT_QUERY -> {
                val request = runCatching { QueryTARRequest.parseFrom(message.payload) }.getOrNull() ?: return
                val found = matching(request.query)
                connection.send(reply, queryTARResponse { result = done; objects += found.map { it.tar } }.toByteArray(), messageType = MT_QUERY + 1)
                note("Glasses asked for timers: ${found.size} found")
            }
            MT_ALERT -> {
                // It rang: a timer or a one-off alarm is done with; a weekly alarm stays.
                val id = (runCatching { TARAlertResponse.parseFrom(message.payload) }.getOrNull() ?: return).tarId
                val over = kept.filter { it.id == id && !it.repeats }
                if (over.isNotEmpty()) {
                    keep(kept - over.toSet())
                    sync(connection)
                }
                note("Rang on the glasses: ${over.joinToString { words(it) }.ifEmpty { id }}")
            }
            MT_SYNC_ON_DEMAND -> {
                connection.send(reply, tARSyncOnDemandResponse { result = done }.toByteArray(), messageType = MT_SYNC_ON_DEMAND + 1)
                sync(connection)
            }
            else -> note("message type ${message.info.messageType} not handled")
        }
    }

    /** The whole list to the glasses, without what has long rung. */
    private suspend fun sync(connection: DataXConnection) {
        val now = System.currentTimeMillis()
        keep(kept.filterNot { t -> t.completed || (t.fireAt != null && !t.repeats && t.fireAt < now - STALE_MS) })
        val body = tARSyncRequest {
            tars += kept.map { it.tar }
            syncSessionId = UUID.randomUUID().toString()
        }.toByteArray()
        connection.sendOnService(SVC_TAR, MT_SYNC_TO_GLASSES, body)
    }

    /** What [q] picks out. */
    private fun matching(q: TARQuery): List<KeptTar> {
        if (q.idsCount > 0) return kept.filter { it.id in q.idsList }
        val title = q.title.query.trim().lowercase()
        return kept.filter { t -> (!q.hasType() || t.type == q.type) && (title.isEmpty() || title in t.title.lowercase()) }
    }

    private val done = result { success = ResultSuccess.getDefaultInstance() }

    private fun failed(code: Int, why: String) = result { failure = resultError { this.codeValue = code; this.message = why } }

    private fun keep(list: List<KeptTar>) {
        kept = list
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(VisorJson.encodeToString(list.map { StoredTar(Base64.encodeToString(it.tar.toByteArray(), Base64.NO_WRAP)) }))
        }
    }

    private fun load(): List<KeptTar> = runCatching {
        VisorJson.decodeFromString<List<StoredTar>>(file.readText()).map { KeptTar(TAR.parseFrom(Base64.decode(it.raw, Base64.NO_WRAP))) }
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
        const val ERROR_UPDATE = 4
        const val ERROR_NO_MATCHES = 7
        const val STALE_MS = 60 * 60_000L
    }
}
