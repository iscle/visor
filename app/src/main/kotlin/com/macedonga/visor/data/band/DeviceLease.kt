package com.macedonga.visor.data.band

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.identity.keyHintMatches
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.conndevicelease.NotifyLease
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** svc150, conn_device_lease: OK when the Display names a band set up here by its key hint, BadRequest otherwise. */
@Singleton
class DeviceLease @Inject constructor(
    private val bands: DefaultBandRecordRepository,
    private val log: DefaultEventLogRepository,
) : Responder {
    private val _holder = MutableStateFlow<String?>(null)

    /** The serial of the band the Display holds a lease on, null while it holds none. */
    val holder: StateFlow<String?> = _holder.asStateFlow()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val info = message.info
        val reply = DataXConnection.mirror(info.channelId)
        if (info.flags.isClosed && message.payload.isEmpty()) {
            if (_holder.value != null) log.add("Band lease: the Display let go")
            _holder.value = null
            return
        }
        if (info.messageType != NOTIFY_LEASE) {
            connection.sendStatus(reply, UNKNOWN_TYPE)
            return
        }
        val lease = runCatching { NotifyLease.parseFrom(message.payload) }.getOrNull()
        val band = lease?.let { l ->
            bands.all.value.firstOrNull { b ->
                b.publicKey?.let {
                    l.peerKeyHint.toByteArray().keyHintMatches(it
                    )
                } == true
            }
        }
        if (lease == null || band == null) {
            val hint = lease?.peerKeyHint?.toByteArray()?.toHexString()
            log.add("Band lease: no band here for hint $hint (${bands.all.value.size} known)")
            connection.sendStatus(reply, BAD_REQUEST)
            return
        }
        connection.sendStatus(reply, OK)
        log.add("Band lease: the Display holds ${band.serial} (type ${lease.leaseTypeValue})")
        // A relay lease leaves the band's own phone link up; the others ask the phone to step back.
        if (lease.leaseTypeValue != RELAY) _holder.value = band.serial
    }

    private companion object {
        const val NOTIFY_LEASE = 1
        const val RELAY = 1

        // The phone's answers: Meta's DeviceLeaseService sends Error 0 ("OK") once the lease is held.
        const val OK = 0x0000
        const val UNKNOWN_TYPE = 0xD001
        const val BAD_REQUEST = 0xD010
    }
}
