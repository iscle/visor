package com.macedonga.visor.data.media

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.protocol.SVC_LEASE
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.proto.meta.wearable.remoteservicemanager.ServiceLifecycleUpdate
import com.macedonga.visor.data.proto.meta.wearable.remoteservicemanager.leaseService
import com.macedonga.visor.data.proto.oculus.snappmanager.AppInstallError
import com.macedonga.visor.data.proto.oculus.snappmanager.AppInstallProgress
import com.macedonga.visor.data.proto.oculus.snappmanager.AppInstallResponse
import com.macedonga.visor.data.proto.oculus.snappmanager.AppVersionQueryResponse
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppKt.CompanionDeviceAppLaunchPolicyKt.requiredStorage
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppKt.companionDeviceAppLaunchPolicy
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse
import com.macedonga.visor.data.proto.oculus.snappmanager.appInstallRequest
import com.macedonga.visor.data.proto.oculus.snappmanager.appInstallSessionKey
import com.macedonga.visor.data.proto.oculus.snappmanager.appVersionQueryRequest
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Installs an APK through the glasses' app manager: a svc56 lease, an APP_MANAGER start on svc66, the APK on airship "appmanager". */
class AppInstall(private val connection: DefaultGlassesRepository, private val airship: AirshipReceiver) {
    private val snApp = SnApp()


    /** Install [apk] as [packageName]; [note] hears every step. Returns how it ended. */
    suspend fun install(
        apk: File,
        packageName: String,
        versionCode: Long,
        note: (String) -> Unit
    ): String =
        withAppManager(apk.length() / 1_048_576 + 50, note) { send, next ->
            val uuid = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val request = appInstallRequest {
                key = appInstallSessionKey { this.sessionId = UUID.randomUUID().toString() }
                this.artifactId = packageName
                this.version = versionCode.toString()
                fileUuid = uuid.toByteString()
                if (apk.length() != 0L) payloadSize = apk.length()
                this.packageName = packageName
            }
            send(MT_INSTALL, request.toByteArray())
            note("App install: asked to install $packageName (${apk.length().sizeWords()})")
            val answer = next(ANSWER_MS) ?: return@withAppManager "no answer to the install request"
            note("App install: ${describe(answer)}")
            val go = answer.messageType == MT_ANSWER && AppInstallResponse.parseFrom(answer.payload)
                .let { it.fileActionValue == ACTION_SEND && it.errorCodeValue == 0 }
            if (!go) return@withAppManager describe(answer)

            val sent = CompletableDeferred<String?>()
            connection.submit { mux ->
                sent.complete(
                    airship.send(
                        mux,
                        NAMESPACE,
                        "$packageName.apk",
                        apk.readBytes(),
                        uuid = uuid
                    ).why
                )
            }
            val why = withTimeoutOrNull(TRANSFER_MS) { sent.await() }
            if (!sent.isCompleted || why != null) return@withAppManager "transfer failed: ${why ?: "no link or no answer"}"
            note("App install: file sent")

            do {
                val m = next(INSTALL_MS)
                    ?: return@withAppManager "no word from the glasses after the transfer"
                note("App install: ${describe(m)}")
                if (m.messageType == MT_ERROR) return@withAppManager describe(m)
            } while (m.messageType != MT_PROGRESS || AppInstallProgress.parseFrom(m.payload).stageValue != STAGE_COMPLETE)
            "installed"
        }

    /** What the app manager knows about [packageName]: installed, version, sideloaded. */
    suspend fun query(packageName: String, note: (String) -> Unit = {}): String =
        withAppManager(50, note) { send, next ->
            val request = appVersionQueryRequest {
                key = appInstallSessionKey { sessionId = UUID.randomUUID().toString() }
                this.packageName = packageName
            }
            send(MT_QUERY, request.toByteArray())
            val m = next(ANSWER_MS) ?: return@withAppManager "no answer"
            if (m.messageType != MT_QUERY_ANSWER) return@withAppManager describe(m)
            val app = AppVersionQueryResponse.parseFrom(m.payload)
            "installed=${app.isInstalled} versionCode=${app.installedVersionCode} versionName=${app.installedVersionName} sideloaded=${app.isSideloaded} " +
                    "system=${app.isSystemApp} entitled=${app.isEntitled}"
        }

    /**
     * [work] with the app manager's service up, on a channel of its own: the lease taken and its BOUND awaited, a start
     * of APP_MANAGER answered (the service registers a moment after the bind, so a channel the glasses did not know is
     * dropped and another one opened), the lease given back after.
     */
    private suspend fun withAppManager(
        megabytes: Long,
        note: (String) -> Unit,
        work: suspend (send: suspend (Int, ByteArray) -> Unit, next: suspend (Long) -> ServiceData?) -> String,
    ): String = coroutineScope {
        val inbox = mapOf(
            SVC_LEASE to Channel<ServiceData>(Channel.UNLIMITED),
            SVC to Channel(Channel.UNLIMITED)
        )
        val listening = CompletableDeferred<Unit>()
        val listener = launch {
            connection.serviceData.onSubscription { listening.complete(Unit) }
                .collect { inbox[it.serviceId]?.send(it) }
        }
        listening.await()
        var channel: Int? = null
        val send: suspend (Int, ByteArray) -> Unit = { type, payload ->
            connection.submit { mux ->
                val open = channel
                if (open != null) {
                    mux.send(open, payload, messageType = type)
                } else {
                    val fresh = mux.openChannel(SVC)
                    channel = fresh
                    mux.send(fresh, payload, messageType = type, serviceId = SVC)
                }
            }
        }
        val next: suspend (Long) -> ServiceData? =
            { ms -> withTimeoutOrNull(ms) { inbox.getValue(SVC).receive() } }
        val lease = leaseService { feature = FEATURE_APP_MANAGER }.toByteArray()
        try {
            connection.submit { it.sendOnService(SVC_LEASE, MT_LEASE, lease) }
            val bound = withTimeoutOrNull(ANSWER_MS) {
                var m: ServiceData
                do {
                    m = inbox.getValue(SVC_LEASE).receive()
                    val state = ServiceLifecycleUpdate.parseFrom(m.payload).stateValue
                    note("App install: lease answer type ${m.messageType}, state $state")
                } while (m.messageType != MT_LEASE_ERROR && !(m.messageType == MT_LIFECYCLE && state == STATE_BOUND))
                m.messageType != MT_LEASE_ERROR
            }
            if (bound != true) return@coroutineScope "the app manager was not bound (${if (bound == null) "no answer" else "lease refused"})"

            val start = snApp.app(
                APP_MANAGER,
                policy = companionDeviceAppLaunchPolicy {
                    requiredSpace = requiredStorage { this.requiredSpaceMB = megabytes }
                })
            var started: ServiceData? = null
            for (attempt in 1..START_TRIES) {
                delay(REGISTER_MS)
                channel = null
                send(SnApp.MT_START_APP, start)
                started = next(START_MS)
                if (started != null) break
                note("App install: no answer to the start yet (try $attempt)")
            }
            val answer = started ?: return@coroutineScope "the app manager's service never answered"
            note("App install: ${describe(answer)}")
            work(send, next)
        } finally {
            connection.submit { it.sendOnService(SVC_LEASE, MT_RELEASE, lease) }
            listener.cancel()
        }
    }

    private fun describe(m: ServiceData): String = when (m.messageType) {
        SnApp.MT_START_APP_RESPONSE -> CompanionDeviceStartAppResponse.parseFrom(m.payload)
            .let { "app manager start: ${snApp.words(it.errorCodeValue)}" }

        MT_ANSWER -> AppInstallResponse.parseFrom(m.payload)
            .let { "answer: file action ${it.fileActionValue}, error ${it.errorCodeValue} ${it.errorMessage}".trim() }

        MT_PROGRESS -> AppInstallProgress.parseFrom(m.payload)
            .let { "stage ${STAGES.getOrElse(it.stageValue) { n -> n.toString() }}" }

        MT_ERROR -> AppInstallError.parseFrom(m.payload)
            .let { "${snApp.words(it.errorCodeValue)} at stage ${it.stageValue}: ${it.errorMessage}" }

        else -> "message ${m.messageType}, ${m.payload.size} bytes"
    }

    private companion object {
        const val MT_LEASE = 1
        const val MT_RELEASE = 2
        const val MT_LIFECYCLE = 3
        const val MT_LEASE_ERROR = 4
        const val STATE_BOUND = 1
        const val REGISTER_MS = 1_500L
        const val START_MS = 4_000L
        const val START_TRIES = 4
        const val FEATURE_APP_MANAGER = 18
        const val SVC = 66
        const val APP_MANAGER = CompanionDeviceAppID.APP_MANAGER_VALUE
        const val MT_INSTALL = 2500
        const val MT_ANSWER = 2501
        const val MT_PROGRESS = 2502
        const val MT_ERROR = 2503
        const val MT_QUERY = 2800
        const val MT_QUERY_ANSWER = 2801
        const val NAMESPACE = "appmanager"
        const val ACTION_SEND = 0
        const val STAGE_COMPLETE = 3
        const val ANSWER_MS = 15_000L
        const val TRANSFER_MS = 10 * 60_000L
        const val INSTALL_MS = 120_000L
        val STAGES = listOf("unknown", "transfer", "installing", "complete", "stopped")
    }
}
