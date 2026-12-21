@file:OptIn(KitInternal::class)

package com.macedonga.visor.data.kit

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.kitwebapps.KitManufacturerData
import com.macedonga.visor.data.proto.kitwebapps.KitScanFilter
import com.macedonga.visor.data.proto.kitwebapps.kitAdvertisedData
import com.macedonga.visor.data.proto.kitwebapps.kitAdvertisement
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.repository.apps.WebAppGrantRepository
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.domain.util.wholeNumbers
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.JsonRpcSession
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The VDK for the Display's web apps, through the browser's Bluetooth scans (visor-kit's `Visor.connectGlasses`). A
 * scan whose filter holds manufacturer data for company 0xFFFF starting "VDK1" is a message, not a scan: `{v, origin,
 * session, open}` opens a session on that scan's channel, where Visor's answers and events go out as advertisements;
 * `{v, origin, session, rpc}` hands one JSON-RPC message to that session. A frame is "VDK1", a flags byte (1: more
 * follow), a message id (4 bytes, big endian), then the bytes. A session ends with its scan. Only the origins the
 * person allows in Settings > Apps get in, with the scopes chosen there; the Display lets only those scan at all.
 */
@Singleton
class DefaultWebAppGrantRepository @Inject constructor(
    stores: Stores,
    private val bluetooth: DefaultWebAppBluetoothRepository,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : WebAppGrantRepository {
    private val scope = scopes.default("KitWebApps")

    // Each origin's scopes, by their ids.
    private val saved = stores.part(Shelf.SETTINGS, "kit_web_apps", emptyMap<String, Set<String>>())

    override val grants: StateFlow<Map<String, Set<Scope>>> =
        saved.field { all -> all.mapValues { (_, ids) -> ids.mapTo(LinkedHashSet(), ::Scope) } }

    @Volatile
    private var dispatcher: Dispatcher? = null
    private val sessions = ConcurrentHashMap<String, Session>()
    private val sessionOfChannel = ConcurrentHashMap<Int, String>()

    // Messages that came in pieces, by id, until their last piece.
    private val pieces = ConcurrentHashMap<Int, ByteArrayOutputStream>()

    /** Called once, with the kit's dispatcher. */
    fun start(dispatcher: Dispatcher) {
        this.dispatcher = dispatcher
    }

    fun scopesOf(origin: String): Set<Scope> = grants.value[origin].orEmpty()

    override fun setScopes(origin: String, scopes: Set<Scope>) {
        saved.update { all ->
            if (scopes.isEmpty()) all - origin else all + (origin to scopes.mapTo(
                LinkedHashSet()
            ) { it.id })
        }
    }

    /** The frame a scan start carries for Visor, or null for a real scan. */
    fun frameOf(filters: List<ByteArray>): ByteArray? {
        for (filter in filters) {
            val f = runCatching { KitScanFilter.parseFrom(filter) }.getOrNull() ?: continue
            for (entry in f.manufacturerDataList) {
                val data =
                    runCatching { KitManufacturerData.parseFrom(entry) }.getOrNull() ?: continue
                if (data.company != COMPANY) continue
                val prefix = data.filter.prefix.toByteArray()
                if (prefix.size >= HEADER && MAGIC.indices.all { prefix[it] == MAGIC[it] }) return prefix
            }
        }
        return null
    }

    /** A scan that carries [frame]: put the pieces together, then open a session or pass a message on. */
    fun onScan(connection: DataXConnection, channel: Int, requestId: String, frame: ByteArray) {
        val buffer = ByteBuffer.wrap(frame)
        buffer.position(MAGIC.size)
        val more = buffer.get().toInt() and MORE != 0
        val id = buffer.int
        val body = pieces.getOrPut(id) { ByteArrayOutputStream() }
            .apply { write(frame, HEADER, frame.size - HEADER) }
        if (more) return
        pieces.remove(id)
        val message =
            runCatching { VisorJson.decodeFromString<Message>(body.toString(Charsets.UTF_8.name())) }.getOrNull()
                ?: return
        val origin = message.origin
        if (!bluetooth.allowed.value.contains(origin)) {
            log.add("VDK: a web app from $origin is not allowed in Settings > Apps")
            return
        }
        if (message.open) return open(connection, channel, requestId, origin, message.session)
        val rpc = message.rpc ?: return
        val session = sessions[message.session]?.takeIf { it.origin == origin }
            ?: return log.add("VDK: a message for a closed web app session")
        // The kit takes an id of 2, not of 2.0.
        session.rpc.receive(rpc.wholeNumbers().toString())
    }

    /** A page's message: [open] a session, or an [rpc] for it. */
    @Serializable
    private class Message(
        @Serializable(LooseString::class) val origin: String = "",
        @Serializable(LooseString::class) val session: String = "",
        @Serializable(LooseBoolean::class) val open: Boolean = false,
        val rpc: JsonObject? = null,
    )

    /** The scan on [channel] stopped: a session it carried ends. */
    fun onScanEnd(channel: Int) {
        val id = sessionOfChannel.remove(channel) ?: return
        sessions.remove(id)?.end()
    }

    private fun open(
        connection: DataXConnection,
        channel: Int,
        requestId: String,
        origin: String,
        id: String
    ) {
        val dispatcher = dispatcher ?: return log.add("VDK: not started")
        sessions.remove(id)?.end()
        val session =
            Session(origin, connection, DataXConnection.mirror(channel), requestId, dispatcher)
        sessions[id] = session
        sessionOfChannel[channel] = id
        log.add("VDK: the web app $origin connected through the glasses")
    }

    // One page's session: what Visor says goes out in order, as advertisements on the session's scan.
    private inner class Session(
        val origin: String,
        private val mux: DataXConnection,
        private val reply: Int,
        private val requestId: String,
        dispatcher: Dispatcher
    ) {
        private val out = Channel<String>(Channel.UNLIMITED)
        private val messageIds = AtomicInteger(0)
        private val sender = scope.launch {
            for (message in out) {
                val bytes = message.encodeToByteArray()
                val id = messageIds.incrementAndGet()
                var at = 0
                do {
                    val end = minOf(bytes.size, at + CHUNK)
                    val last = end == bytes.size
                    val frame =
                        MAGIC + byteArrayOf(if (last) 0 else MORE.toByte()) + ByteBuffer.allocate(4)
                            .putInt(id).array() + bytes.copyOfRange(at, end)
                    runSuspendCatching {
                        mux.send(
                            reply,
                            advertisement(frame),
                            messageType = ADVERTISEMENT
                        )
                    }
                    at = end
                } while (!last)
            }
        }
        val rpc = JsonRpcSession(
            dispatcher,
            Caller(WEB_UID, origin, network = true),
            send = { out.trySend(it).isSuccess },
            close = { out.close() })

        fun end() {
            rpc.end()
            out.close()
            sender.cancel()
        }

        private fun advertisement(frame: ByteArray): ByteArray =
            kitAdvertisement {
                requestId = this@Session.requestId
                address = ADDRESS
                name = NAME
                rssi = RSSI
                manufacturerData =
                    kitAdvertisedData { company = COMPANY; data = frame.toByteString() }
                timestampMs = System.currentTimeMillis()
                unknown11 = 1
            }.toByteArray()
    }

    companion object {
        /** The uid web apps call with: no Android app stands behind them. */
        const val WEB_UID = -2
        const val COMPANY = 0xFFFF
        private val MAGIC = byteArrayOf(0x56, 0x44, 0x4B, 0x31)
        private const val MORE = 1
        private const val HEADER = 9

        // Under the 16383-byte DataX message, with the advertisement around it.
        private const val CHUNK = 8_000
        private const val ADDRESS = "56:44:4B:00:00:01"
        private const val NAME = "Visor"
        private const val RSSI = -40
        private const val ADVERTISEMENT = 18
    }
}
