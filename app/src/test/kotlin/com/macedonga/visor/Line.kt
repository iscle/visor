package com.macedonga.visor

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.MT_PEER_DEVICE_INFO
import com.macedonga.visor.data.glasses.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.data.glasses.connection.SessionHost
import com.macedonga.visor.data.glasses.protocol.HeaderFlags
import com.macedonga.visor.data.glasses.protocol.MessageInfo
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.session.SessionEvent
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow

/** A message from the glasses, as a responder is handed it. */
fun message(channel: Int, service: Int, type: Int, payload: ByteArray = ByteArray(0), closed: Boolean = false) =
    DataXMessage(MessageInfo(HeaderFlags(setType = true, isClosed = closed), payload.size, channel, service, type), payload)

/** A mux over pretend glasses: what a service sends on [mux] comes out of [next] as the glasses read it. */
class Line(val glasses: PretendGlasses, val mux: DataXConnection) {
    /** Hand [responder] a message on a channel the glasses opened. */
    suspend fun ask(responder: Responder, service: Int, type: Int, payload: ByteArray = ByteArray(0), channel: Int = 0x8001) =
        responder.respond(message(channel, service, type, payload), mux)

    suspend fun next(): Dx = glasses.hearMessage()

    /** The next message on [channel], past those of other services. */
    suspend fun nextOn(channel: Int): Dx { while (true) next().let { if (it.channel == channel) return it } }

    /** The next message that opens [service] or goes on with it on the channel it was opened on. */
    suspend fun nextFor(service: Int): Dx { while (true) next().let { m -> m.service?.let { services[m.channel] = it }; if (services[m.channel] == service) return m } }
    private val services = HashMap<Int, Int>()

    /** The next message, header and all, against recorded.txt; [random] names fields that change each run and what they must be. */
    suspend fun pinNext(name: String, vararg random: Pair<String, (ByteArray) -> Boolean>): Dx = next().also { it.pinned(name, *random) }
}

fun Dx.pinned(name: String, vararg random: Pair<String, (ByteArray) -> Boolean>) {
    val same = random.fold(payload) { out, (path, check) -> still(out, path, check) }
    pin(name, Dx(channel, same, service, type, error, outOfBand).encode())
}

fun lineTest(body: suspend CoroutineScope.(Line) -> Unit) = linkTest {
    val glasses = PretendGlasses()
    body(Line(glasses, DataXConnection(linkTo(glasses), ChannelRegistry())))
}

/** A session over [line] for DefaultGlassesRepository: [say] is what the glasses tell it. */
class PretendSession(private val line: Line) : SessionHost {
    private val heard = Channel<SessionEvent>(Channel.UNLIMITED)
    private val work = Channel<suspend (DataXConnection) -> Unit>(Channel.UNLIMITED)
    override val events = heard.receiveAsFlow()
    override val trustComplete = true
    override val credentialReceived = true
    override val handshake: String? = null
    private var worker: Job? = null
    override fun start(scope: CoroutineScope) { worker = scope.launch { for (w in work) w(line.mux) } }
    // As a real one: stopped, it sends nothing more and holds up no scope.
    override suspend fun stop() { worker?.cancel() }
    override fun submit(work: suspend (DataXConnection) -> Unit) { this.work.trySend(work) }
    fun say(event: SessionEvent) { heard.trySend(event) }
    fun say(service: Int, type: Int, payload: ByteArray) = say(ServiceData(service, type, payload))
}

const val DISPLAY_BUILD = "Meta/greatwhite/greatwhite:14/UQ1A/1.0:user/release-keys"
const val OTHER_BUILD = "Meta/zebra/zebra:14/UQ1A/1.0:user/release-keys"
const val PAIR_UUID = "11112222-3333-4444-8555-666677778888"

/** A connection that is up with the glasses of [build]; its three opening messages are still to be read when [hello]. */
suspend fun CoroutineScope.connected(line: Line, build: String = DISPLAY_BUILD, hello: Boolean = false): Pair<DefaultGlassesRepository, PretendSession> {
    FakeKeystore.install()
    val session = PretendSession(line)
    val connection = DefaultGlassesRepository(DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO), { _, _ -> session }, ioDispatcher = Dispatchers.IO)
    connection.start(this, GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:FF"), "S1"))
    connection.state.first { it.target != null }
    session.say(SVC_PEER_BUILD_INFO, MT_PEER_DEVICE_INFO, Pb.text(1, build) + Pb.text(2, "S1") + Pb.text(4, PAIR_UUID))
    session.say(LinkStateChanged(LinkState.READY))
    connection.state.first { it.link == LinkState.READY && it.buildInfo != null }
    if (!hello) repeat(3) { line.next() }
    return connection to session
}
