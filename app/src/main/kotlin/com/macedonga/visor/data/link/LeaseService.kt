package com.macedonga.visor.data.link

import com.google.protobuf.ByteString
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.lease.InternetLeaseRequest
import com.macedonga.visor.data.proto.meta.lease.InternetLeaseResponse
import com.macedonga.visor.data.proto.meta.lease.InternetLeaseResponseKt
import com.macedonga.visor.data.proto.meta.lease.LeaseExpirationRequest
import com.macedonga.visor.data.proto.meta.lease.LinkLeaseRequest
import com.macedonga.visor.data.proto.meta.lease.LinkLeaseResponse
import com.macedonga.visor.data.proto.meta.lease.LinkLeaseResponseKt
import com.macedonga.visor.data.proto.meta.lease.internetLeaseResponse
import com.macedonga.visor.data.proto.meta.lease.linkLeaseResponse
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * svc41107, lease_service: the glasses ask for internet (type 1, InternetLeaseRequest) and for a link (type 4,
 * LinkLeaseRequest), and end a lease (type 3, no answer). Internet leases are answered as the Meta app answers them
 * (2, use the glasses' own Wi-Fi); a link lease (5) on Bluetooth is granted, and one that needs Wi-Fi is granted
 * when the phone can move the session to Wi-Fi ([WifiLink]), refused otherwise.
 */
@Singleton
class LeaseService @Inject constructor(
    private val log: DefaultEventLogRepository,
    private val wifiLink: Provider<WifiLink>,
) : Responder {
    // Leases the glasses hold, by lease id, so an expiry can be named in the log.
    private val held = ConcurrentHashMap<String, String>()

    // The Wi-Fi link leases among them, by key: a block ends them as the Meta app's does.
    private val wifiLeases = ConcurrentHashMap<String, ByteString>()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        val channel = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_INTERNET_REQUEST -> {
                val request = InternetLeaseRequest.parseFrom(message.payload)
                val type = INTERNET_TYPES.getOrElse(request.type) { "UNKNOWN" }
                // As the Meta app does: a block is not answered, but ends each Wi-Fi link lease held with WIFI_BLOCKED; any
                // other kind is told to use the glasses' own Wi-Fi. The phone's internet still reaches the Display's apps
                // through the tunnel (svc41108, svc41111).
                if (type == "BLOCK") {
                    log.add("Lease: the glasses blocked internet leases")
                    for ((key, id) in wifiLeases) {
                        wifiLeases.remove(key)
                        held.remove(key)
                        wifiLink.get().release(key)
                        val blocked = refused(id, ERROR_WIFI_BLOCKED, "ERROR_CODE_WIFI_BLOCKED")
                        connection.send(channel, blocked.toByteArray(), messageType = MT_INTERNET_RESPONSE)
                        log.add("Lease: a Wi-Fi link lease ended, Wi-Fi blocked")
                    }
                    return
                }
                log.add("Lease: the glasses asked for internet ($type); answered: use the glasses' Wi-Fi")
                val reply = refused(request.id, ERROR_USE_DEVICE_WIFI, "ERROR_CODE_USE_DEVICE_WIFI")
                connection.send(channel, reply.toByteArray(), messageType = MT_INTERNET_RESPONSE)
            }

            MT_LINK_REQUEST -> {
                val request = LinkLeaseRequest.parseFrom(message.payload)
                val id = request.id
                val wifi = wantsWifi(request)
                val unavailable = if (wifi == true) wifiLink.get().refusal() else null
                val (reply, line) = when {
                    wifi == null -> refusedLink(id, ERROR_BAD_REQUEST, "Invalid Request") to
                            "Lease: the glasses asked for a link with no requirement; refused"

                    unavailable != null -> refusedLink(
                        id,
                        ERROR_WIFI_DIRECT_NOT_AVAILABLE,
                        "Wi-Fi is not available for this link."
                    ) to
                            "Lease: the glasses asked for Wi-Fi; refused, $unavailable"

                    wifi == true -> linkLeaseResponse {
                        this.id = id
                    } to "Lease: the glasses asked for Wi-Fi; answered OK"

                    else -> linkLeaseResponse {
                        this.id = id
                    } to "Lease: the glasses asked for a link on Bluetooth; answered OK"
                }
                log.add(line)
                if (wifi == false) held[keyOf(id)] = "link"
                connection.send(channel, reply.toByteArray(), messageType = MT_LINK_RESPONSE)
                // Answered on the Bluetooth session first: the move to Wi-Fi ends it.
                if (wifi == true && unavailable == null) {
                    held[keyOf(id)] = "Wi-Fi link"
                    wifiLeases[keyOf(id)] = id
                    wifiLink.get().hold(keyOf(id))
                }
            }

            MT_LEASE_EXPIRATION -> {
                val key = keyOf(LeaseExpirationRequest.parseFrom(message.payload).id)
                held.remove(key)?.let { log.add("Lease: a $it lease ended") }
                wifiLeases.remove(key)
                wifiLink.get().release(key)
            }

            else -> log.add("Lease: message type ${message.info.messageType} is not handled")
        }
    }

    private fun keyOf(id: ByteString) = id.toByteArray().toHexString()

    /**
     * The link a LinkLeaseRequest needs, as the Meta app's LeaseService.getLinkType reads it (294.1, bytecode): the first
     * there of a link, a bandwidth and the two throughputs. True for Wi-Fi, false for a Bluetooth link, null for none.
     * The toolkit app asks for medium bandwidth at every session: read as Wi-Fi, it moved the session and reset every
     * channel on the glasses.
     */
    private fun wantsWifi(request: LinkLeaseRequest): Boolean? = when {
        request.hasLinkType() -> request.linkTypeValue in 2..4
        request.hasBandwidth() -> when (request.bandwidth) {
            LinkLeaseRequest.Bandwidth.BANDWIDTH_MEDIUM -> false
            LinkLeaseRequest.Bandwidth.BANDWIDTH_HIGH -> true
            else -> null
        }

        request.hasThroughput4() -> request.throughput4.toUInt() >= 1000u
        request.hasThroughput5() -> request.throughput5.toUInt() >= 600u
        else -> null
    }

    private fun refused(id: ByteString, code: Int, text: String): InternetLeaseResponse =
        internetLeaseResponse {
            this.id = id
            // Meta's message has no presence: a 0 code is not sent.
            error = InternetLeaseResponseKt.errorResponse { if (code != 0) errorCode = code; errorMessage = text }
        }

    private fun refusedLink(id: ByteString, code: Int, text: String): LinkLeaseResponse =
        linkLeaseResponse {
            this.id = id
            error = LinkLeaseResponseKt.errorResponse { if (code != 0) errorCode = code; errorMessage = text }
        }

    companion object {
        const val SVC = 41107
        private const val MT_INTERNET_REQUEST = 1
        private const val MT_INTERNET_RESPONSE = 2
        private const val MT_LEASE_EXPIRATION = 3
        private const val MT_LINK_REQUEST = 4
        private const val MT_LINK_RESPONSE = 5
        private val INTERNET_TYPES = listOf("AUTO_BIND", "WARM", "WARM_THEN_IDLE", "BLOCK")
        private const val ERROR_BAD_REQUEST = 0
        private const val ERROR_USE_DEVICE_WIFI = 4
        private const val ERROR_WIFI_BLOCKED = 5
        private const val ERROR_WIFI_DIRECT_NOT_AVAILABLE = 104
    }
}
