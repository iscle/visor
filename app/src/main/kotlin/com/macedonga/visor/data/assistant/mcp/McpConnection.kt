package com.macedonga.visor.data.assistant.mcp

import com.macedonga.visor.data.assistant.api.CallToolParams
import com.macedonga.visor.data.assistant.api.CallToolResult
import com.macedonga.visor.data.assistant.api.CancelledParams
import com.macedonga.visor.data.assistant.api.Empty
import com.macedonga.visor.data.assistant.api.InitializeParams
import com.macedonga.visor.data.assistant.api.InitializeResult
import com.macedonga.visor.data.assistant.api.ListToolsParams
import com.macedonga.visor.data.assistant.api.ListToolsResult
import com.macedonga.visor.data.assistant.api.RpcError
import com.macedonga.visor.data.assistant.api.RpcMessage
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.domain.model.assistant.McpException
import com.macedonga.visor.domain.model.assistant.McpTool
import com.macedonga.visor.domain.model.assistant.ServerInfo
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/** The credentials for each request, and what to do when the server refuses them. */
internal interface Authorizer {
    suspend fun headers(): Map<String, String>

    /** After a 401: true when there are new credentials worth one more try. */
    suspend fun recover(challenge: String?): Boolean
}

/**
 * One server's session: the transport (found by trying), the initialize handshake, and requests that survive a
 * forgotten session, a stale connection and an expired token.
 */
internal class McpConnection(
    private val url: HttpUrl,
    private val hint: Transport,
    private val http: OkHttpClient,
    private val stream: OkHttpClient,
    private val auth: Authorizer,
    private val scope: CoroutineScope,
    private val version: String,
    private val onNotice: (RpcMessage) -> Unit,
) {
    private val ids = AtomicLong()
    private val lock = Mutex()

    @Volatile
    private var transport: RpcTransport? = null

    @Volatile
    private var closed = false

    @Volatile
    var info: ServerInfo? = null
        private set

    @Volatile
    var lastUsed = now()
        private set

    suspend fun request(method: String, params: JsonElement?, timeoutMs: Long): JsonObject {
        lastUsed = now()
        var retried = false
        while (true) {
            var used: RpcTransport? = null
            var fresh = true
            try {
                val (t, new) = connected()
                used = t
                fresh = new
                return exchange(t, method, params, timeoutMs)
            } catch (error: McpException) {
                if (error.kind in DROPPING) drop(used)
                val again = !retried && when (error.kind) {
                    McpException.Kind.SESSION_GONE -> true
                    McpException.Kind.UNAUTHORIZED -> auth.recover(error.challenge)
                    // A connection kept from earlier can have gone stale; a new one that fails at once has not.
                    McpException.Kind.UNREACHABLE -> used != null && !fresh
                    else -> false
                }
                if (!again) throw error
                retried = true
            }
        }
    }

    /** Every tool, across pages. */
    suspend fun tools(): List<McpTool> {
        val out = ArrayList<McpTool>()
        var cursor: String? = null
        repeat(MAX_PAGES) {
            val page = VisorJson.decodeFromJsonElement<ListToolsResult>(request("tools/list", cursor?.let { ListToolsParams(it).toElement() }, LIST_MS))
            page.tools.mapNotNullTo(out, ::toolOf)
            cursor = page.nextCursor.ifEmpty { return out }
        }
        return out
    }

    suspend fun call(name: String, arguments: JsonObject, timeoutMs: Long): ToolResult {
        val result = try {
            VisorJson.decodeFromJsonElement<CallToolResult>(request("tools/call", CallToolParams(name, arguments).toElement(), timeoutMs))
        } catch (error: McpException) {
            // Bad arguments or an unknown tool: the model can read that and try again.
            if (error.kind == McpException.Kind.ERROR) return ToolResult("Error: ${error.message}", true)
            throw error
        }
        return ToolResult(render(result), result.isError)
    }

    fun close() {
        closed = true
        transport?.close()
        transport = null
    }

    private suspend fun connected(): Pair<RpcTransport, Boolean> = lock.withLock {
        transport?.takeIf { it.alive }?.let { return@withLock it to false }
        val t = open()
        // Closed while it was opening: nothing would close this one.
        if (closed) {
            t.close()
            throw McpException(McpException.Kind.UNREACHABLE, "closed")
        }
        transport = t
        t to true
    }

    private fun drop(t: RpcTransport?) {
        t ?: return
        if (transport === t) transport = null
        t.close()
    }

    /** The transport this server speaks: the learned one first, then the other when the first is plainly wrong. */
    private suspend fun open(): RpcTransport {
        val sseFirst = hint == Transport.SSE || (hint == Transport.AUTO && url.encodedPath.trimEnd('/').endsWith("/sse"))
        val order = if (sseFirst) listOf(Transport.SSE, Transport.STREAMABLE) else listOf(Transport.STREAMABLE, Transport.SSE)
        var first: McpException? = null
        for (kind in order) {
            val t: RpcTransport = if (kind == Transport.SSE) LegacySse(url, http, stream, { auth.headers() }, ::inbound, scope) else StreamableHttp(url, http, { auth.headers() }, ::inbound)
            try {
                if (t is LegacySse) t.open()
                initialize(t)
                return t
            } catch (error: Throwable) {
                t.close()
                if (error !is McpException || error.kind != McpException.Kind.NOT_MCP) throw error
                if (first == null) first = error
            }
        }
        throw McpException(McpException.Kind.NOT_MCP, "this address does not answer as an MCP server (${first?.message})")
    }

    private suspend fun initialize(t: RpcTransport) {
        val result = VisorJson.decodeFromJsonElement<InitializeResult>(exchange(t, "initialize", initializeParams(version), INIT_MS))
        val protocol = result.protocolVersion.ifEmpty { LATEST }
        t.protocolVersion = protocol
        t.send(RpcMessage("notifications/initialized"))
        val server = result.serverInfo
        info = ServerInfo(
            name = server.title.ifEmpty { server.name },
            version = server.version,
            protocol = protocol,
            instructions = result.instructions,
            transport = t.kind,
            icons = server.icons.filter { it.src.isNotEmpty() },
            website = server.websiteUrl,
        )
    }

    private suspend fun exchange(t: RpcTransport, method: String, params: JsonElement?, timeoutMs: Long): JsonObject {
        val id = ids.incrementAndGet()
        val response = try {
            withTimeout(timeoutMs) { t.request(id, RpcMessage(method, params, id)) }
        } catch (late: TimeoutCancellationException) {
            // Tell the server to stop working on it; nothing waits for that.
            scope.launch { runSuspendCatching { t.send(RpcMessage("notifications/cancelled", CancelledParams(id, "timed out").toElement())) } }
            throw McpException(McpException.Kind.TIMEOUT, "no answer to $method in ${timeoutMs / 1000} s")
        }
        response.error?.let { throw McpException(McpException.Kind.ERROR, it.message.ifEmpty { "error ${it.code}" }) }
        return response.result as? JsonObject ?: JsonObject(emptyMap())
    }

    /** The server's own requests: a ping is answered, anything else this client never offered is refused. */
    private suspend fun inbound(message: RpcMessage): RpcMessage? {
        if (message.id == null) {
            onNotice(message)
            return null
        }
        return if (message.method == "ping") RpcMessage(message.id, result = Empty().toElement())
        else RpcMessage(message.id, error = RpcError(-32601, "Visor does not offer ${message.method.orEmpty()}"))
    }

    private fun toolOf(t: ListToolsResult.Tool): McpTool? {
        if (t.name.isEmpty()) return null
        val schema = if ("properties" in t.schema) t.schema else JsonObject(t.schema + ("properties" to JsonObject(emptyMap())))
        return McpTool(t.name, t.title.ifEmpty { t.annotations.title }, t.description, schema, t.annotations.readOnlyHint)
    }

    /** A tool's content as text: what the model can use of it, cut to a size a turn can carry. */
    private fun render(result: CallToolResult): String {
        val parts = ArrayList<String>()
        for (c in result.content) {
            when (c.type) {
                "text" -> parts += c.text
                "image", "audio" -> parts += "[${c.type}, ${c.mimeType}]"
                "resource" -> c.resource?.let { r -> parts += r.text.ifEmpty { "[resource ${r.uri}]" } }
                "resource_link" -> parts += "${c.name} ${c.uri}".trim()
            }
        }
        if (parts.isEmpty()) (result.structuredContent as? JsonObject)?.let { parts += it.toString() }
        val text = parts.joinToString("\n").ifEmpty { "Done." }
        return if (text.length > MAX_RESULT) text.take(MAX_RESULT) + "\n[cut: ${text.length - MAX_RESULT} more characters]" else text
    }

    companion object {
        const val LATEST = "2025-11-25"
        private const val INIT_MS = 12_000L
        private const val LIST_MS = 15_000L
        private const val MAX_PAGES = 20
        private const val MAX_RESULT = 16_000
        private val DROPPING = setOf(
            McpException.Kind.SESSION_GONE, McpException.Kind.UNAUTHORIZED, McpException.Kind.UNREACHABLE,
            McpException.Kind.NOT_MCP, McpException.Kind.LOCAL_NETWORK, McpException.Kind.PROTOCOL,
        )

        fun now() = System.currentTimeMillis()

        fun initializeParams(version: String): JsonElement =
            (InitializeParams(LATEST, InitializeParams.Client(name = "visor", title = "Visor", version = version))).toElement()
    }
}
