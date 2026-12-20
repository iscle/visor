package com.macedonga.visor.data.glasses.connection

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.toBytes
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.oculus.settings.deviceInfoRequest
import com.macedonga.visor.data.proto.oculus.settings.timestamp
import java.util.TimeZone
import java.util.UUID

/** The glasses' device info service, where the phone sets their clock. */
const val SVC_DEVICE_INFO: Int = 22

const val MT_DEVICE_INFO_REQUEST: Int = 1

/**
 * Set the glasses' clock and time zone to the phone's, as the Meta app does on every connect. Nothing else sets it,
 * and every capture is stamped with it: a pair whose clock fell back after a reboot files new photos weeks ago.
 */
suspend fun syncClock(connection: DataXConnection) {
    val nowMillis = System.currentTimeMillis()
    val request = deviceInfoRequest {
        timestamp = timestamp {
            seconds = Math.floorDiv(nowMillis, 1000L)
            nanos = Math.floorMod(nowMillis, 1000L).toInt() * 1_000_000
        }
        timezone = TimeZone.getDefault().id
        requestUuid = UUID.randomUUID().toBytes().toByteString()
    }
    connection.send(connection.openChannel(SVC_DEVICE_INFO), request.toByteArray(), messageType = MT_DEVICE_INFO_REQUEST, serviceId = SVC_DEVICE_INFO)
}
