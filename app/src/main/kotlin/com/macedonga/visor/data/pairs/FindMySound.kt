package com.macedonga.visor.data.pairs

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.protocol.SVC_LEASE
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.wearable.findmy.FindMyResponse
import com.macedonga.visor.data.proto.meta.wearable.findmy.findMyRequest
import com.macedonga.visor.data.proto.meta.wearable.findmy.startFindMy
import com.macedonga.visor.data.proto.meta.wearable.findmy.stopFindMy
import com.macedonga.visor.data.proto.meta.wearable.remoteservicemanager.ServiceLifecycleUpdate
import com.macedonga.visor.data.proto.meta.wearable.remoteservicemanager.leaseService
import com.macedonga.visor.domain.model.glasses.RingState
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long the glasses play the sound, as Meta's app asks. */
internal const val SOUND_S = 15

/** The glasses' find-my service (svc11029), reached behind a svc56 lease of its feature, one lease per request. */
internal class FindMySound(private val connection: DefaultGlassesRepository, private val log: DefaultEventLogRepository) {
    // A stop names the start it ends.
    private var requestId: String? = null

    /** A start or a stop on the link: the lease, then the request, then the lease let go. */
    suspend fun play(start: Boolean): RingState = coroutineScope {
        val inbox = Channel<ServiceData>(Channel.UNLIMITED)
        val listening = CompletableDeferred<Unit>()
        val listener = launch {
            connection.serviceData.onSubscription { listening.complete(Unit) }.collect { if (it.serviceId == SVC_LEASE || it.serviceId == SVC) inbox.send(it) }
        }
        listening.await()
        val lease = leaseService { feature = FEATURE_FIND_MY }.toByteArray()
        try {
            connection.submit { it.sendOnService(SVC_LEASE, MT_LEASE, lease) }
            val bound = withTimeoutOrNull(LEASE_MS) {
                while (true) {
                    val m = inbox.receive()
                    if (m.serviceId != SVC_LEASE) continue
                    if (m.messageType == MT_LEASE_ERROR) return@withTimeoutOrNull false
                    val update = runCatching { ServiceLifecycleUpdate.parseFrom(m.payload) }.getOrNull() ?: continue
                    if (m.messageType != MT_LIFECYCLE || update.feature != FEATURE_FIND_MY) continue
                    return@withTimeoutOrNull update.stateValue == STATE_BOUND
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            if (bound != true) {
                log.add("Find my: the glasses have no find-my service (${if (bound == null) "no answer" else "lease refused"})")
                // No answer may be a slow link, worth another try; a refusal is not.
                return@coroutineScope if (bound == null) RingState.FAILED else RingState.UNSUPPORTED
            }
            val id = if (start) UUID.randomUUID().toString().also { requestId = it } else requestId ?: UUID.randomUUID().toString()
            val request = findMyRequest {
                requestId = id
                if (start) startFindMy = startFindMy { durationSeconds = SOUND_S } else stopFindMy = stopFindMy { }
            }.toByteArray()
            connection.submit { it.sendOnService(SVC, MT_REQUEST, request) }
            val answer = withTimeoutOrNull(ANSWER_MS) {
                while (true) {
                    val m = inbox.receive()
                    if (m.serviceId != SVC || m.messageType != MT_RESPONSE) continue
                    val r = runCatching { FindMyResponse.parseFrom(m.payload) }.getOrNull() ?: continue
                    if (r.requestId == id) return@withTimeoutOrNull r
                }
                @Suppress("UNREACHABLE_CODE") null
            }
            log.add("Find my: ${if (start) "start" else "stop"} answered ${answer?.status ?: "nothing"}${answer?.rejectionReason?.takeIf { it != 0 }?.let { ", reason $it" }.orEmpty()}")
            when {
                answer == null -> RingState.FAILED
                start && answer.status == FindMyResponse.Status.STARTED -> RingState.RINGING
                !start && answer.status == FindMyResponse.Status.STOPPED -> RingState.IDLE
                answer.status == FindMyResponse.Status.REJECTED -> RingState.REFUSED
                else -> RingState.FAILED
            }
        } finally {
            // Meta's app lets go by closing the channel; an explicit release says the same.
            connection.submit { it.sendOnService(SVC_LEASE, MT_RELEASE, lease) }
            listener.cancel()
        }
    }

    private companion object {
        const val SVC = 11029
        const val MT_REQUEST = 1
        const val MT_RESPONSE = 2
        const val MT_LEASE = 1
        const val MT_RELEASE = 2
        const val MT_LIFECYCLE = 3
        const val MT_LEASE_ERROR = 4
        const val STATE_BOUND = 1
        const val FEATURE_FIND_MY = 28
        const val LEASE_MS = 5_000L
        const val ANSWER_MS = 10_000L
    }
}
