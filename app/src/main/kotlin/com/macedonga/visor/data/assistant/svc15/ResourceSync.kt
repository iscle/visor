package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.MT_AIR_RESOURCES_AVAILABLE
import com.macedonga.visor.data.assistant.MT_LIVE_MODE_AIR_RESOURCES_AVAILABLE
import com.macedonga.visor.data.proto.meta.assistant.mwaResourceSyncRequest
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The glasses' 1049, a resource snapshot request: answered as the Meta app does, with the assistant's and Live AI's
 * resources (1032, 1039, available as at registration) under its request id, each sent again until its 1050.
 */
internal class ResourceSync(private val say: (String) -> Unit) {
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    suspend fun snapshot(l: Svc15Link, m0: Int, requestId: String) {
        if (requestId.isEmpty()) return say("A resource snapshot request without a request id; ignored")
        for (type in listOf(MT_AIR_RESOURCES_AVAILABLE, MT_LIVE_MODE_AIR_RESOURCES_AVAILABLE)) {
            val syncId = UUID.randomUUID().toString()
            val acked = CompletableDeferred<Unit>().also { waiting[syncId] = it }
            val body = mwaResourceSyncRequest {
                this.syncId = syncId
                this.requestId = requestId
            }.toByteArray()
            try {
                var tries = 0
                while (tries++ < TRIES) {
                    if (runSuspendCatching { l.mux.send(m0, body, messageType = type) }.isFailure) return
                    if (withTimeoutOrNull(ACK_WAIT_MS) { acked.await() } != null) break
                }
                if (!acked.isCompleted) say("Resource $type for snapshot $requestId was never acknowledged")
            } finally {
                waiting.remove(syncId)
            }
        }
        say("Answered resource snapshot request $requestId")
    }

    /** 1050 MwaResourceSyncAck: false when nothing waits for [syncId], as for the resources sent at registration. */
    fun acked(syncId: String): Boolean = waiting[syncId]?.complete(Unit) == true

    companion object {
        private const val TRIES = 3
        private const val ACK_WAIT_MS = 2_000L
    }
}
