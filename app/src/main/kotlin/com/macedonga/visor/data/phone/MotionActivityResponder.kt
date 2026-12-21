package com.macedonga.visor.data.phone

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.wearables.motionactivityservice.motionActivityServiceError
import javax.inject.Inject

/** svc101: no activity recognition here, so every message gets SETTINGS_NOT_ENABLED, read as "not driving". */
class MotionActivityResponder @Inject constructor() : Responder {
    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        connection.send(
            DataXConnection.mirror(message.info.channelId),
            motionActivityServiceError { errorTypeValue = SETTINGS_NOT_ENABLED }.toByteArray(),
            messageType = MT_SERVICE_ERROR,
        )
    }

    companion object {
        const val SVC = 101
        private const val MT_SERVICE_ERROR = 3
        private const val SETTINGS_NOT_ENABLED = 2
    }
}
