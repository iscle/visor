package com.macedonga.visor.data.glasses.connection

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.toBytes
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.oculus.atc.WifiAwareNetworkInfo
import com.macedonga.visor.data.proto.oculus.atc.WifiAwarePairingStatusEvent
import com.macedonga.visor.data.proto.oculus.atc.WifiAwarePinResponse
import com.macedonga.visor.data.proto.oculus.atc.publishWifiAwareNetwork
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.util.runSuspendCatching
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.net.SocketFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// svc10's Wi-Fi Aware messages, numbered as the Meta app's ATC enum has them. Only its iOS app sends them.
const val MT_PUBLISH_WIFI_AWARE = 0x102A
const val MT_WIFI_AWARE_INFO = 0x102B
const val MT_DESTROY_WIFI_AWARE = 0x102C
const val MT_DESTROY_WIFI_AWARE_RESULT = 0x102D
const val MT_WIFI_AWARE_REQUEST_PIN = 0x102E
const val MT_WIFI_AWARE_PIN = 0x102F
const val MT_WIFI_AWARE_PAIRING_STATUS = 0x1036

/** DestroyWifiAwareNetwork, empty: the glasses stop publishing and drop the data path. */
suspend fun DataXConnection.destroyAware() {
    runSuspendCatching { sendOnService(SVC_ATC, MT_DESTROY_WIFI_AWARE, ByteArray(0)) }
}

/** [destroyAware] over Bluetooth once it is back from a pause; nothing if it is not back within [waitMs]. */
suspend fun DefaultGlassesRepository.destroyAwareOnceBack(waitMs: Long = 30_000) {
    withTimeoutOrNull(waitMs) { state.first { it.link == LinkState.READY } } ?: return
    submit { it.destroyAware() }
}

/**
 * What the glasses are asked to publish. They take the service name, port and protocol as they come; the three
 * names must not be empty and the port must be 1024 to 65535, or they refuse it.
 */
data class AwarePlan(
    val serviceName: String,
    val port: Int,
    val pairingName: String,
    val modelName: String,
    val vendorName: String,
    val protocol: Int = PROTOCOL_TCP,
) {
    companion object {
        /** Ours: the glasses publish whatever name they are given. */
        const val SERVICE_NAME = "_visor._tcp"
        // Where the glasses' DataX listens on every network they are on.
        const val PORT = 20203
        const val PROTOCOL_TCP = 6
    }
}

/** Where the glasses are on the data path: a scoped IPv6 address, and the network's own sockets. */
data class AwarePath(val host: String, val port: Int, val sockets: SocketFactory?)

/** Why Wi-Fi Aware did not come up; the caller falls back to Wi-Fi Direct. */
sealed interface AwareFailure {
    val words: String

    data class Unsupported(val why: String) : AwareFailure {
        override val words get() = "not on this phone ($why)"
    }

    /** The glasses said no at [step], with their [status]. */
    data class Refused(val step: String, val status: Int, val reason: String = "") : AwareFailure {
        override val words get() = "the glasses refused the $step (status $status${if (reason.isNotEmpty()) ", $reason" else ""})"
    }

    data class NoAnswer(val step: String) : AwareFailure {
        override val words get() = "the glasses did not answer the $step"
    }

    data object NoRadio : AwareFailure {
        override val words get() = "the phone's Wi-Fi Aware would not start"
    }

    data object NoPeer : AwareFailure {
        override val words get() = "the phone did not find the glasses' service"
    }

    data object PairingFailed : AwareFailure {
        override val words get() = "pairing with the PIN failed"
    }

    data object NoNetwork : AwareFailure {
        override val words get() = "the data path did not come up"
    }
}

sealed interface AwareResult {
    /** Up: a session can open to [path]. [release] lets go of the phone's side; the glasses are told apart. */
    class Up(val path: AwarePath, val release: () -> Unit) : AwareResult

    class Failed(val failure: AwareFailure) : AwareResult
}

/** The phone's side of Wi-Fi Aware, one run at a time. The Android one is AndroidAwareRadio. */
interface AwareRadio {
    /** Null when this phone can pair over Wi-Fi Aware now, else why not. */
    fun unsupported(): String?

    suspend fun attach(): Boolean

    /** Subscribes to [serviceName] until one peer publishes it: its service-specific info, null if the subscribe failed. */
    suspend fun discover(serviceName: String): ByteArray?

    /** Bootstraps with the [pin] typed, as a keypad, then sets up PASN pairing with it. */
    suspend fun pair(pin: String): Boolean

    /** The data path to the peer, secured with [passphrase] when there is one. */
    suspend fun connect(plan: AwarePlan, passphrase: String?): AwarePath?

    /** Lets go of everything; again does nothing. */
    fun close()
}

/** How long each step may take. */
data class AwareTimeouts(
    val pinMs: Long = 10_000,
    val publishMs: Long = 15_000,
    val discoverMs: Long = 20_000,
    val pairMs: Long = 25_000,
    val networkMs: Long = 25_000,
)

/**
 * The Wi-Fi Aware link as the glasses' firmware reads it: they publish, the phone subscribes. The PIN comes first,
 * since asking for it makes a new secret, then the publish; the phone finds the service, pairs with PASN using the
 * PIN and asks for the data path. Any failure after the publish tells the glasses to stop, and the radio is let go.
 */
class AwareHandshake(
    private val connection: DefaultGlassesRepository,
    private val radio: AwareRadio,
    private val note: (String) -> Unit,
    private val timeouts: AwareTimeouts = AwareTimeouts(),
) {
    suspend fun run(plan: AwarePlan): AwareResult = coroutineScope {
        radio.unsupported()?.let { why ->
            note("Wi-Fi Aware: not on this phone ($why)")
            return@coroutineScope AwareResult.Failed(AwareFailure.Unsupported(why))
        }
        val answers = AtcAnswers(this, connection, note)
        var published = false
        var result: AwareResult? = null
        try {
            result = steps(plan, answers) { published = true }
            result
        } finally {
            answers.close()
            if (result !is AwareResult.Up) withContext(NonCancellable) {
                if (published) {
                    note("Wi-Fi Aware: telling the glasses to stop publishing")
                    connection.submit { it.destroyAware() }
                }
                radio.close()
            }
        }
    }

    private suspend fun steps(plan: AwarePlan, answers: AtcAnswers, publishing: () -> Unit): AwareResult {
        fun failed(failure: AwareFailure) = AwareResult.Failed(failure).also { note("Wi-Fi Aware: ${failure.words}") }
        note("Wi-Fi Aware: starting the phone's radio")
        if (!radio.attach()) return failed(AwareFailure.NoRadio)

        note("Wi-Fi Aware: asking the glasses for a PIN")
        answers.send(MT_WIFI_AWARE_REQUEST_PIN, ByteArray(0))
        val pinAnswer = answers.await(MT_WIFI_AWARE_PIN, timeouts.pinMs) ?: return failed(AwareFailure.NoAnswer("PIN request"))
        if (pinAnswer.error != null) return failed(AwareFailure.Refused("PIN request", pinAnswer.error))
        val pin = WifiAwarePinResponse.parseFrom(pinAnswer.payload)
        note("Wi-Fi Aware: PIN answer status ${pin.status}, ${pin.pin.length} digits")
        if (pin.pin.isEmpty()) return failed(AwareFailure.Refused("PIN request", pin.status))

        note("Wi-Fi Aware: asking the glasses to publish ${plan.serviceName} on port ${plan.port}")
        publishing()
        answers.send(MT_PUBLISH_WIFI_AWARE, publish(plan))
        val infoAnswer = answers.await(MT_WIFI_AWARE_INFO, timeouts.publishMs) ?: return failed(AwareFailure.NoAnswer("publish"))
        if (infoAnswer.error != null) return failed(AwareFailure.Refused("publish", infoAnswer.error))
        val network = WifiAwareNetworkInfo.parseFrom(infoAnswer.payload)
        note("Wi-Fi Aware: the glasses answer the publish with status ${network.status}" + if (network.reason.isNotEmpty()) " (${network.reason})" else "")
        if (!publishOk(network.status, network.reason)) return failed(AwareFailure.Refused("publish", network.status, network.reason))

        note("Wi-Fi Aware: looking for ${plan.serviceName}")
        val info = withTimeoutOrNull(timeouts.discoverMs) { radio.discover(plan.serviceName) } ?: return failed(AwareFailure.NoPeer)
        val ours = info.contentEquals(AwareServiceInfo(plan.pairingName, plan.vendorName, plan.modelName).encode())
        note("Wi-Fi Aware: found ${if (ours) "the glasses, with our names" else "a peer, ${info.size} bytes of info not ours"}; pairing")
        if (withTimeoutOrNull(timeouts.pairMs) { radio.pair(pin.pin) } != true) return failed(AwareFailure.PairingFailed)
        note("Wi-Fi Aware: paired" + (answers.pairingStatus?.let { ", the glasses say status $it" } ?: ""))

        // The glasses secure the data path with an 8-digit secret of which the PIN is the start: whole, it is the passphrase.
        val passphrase = pin.pin.takeIf { it.length >= PASSPHRASE_MIN }
        note("Wi-Fi Aware: asking for the data path, ${if (passphrase != null) "with the PIN as passphrase" else "open, on the pairing alone"}")
        val path = withTimeoutOrNull(timeouts.networkMs) { radio.connect(plan, passphrase) } ?: return failed(AwareFailure.NoNetwork)
        note("Wi-Fi Aware: data path up, the glasses at [${path.host}]:${path.port}")
        return AwareResult.Up(path, radio::close)
    }

    companion object {
        const val PASSPHRASE_MIN = 8

        // WifiAwareNetworkInfo's statuses are not known: 1 is success on every other ATC answer, and 0 with no reason is taken as one too.
        fun publishOk(status: Int, reason: String) = status == 1 || status == 0 && reason.isEmpty()

        /** PublishWifiAwareNetwork for [plan]: a fresh pairing each time, and v4 session uuids as JoinAccessPoint has. */
        fun publish(plan: AwarePlan): ByteArray {
            val connection = UUID.randomUUID()
            val transport = UUID.randomUUID()
            return publishWifiAwareNetwork {
                pairingName = plan.pairingName
                modelName = plan.modelName
                vendorName = plan.vendorName
                serviceName = plan.serviceName
                portNumber = plan.port
                protocol = plan.protocol
                connectionSessionId = connection.toString()
                transportSessionId = transport.toString()
                cleanKey = true
                connectionSessionUuid = connection.toBytes().toByteString()
                transportSessionUuid = transport.toBytes().toByteString()
            }.toByteArray()
        }
    }
}

/** The service-specific info the glasses publish: 0x04, a little-endian length, then each dot-separated label with its length. */
class AwareServiceInfo(private val pairingName: String, private val vendorName: String, private val modelName: String) {
    fun encode(): ByteArray {
        val labels = ByteArrayOutputStream()
        for (label in "pairingName=$pairingName.vendorName=$vendorName.modelName=$modelName".split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray()
            labels.write(bytes.size)
            labels.write(bytes)
        }
        val body = labels.toByteArray()
        return byteArrayOf(0x04, body.size.toByte(), (body.size shr 8).toByte()) + body
    }
}

/** svc10's answers over Bluetooth while a handshake runs, its DataX errors among them. */
private class AtcAnswers(scope: CoroutineScope, private val connection: DefaultGlassesRepository, private val note: (String) -> Unit) {
    class Answer(val type: Int, val payload: ByteArray, val error: Int? = null)

    private val heard = Channel<Answer>(Channel.UNLIMITED)

    /** The glasses' WifiAwarePairingStatusEvent, which comes while the phone pairs. */
    @Volatile
    var pairingStatus: Int? = null
        private set

    // Started undispatched, so both listen before anything is sent.
    private val listeners = listOf(
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.serviceData.collect { data ->
                when {
                    data.serviceId != SVC_ATC -> Unit
                    data.messageType == MT_WIFI_AWARE_PAIRING_STATUS -> {
                        val status = runCatching { WifiAwarePairingStatusEvent.parseFrom(data.payload).status }.getOrDefault(-1)
                        pairingStatus = status
                        note("Wi-Fi Aware: the glasses' pairing status $status")
                    }
                    else -> heard.trySend(Answer(data.messageType, data.payload))
                }
            }
        },
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.errors.collect { if (it.serviceId == SVC_ATC) heard.trySend(Answer(0, ByteArray(0), it.errorId)) }
        },
    )

    fun send(type: Int, payload: ByteArray) = connection.submit { it.sendOnService(SVC_ATC, type, payload) }

    /** The next answer of [type], or a DataX error other than OK on svc10; null past [timeoutMs]. */
    suspend fun await(type: Int, timeoutMs: Long): Answer? = withTimeoutOrNull(timeoutMs) {
        var answer = heard.receive()
        while (answer.error == 0 || answer.error == null && answer.type != type) {
            note(if (answer.error == 0) "Wi-Fi Aware: svc10 answered OK" else "Wi-Fi Aware: svc10 type 0x%04x, %d bytes".format(answer.type, answer.payload.size))
            answer = heard.receive()
        }
        if (answer.error != null) note("Wi-Fi Aware: svc10 answered error 0x%04x".format(answer.error))
        answer
    }

    fun close() {
        listeners.forEach { it.cancel() }
        heard.close()
    }
}
