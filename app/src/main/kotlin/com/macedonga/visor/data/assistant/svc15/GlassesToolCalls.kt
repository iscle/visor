package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.EV_MCP_REQUEST
import com.macedonga.visor.data.assistant.EV_REMOTE_INTENT_REQUEST
import com.macedonga.visor.data.assistant.GlassesToolbox
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.ToolDescription
import com.macedonga.visor.data.assistant.api.CallToolParams
import com.macedonga.visor.data.assistant.api.Empty
import com.macedonga.visor.data.assistant.api.RpcMessage
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.data.assistant.asStruct
import com.macedonga.visor.data.assistant.asText
import com.macedonga.visor.data.assistant.toGlassesResult
import com.macedonga.visor.data.assistant.toToolDescriptions
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.VisorJson
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The Display's own tools (MCP over ev311 and ev312) and device intents handed back to it (ev380 and ev381). */
internal class GlassesToolCalls(
    private val oxide: Svc15Codec,
    private val thrift: Thrift,
    private val wire: Svc15Wire,
    /** The connected glasses have a display. */
    private val display: () -> Boolean,
    private val say: (String) -> Unit,
) {
    /** The Display's own tools for this turn, as Meta's server names them (ev57 field 54). */
    fun toolbox(l: Svc15Link, m: Map<Int, Any?>): GlassesToolbox? {
        if (!display()) return null
        val advertised = (m[54] as? List<*>).orEmpty()
            .flatMap { server -> (server.asStruct()[2] as? List<*>).orEmpty().map { it.asText() } }
        return GlassesToolbox.of(
            advertised,
            { full, input -> glassesCall(l, full, input) },
            { names -> describeTools(l, names) })
    }

    /**
     * The glasses' own descriptions of [names] (MCP tools/list over ev311), for tools Visor does not know, such as a
     * web app's: asked once a link and kept, and not again for a minute after an ask they did not answer.
     */
    suspend fun describeTools(l: Svc15Link, names: List<String>): Map<String, ToolDescription> {
        fun known() = names.mapNotNull { n ->
            (l.described[n] ?: l.described[n.substringAfterLast('.')])?.let { n to it }
        }.toMap()
        if (names.all { n ->
                l.described.containsKey(n) || l.described.containsKey(
                    n.substringAfterLast(
                        '.'
                    )
                )
            }) return known()
        if (System.currentTimeMillis() < l.describeAgainAt) return known()
        val json = mcp(l, "tools/list", Empty().toElement(), DESCRIBE_WAIT_MS)
        val found = json?.let(String::toToolDescriptions).orEmpty()
        if (found.isEmpty()) {
            l.describeAgainAt = System.currentTimeMillis() + DESCRIBE_RETRY_MS
            say("The glasses did not describe their tools ${names.joinToString()}")
        } else {
            l.described.putAll(found)
            say("The glasses described ${found.size} tools")
        }
        return known()
    }

    /**
     * A tool call on the glasses: ev311 {1 jsonContent} with a JSON-RPC id, answered by ev312 with the same id. Only
     * while the turn is open, which is while the model is asked.
     */
    suspend fun glassesCall(l: Svc15Link, full: String, input: JsonObject): ToolResult {
        if (l.m0 == null) return ToolResult("the glasses are not connected", true)
        val json = mcp(l, "tools/call", CallToolParams(full, input).toElement(), MCP_WAIT_MS)
        say(if (json == null) "The glasses did not answer $full" else "The glasses answered $full")
        return json?.let(String::toGlassesResult) ?: ToolResult("no answer from the glasses", true)
    }

    // One JSON-RPC request to the glasses' MCP runtime (ev311), and its answer (ev312) with the same id, or null.
    private suspend fun mcp(l: Svc15Link, method: String, params: JsonElement, waitMs: Long): String? {
        val m0 = l.m0 ?: return null
        val id = l.callIds.getAndIncrement().toString()
        val reply = CompletableDeferred<String>()
        l.calls[id] = reply
        try {
            val request = VisorJson.encodeToString(RpcMessage(method, params, id.toLong()))
            wire.sendNetEvent(l, m0, oxide.netEvent(EV_MCP_REQUEST, ThriftWriter().str(1, request).done()))
            return withTimeoutOrNull(waitMs) { reply.await() }
        } finally {
            l.calls.remove(id)
        }
    }

    /** A tool call's answer, ev312 {1 jsonContent}: handed to the call waiting for its JSON-RPC id. */
    fun glassesReply(l: Svc15Link, body: ByteArray) {
        val json = runCatching { thrift.loads(body)[1].asText() }.getOrDefault("")
        val id = runCatching { VisorJson.decodeFromString<RpcMessage>(json).idText }.getOrNull()
            ?: return say("An unreadable tool answer")
        l.calls[id]?.complete(json)
    }

    /**
     * A device intent the glasses understood, handed back as ev380 {1 requestId, 2 interactionId, 3 intent}, the intent
     * as they sent it: whether they ran it, and their message. Null when it cannot be handed back.
     */
    suspend fun handOver(l: Svc15Link, interaction: String, body: ByteArray): Pair<Boolean, String>? {
        val m0 = l.m0 ?: return null
        val raw = thrift.rawStruct(body, 55) ?: return null
        val requestId = UUID.randomUUID().toString()
        val answer = CompletableDeferred<Pair<Boolean, String>>()
        l.handovers[requestId] = answer
        return try {
            wire.sendNetEvent(
                l,
                m0,
                oxide.netEvent(
                    EV_REMOTE_INTENT_REQUEST,
                    ThriftWriter().str(1, requestId).str(2, interaction).struct(3, raw).done()
                )
            )
            withTimeoutOrNull(INTENT_WAIT_MS) { answer.await() } ?: (false to "no answer")
        } finally {
            l.handovers.remove(requestId)
        }
    }

    /** ev381 {1 requestId, 2 success, 3 message}: the glasses' answer to a device intent they were asked to run. */
    fun handoverReply(l: Svc15Link, body: ByteArray) {
        val f = runCatching { thrift.loads(body) }.getOrNull() ?: return
        l.handovers[f[1].asText()]?.complete((f[2] == true) to f[3].asText())
    }

    companion object {
        private const val MCP_WAIT_MS = 8_000L

        // A turn waits this long at most for the glasses to describe tools it has not seen.
        private const val DESCRIBE_WAIT_MS = 1_500L
        private const val DESCRIBE_RETRY_MS = 60_000L
        private const val INTENT_WAIT_MS = 5_000L
    }
}
