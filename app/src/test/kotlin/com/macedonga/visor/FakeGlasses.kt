package com.macedonga.visor

import com.macedonga.visor.data.assistant.SVC_ASSISTANT
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.MT_PEER_DEVICE_INFO
import com.macedonga.visor.data.glasses.connection.MT_PEER_GET_INFO
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.data.glasses.connection.SessionHost
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.protocol.HeaderFlags
import com.macedonga.visor.data.glasses.protocol.MessageInfo
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.protocol.SVC_OTA
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.SecureLink
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.session.SessionEvent
import com.macedonga.visor.data.glasses.settings.SVC_RLDRIVE
import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.live.LiveStream
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.util.Wire
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

private class Pipe(private val out: Channel<ByteArray>, private val into: Channel<ByteArray>) : Transport {
    override suspend fun connect() = Unit
    override suspend fun send(frame: ByteArray) = out.send(frame)
    override suspend fun receive(): ByteArray = into.receive()
    override fun close() = Unit
}

/** A real encrypted link in memory: what the app sends on [phone] comes out of [glasses]. */
class Loop private constructor(val phone: DataXConnection, val glasses: DataXConnection) {
    companion object {
        suspend fun open(): Loop = coroutineScope {
            val a = Channel<ByteArray>(Channel.UNLIMITED)
            val b = Channel<ByteArray>(Channel.UNLIMITED)
            val phone = SecureLink(Pipe(a, b))
            val glasses = SecureLink(Pipe(b, a))
            listOf(async { phone.open() }, async { glasses.open() }).forEach { it.await() }
            Loop(DataXConnection(phone, ChannelRegistry()), DataXConnection(glasses, ChannelRegistry()))
        }
    }
}

fun message(channel: Int, type: Int, payload: ByteArray) =
    DataXMessage(MessageInfo(HeaderFlags(setType = true), length = payload.size, channelId = channel, messageType = type), payload)

/**
 * Glasses for [reach]'s own classes to connect to: the app's connection, settings, configuration and transfers run as
 * they are, over a session that ends here instead of on a radio. Without a settings store (svc33 refused), so a
 * setting written is taken as it is.
 */
class FakeGlasses(private val reach: StoreReach, private val build: String = GEN2) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** MobileConfig as the glasses hold it, by name: a Boolean or a String. Names in [ignored] stay as they were. */
    val params = LinkedHashMap<String, Any>()
    @Volatile var ignored: Set<String> = emptySet()
    @Volatile var boot = "boot-1"

    // Whether the phone's calls reach the glasses: 3 no, 1 yes, as after a new bond.
    private var calls = 3L

    /** Each language the glasses' assistant is asked to run in, once it has registered. */
    @Volatile var locale: String? = null

    init {
        val hosts = SessionHostFactory { target, _ -> Host(target) }
        for ((type, owner) in listOf(GlassesConnection::class.java to reach.connection(), LiveStream::class.java to reach.live())) {
            type.getDeclaredField("hosts").apply { isAccessible = true }.set(owner, hosts)
        }
    }

    /** Connects [serial], which is the app's pair from then on, and waits until its settings can be written. */
    fun connect(serial: String, address: String = address(serial)) {
        runBlocking { reach.connection().stop() }
        reach.connection().start(scope, GlassesTarget(GlassesLink.Bluetooth(address), serial))
        reach.connection().state.await { it.target?.serial == serial && it.link == LinkState.READY && it.info != null }
        reach.settings().state.await { it.pair == serial && it.unserved }
    }

    /** The glasses' own bug report, of which the app reads the configuration. */
    private fun report(): File {
        val names = params.keys.toList()
        val map = java.nio.ByteBuffer.allocate(62 + 8 * names.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (kind in 0..3) map.putShort(4 + 2 * (3 + kind), (names.size + 1).toShort())
        "0123456789abcdef0123456789abcdef".toByteArray().copyInto(map.array(), 30)
        names.forEachIndexed { i, name ->
            val type = if (params[name] is Boolean) 1L else 3L
            map.putLong(62 + 8 * i, ((i + 1L) shl 44) or (1L shl 32) or (i.toLong() shl 16) or (type shl 11))
        }
        val zip = File.createTempFile("report", ".zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            fun put(path: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(path)); z.write(bytes); z.closeEntry() }
            put("mobileconfig/params_map_v4_u0.txt", map.array())
            put("mobileconfig/params_names_v4_u0.txt", JSONArray(names.mapIndexed { i, n -> "${i + 1}:${n.substringBefore('.')}:1:${n.substringAfter('.')}" }).toString().toByteArray())
            put("mobileconfig/current_mc_values.json", JSONArray(params.map { (k, v) -> JSONObject().put(k, v).put("value_source", 0) }).toString().toByteArray())
            put("settingsservice/boot_session_id", boot.toByteArray())
        }
        return zip
    }

    private inner class Host(private val target: GlassesTarget) : SessionHost {
        private val out = Channel<SessionEvent>(Channel.UNLIMITED)
        private val loop = CompletableDeferred<Loop>()
        private var job: Job? = null
        private lateinit var running: CoroutineScope
        private val services = HashMap<Int, Int>()
        private var otaChannel = 0

        override val events = out.receiveAsFlow()
        override val trustComplete = true
        override val credentialReceived = true
        override val handshake: String? = null

        override fun start(scope: CoroutineScope) {
            running = CoroutineScope(scope.coroutineContext + Dispatchers.Default + Job(scope.coroutineContext[Job]))
            job = running.coroutineContext[Job]
            running.launch {
                out.send(LinkStateChanged(LinkState.CONNECTING))
                val l = Loop.open()
                loop.complete(l)
                out.send(LinkStateChanged(LinkState.READY))
                while (true) l.glasses.receive().let { heard(l, it) }
            }
        }

        override suspend fun stop() { job?.cancel() }

        override fun submit(work: suspend (DataXConnection) -> Unit) {
            running.launch(start = CoroutineStart.UNDISPATCHED) { work(loop.await().phone) }
        }

        private suspend fun heard(l: Loop, m: DataXMessage) {
            if (m.info.serviceId != 0) services[m.info.channelId] = m.info.serviceId
            val service = services[m.info.channelId] ?: return
            val back = DataXConnection.mirror(m.info.channelId)
            fun say(type: Int, payload: ByteArray = ByteArray(0)) = out.trySend(ServiceData(service, type, payload))
            when (service) {
                SVC_PEER_BUILD_INFO -> if (m.info.messageType == MT_PEER_GET_INFO) {
                    // Real glasses take seconds to get here; by then the app has turned to the new pair.
                    reach.settings().state.first { it.pair == target.serial }
                    say(MT_PEER_DEVICE_INFO, Wire.fieldString(1, build) + Wire.fieldString(2, target.serial) + Wire.fieldString(6, CLASSIC))
                }
                // Said until taken: right after a restart the app's settings may not be listening yet.
                SVC_RLDRIVE -> while (!reach.settings().state.value.unserved) {
                    out.send(DataXError(service, back, NOT_SERVED))
                    delay(5)
                }
                SVC_BUG_REPORTER -> running.launch { checkNotNull(reach.media().bugReportReader)(report()) }
                SVC_ATC -> if (m.info.messageType == 0x1010) {
                    say(0x1011, Wire.fieldVarint(1, 1) + Wire.fieldBytes(2, Wire.fieldString(3, "192.168.49.2")) + Wire.fieldVarint(3, 20203))
                }
                SVC_ASSISTANT -> {
                    if (m.info.messageType == MT_INIT_MESSAGE) locale?.let { reach.answering().respond(message(back, MT_LOCALE, it.toByteArray()), l.phone) }
                }
                // The install: the app starts, asks for the file, and is done once it has it.
                SVC_OTA -> when (m.info.messageType) {
                    2000 -> say(2001, Wire.fieldVarint(1, 1))
                    1 -> { otaChannel = back; say(4) }
                    8 -> say(9)
                }
                NEXUS -> when (m.info.messageType) {
                    ENTER_PAIRING -> { calls = 1; out.send(DataXError(service, back, 0)) }
                    CHECK_CALLS -> say(CHECK_CALLS + 1, Wire.fieldVarint(1, calls))
                }
                SVC_AIRSHIP -> airship(l, back, m)
            }
        }

        private var name = ""

        private suspend fun airship(l: Loop, back: Int, m: DataXMessage) {
            suspend fun answer(type: Int) = reach.airship().respond(message(back, type, ByteArray(0)), l.phone)
            when (m.info.messageType) {
                1 -> { name = Wire.parse(m.payload).bytes(3).decodeToString(); answer(2) }
                6 -> {
                    if (name == "mobileconfig") for ((k, v) in wanted) if (k in params && k !in ignored) params[k] = v
                    answer(7)
                    if (name == "ota") out.send(ServiceData(SVC_OTA, 7, ByteArray(0)))
                }
            }
        }
    }

    /** What the next table sets, told here because the glasses' flatbuffer is not worth reading back. */
    @Volatile var wanted: Map<String, Any> = emptyMap()

    companion object {
        const val GEN2 = "Meta/greathammerhead/greathammerhead:14/UP1A/123456:user/release-keys"
        const val DISPLAY = "Meta/greatwhite/greatwhite:14/UP1A/123456:user/release-keys"
        const val CLASSIC = "AA:BB:CC:00:00:99"
        private const val NOT_SERVED = 0xC001
        private const val SVC_BUG_REPORTER = 7006
        private const val MT_INIT_MESSAGE = 1000
        private const val MT_LOCALE = 1026
        private const val NEXUS = 78
        private const val ENTER_PAIRING = 4128
        private const val CHECK_CALLS = 8192

        fun address(serial: String) = "AA:BB:CC:00:00:%02X".format(serial.hashCode() and 0x3F)
        fun bundle(serial: String) = IdentityBundle("key".toByteArray(), address(serial), serial, "2026-01-01", "change-owner", "verified")
    }
}
