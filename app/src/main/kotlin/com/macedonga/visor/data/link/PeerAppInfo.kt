package com.macedonga.visor.data.link

import android.os.Build
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.connection.MT_PEER_APP_INFO
import com.macedonga.visor.data.glasses.connection.MT_PEER_GET_INFO
import com.macedonga.visor.data.glasses.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.link.PeerAppInfo
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.peerbuildinfo.appInfo
import com.macedonga.visor.di.CoroutineScopes
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.launch

/**
 * svc100, peer_build_info, asked by the Display's apps: each opens a channel, sends GET_INFO (type 1, empty) and waits
 * 5 s for AppInfo (type 2). Unanswered, they take the phone for neither Android nor iOS. Visor's own ask is the canary.
 */
@Singleton
class PeerAppInfo @Inject constructor(
    private val login: Provider<DefaultLoginRepository>,
    log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Peer info") { log.add("Peer info: failed: $it") }

    private val body: ByteArray by lazy {
        encode(
            META_APP_VERSION,
            Build.VERSION.SDK_INT.toString(),
            Build.MANUFACTURER.orEmpty(),
            runCatching { login.get().deviceId }.getOrDefault(""),
            Build.MODEL.orEmpty(),
        )
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val info = message.info
        // Only the opening frame names the service; a reused channel id can file other services' types under 100.
        if (info.serviceId != SVC_PEER_BUILD_INFO || info.messageType != MT_PEER_GET_INFO) return
        if ((info.channelId and 0x8000) == 0 || info.flags.isClosed) return
        // Meta's app answers every model at once.
        val reply = DataXConnection.mirror(info.channelId)
        scope.launch { connection.send(reply, body, messageType = MT_PEER_APP_INFO) }
    }

    companion object {
        // The Meta app's own version, which it sends whatever the build: the glasses' apps may judge the phone by it.
        const val META_APP_VERSION = "303.0.0.32.161"
        private const val PLATFORM_ANDROID = 2

        /** The phone's answer; empty strings left out. */
        fun encode(appVersion: String, osVersion: String, manufacturer: String, phoneId: String, model: String): ByteArray = appInfo {
            platformValue = PLATFORM_ANDROID
            if (appVersion.isNotEmpty()) this.appVersion = appVersion
            if (osVersion.isNotEmpty()) this.osVersion = osVersion
            if (manufacturer.isNotEmpty()) this.manufacturer = manufacturer
            if (phoneId.isNotEmpty()) this.phoneId = phoneId
            if (model.isNotEmpty()) this.model = model
        }.toByteArray()
    }
}
