package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.glasses.session.DataXConnection

/** The service the canary asks. */
const val SVC_PEER_BUILD_INFO: Int = 100

/** GET_INFO, an empty ask: the phone asks the glasses, and the Display's apps ask the phone. */
const val MT_PEER_GET_INFO: Int = 1

/** APP_INFO, the phone's answer to a GET_INFO. */
const val MT_PEER_APP_INFO: Int = 2

/** RX: the glasses answer with their build info. This arriving is the canary answering. */
const val MT_PEER_DEVICE_INFO: Int = 3

/** The canary: ask svc100 for the glasses' build info. */
suspend fun DataXConnection.askPeerDeviceInfo() {
    val channel = this.openChannel(SVC_PEER_BUILD_INFO)
    this.send(
        channel,
        ByteArray(0),
        messageType = MT_PEER_GET_INFO,
        serviceId = SVC_PEER_BUILD_INFO,
    )
}

