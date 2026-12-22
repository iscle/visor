package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.MT_AIR_RESOURCES_AVAILABLE
import com.macedonga.visor.data.assistant.MT_AIR_RESOURCES_UNAVAILABLE
import com.macedonga.visor.data.assistant.MT_DEVICE_ACTIVE
import com.macedonga.visor.data.assistant.MT_INIT_MESSAGE_REQUEST
import com.macedonga.visor.data.assistant.MT_INIT_STREAM_REQUEST
import com.macedonga.visor.data.assistant.MT_LIVE_MODE_AIR_RESOURCES_AVAILABLE
import com.macedonga.visor.data.assistant.MT_LIVE_MODE_AIR_RESOURCES_UNAVAILABLE
import com.macedonga.visor.data.assistant.MT_NUM_OF_DEVICES_PAIRED
import com.macedonga.visor.data.assistant.MT_PAIRED_DEVICE_ANDROID
import com.macedonga.visor.data.assistant.SVC_ASSISTANT
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.assistant.resource
import com.macedonga.visor.data.proto.meta.assistant.InitChannelRequest
import com.macedonga.visor.data.proto.meta.assistant.initChannelRequest
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.glasses.LinkState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The phone as the glasses' assistant: m0 and s0 registered on each link, and again when the glasses close them. */
internal class Svc15Registration(
    private val session: Svc15Session,
    private val wire: Svc15Wire,
    private val connection: DefaultGlassesRepository,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    // As the Meta app names them: one lifecycle a run, one id a connection, and each channel counted within it.
    private val lifecycle = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
    private var connectionOf: DataXConnection? = null
    private var clientId = ""
    private var messageChannels = 0
    private var streamChannels = 0

    /** [channel] of [l] was closed or answered closed: if it is m0 or s0, register again once the glasses settle. */
    suspend fun registerAgain(l: Svc15Link, channel: Int) {
        val ours = listOfNotNull(l.m0, l.s0).map { it and 0x7FFF }
        if ((channel and 0x7FFF) !in ours) return
        session.registerAgain {
            scope.launch {
                delay(REGISTER_AGAIN_MS)
                if (session.link !== l || connection.state.value.link != LinkState.READY) return@launch
                say("The glasses' assistant closed our channels; registering again")
                connection.submit { mux -> scope.launch { bringUp(mux) } }
            }
        }
    }

    /** Register m0 and s0, declare the companion's resources, announce a session. */
    suspend fun bringUp(mux: DataXConnection) {
        val l = session.newLink(mux)
        session.open(l)
        try {
            if (connectionOf !== mux) {
                connectionOf = mux
                clientId = UUID.randomUUID().toString()
                messageChannels = 0
                streamChannels = 0
            }
            val client = clientId
            fun registration(endpoint: String) = initChannelRequest {
                lifecycleId = lifecycle
                connectionId = client
                channelId = endpoint
                deviceType = InitChannelRequest.DeviceType.PhoneAndroid
            }.toByteArray()

            val m0 = mux.openChannel(SVC_ASSISTANT).also { session.messages(l, it) }
            mux.send(
                m0,
                registration("$client-m${messageChannels++}"),
                messageType = MT_INIT_MESSAGE_REQUEST,
                serviceId = SVC_ASSISTANT
            )
            withTimeoutOrNull(4_000) { l.m0Answered.await() }
                ?: say("The glasses did not answer the assistant's message registration")
            val s0 = mux.openChannel(SVC_ASSISTANT).also { session.streams(l, it) }
            mux.send(
                s0,
                registration("$client-s${streamChannels++}"),
                messageType = MT_INIT_STREAM_REQUEST,
                serviceId = SVC_ASSISTANT
            )
            withTimeoutOrNull(4_000) { l.s0Answered.await() }
                ?: say("The glasses did not answer the assistant's stream registration")

            // In this order, as the app declares them. Without them the glasses take the audio and play nothing.
            fun id() = resource { id = UUID.randomUUID().toString() }.toByteArray()
            val resources = listOf(
                MT_PAIRED_DEVICE_ANDROID to resource {
                    id = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
                }.toByteArray(),
                MT_AIR_RESOURCES_UNAVAILABLE to id(),
                MT_LIVE_MODE_AIR_RESOURCES_UNAVAILABLE to id(),
                MT_DEVICE_ACTIVE to ByteArray(0),
                MT_NUM_OF_DEVICES_PAIRED to "1".toByteArray(),
                MT_LIVE_MODE_AIR_RESOURCES_AVAILABLE to id(),
                MT_AIR_RESOURCES_AVAILABLE to id(),
            )
            for ((type, payload) in resources) {
                mux.send(m0, payload, messageType = type)
                delay(30)
            }
            wire.announceSession(mux, m0)
            session.show(l, AssistantPhase.LISTENING)
            say("Registered as the glasses' assistant (protocol ${l.protocol}): \"Hey Meta\" now comes to Visor")
        } catch (cancelled: CancellationException) {
            // The session went away while registering, such as a Wi-Fi one ending: not a failure.
            throw cancelled
        } catch (error: Exception) {
            if (session.link === l) say("Could not register as the assistant: ${error.message}")
        }
    }

    companion object {
        private const val REGISTER_AGAIN_MS = 2_500L
    }
}
