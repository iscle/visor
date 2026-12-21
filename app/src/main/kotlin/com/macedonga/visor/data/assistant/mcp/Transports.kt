package com.macedonga.visor.data.assistant.mcp

import com.macedonga.visor.data.assistant.api.RpcMessage
import com.macedonga.visor.data.assistant.api.errorMessage
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.readEvents
import com.macedonga.visor.domain.model.assistant.McpException
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal val JSON = "application/json".toMediaType()

/** [Call.read], with an I/O failure as an [McpException]. */
internal suspend fun <T> Call.fetch(take: (Response) -> T): T = try {
    read { take(it) }
} catch (error: IOException) {
    throw error.asMcp()
}

/** An I/O failure in the words of [McpException]. */
internal fun IOException.asMcp(): McpException = when {
    this is McpException -> this
    // Android 16's local network protection refuses the connect with EPERM.
    "EPERM" in message.orEmpty() || message.orEmpty().contains("permission denied", ignoreCase = true) ->
        McpException(McpException.Kind.LOCAL_NETWORK, "Android refused the local network", cause = this)
    this is InterruptedIOException -> McpException(McpException.Kind.TIMEOUT, "the server took too long", cause = this)
    this is UnknownHostException -> McpException(McpException.Kind.UNREACHABLE, "no such address (${message.orEmpty()})", cause = this)
    this is ConnectException || this is NoRouteToHostException -> McpException(McpException.Kind.UNREACHABLE, "nothing answers there", cause = this)
    this is SSLException -> McpException(McpException.Kind.UNREACHABLE, "secure connection failed: ${message.orEmpty()}", cause = this)
    else -> McpException(McpException.Kind.UNREACHABLE, message ?: javaClass.simpleName, cause = this)
}

/** Fails with the right [McpException] unless the status is a success. */
internal fun Response.requireSuccess(session: Boolean) {
    if (isSuccessful) return
    val body = runCatching { peekBody(4096).string() }.getOrDefault("")
    val said = (body.errorMessage() ?: OAuthError.of(body)?.let { it.description.ifEmpty { it.error } })?.takeIf { it.isNotBlank() } ?: body.take(160).takeIf { it.isNotBlank() && !it.trimStart().startsWith("<") }
    val detail = "HTTP $code" + (said?.let { ": $it" } ?: "")
    throw when (code) {
        401 -> McpException(McpException.Kind.UNAUTHORIZED, detail, challenge = header("WWW-Authenticate"))
        403 -> McpException(McpException.Kind.FORBIDDEN, detail)
        404 -> McpException(if (session) McpException.Kind.SESSION_GONE else McpException.Kind.NOT_MCP, detail)
        405, 406, 415 -> McpException(McpException.Kind.NOT_MCP, detail)
        408, 504 -> McpException(McpException.Kind.TIMEOUT, detail)
        else -> McpException(McpException.Kind.PROTOCOL, detail)
    }
}

/** One JSON-RPC message or a batch of them, as a list; anything else is no messages. */
internal fun String.rpcMessages(): List<RpcMessage> = runCatching {
    if (this@rpcMessages.trimStart().startsWith("[")) VisorJson.decodeFromString(LooseList(RpcMessage.serializer()), this@rpcMessages) else listOf(VisorJson.decodeFromString<RpcMessage>(this@rpcMessages))
}.getOrDefault(emptyList())

/** How the messages go back and forth. Server requests and notifications go to the session's handler. */
internal interface RpcTransport {
    val kind: Transport
    val alive: Boolean
    var protocolVersion: String?

    /** Sends request [id] and returns the server's response to it, result or error. */
    suspend fun request(id: Long, message: RpcMessage): RpcMessage

    /** Sends a notification, or the response to a server's request. */
    suspend fun send(message: RpcMessage)

    fun close()
}

/** What answers a server's own requests and takes its notifications: a response to send, or null. */
internal typealias Inbound = suspend (RpcMessage) -> RpcMessage?

/**
 * The Streamable HTTP transport: each message is a POST, answered with JSON or with an event stream that carries the
 * response and whatever the server says on the way.
 */
internal class StreamableHttp(
    private val url: HttpUrl,
    private val http: OkHttpClient,
    private val headers: suspend () -> Map<String, String>,
    private val inbound: Inbound,
) : RpcTransport {
    override val kind = Transport.STREAMABLE

    @Volatile
    private var session: String? = null

    @Volatile
    override var protocolVersion: String? = null

    @Volatile
    private var closed = false

    // The credentials last sent, for the DELETE that ends the session.
    @Volatile
    private var lastHeaders: Map<String, String> = emptyMap()

    override val alive: Boolean get() = !closed

    private suspend fun post(message: RpcMessage): Request = Request.Builder().url(url)
        .post(VisorJson.encodeToString(message).toRequestBody(JSON))
        .header("Accept", "application/json, text/event-stream")
        .apply {
            session?.let { header("Mcp-Session-Id", it) }
            protocolVersion?.let { header("MCP-Protocol-Version", it) }
            headers().also { lastHeaders = it }.forEach { (k, v) -> header(k, v) }
        }
        .build()

    override suspend fun request(id: Long, message: RpcMessage): RpcMessage = coroutineScope {
        // The server's own messages on the way are answered while the stream is still being read.
        val aside = Channel<RpcMessage>(Channel.UNLIMITED)
        val handler = launch { for (m in aside) inbound(m)?.let { runSuspendCatching { send(it) } } }
        try {
            val sent = session != null
            http.newCall(post(message)).fetch { response ->
                response.requireSuccess(sent)
                response.header("Mcp-Session-Id")?.let { session = it }
                val type = response.body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
                var reply: RpcMessage? = null
                when (type) {
                    "text/event-stream" -> response.readEvents { _, data ->
                        for (m in data.rpcMessages()) if (m.isResponseTo(id)) reply = m else aside.trySend(m)
                        reply == null
                    }
                    "application/json" -> for (m in response.body.string().rpcMessages()) if (m.isResponseTo(id)) reply = m else aside.trySend(m)
                    else -> throw McpException(McpException.Kind.NOT_MCP, "the server answered with ${type.ifEmpty { "nothing" }}, not JSON")
                }
                reply ?: throw McpException(McpException.Kind.PROTOCOL, "the server ended its answer without a result")
            }
        } finally {
            aside.close()
            handler.join()
        }
    }

    override suspend fun send(message: RpcMessage) {
        val sent = session != null
        http.newCall(post(message)).fetch { it.requireSuccess(sent) }
    }

    override fun close() {
        if (closed) return
        closed = true
        // Ending the session is a courtesy: nothing waits for it.
        val id = session ?: return
        val request = Request.Builder().url(url).delete().header("Mcp-Session-Id", id)
            .apply {
                protocolVersion?.let { header("MCP-Protocol-Version", it) }
                lastHeaders.forEach { (k, v) -> header(k, v) }
            }.build()
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }
}

/**
 * The older HTTP+SSE transport (2024-11-05): one long GET whose first event names where to POST, and every response
 * coming back on that stream.
 */
internal class LegacySse(
    private val url: HttpUrl,
    private val http: OkHttpClient,
    private val stream: OkHttpClient,
    private val headers: suspend () -> Map<String, String>,
    private val inbound: Inbound,
    parent: CoroutineScope,
) : RpcTransport {
    override val kind = Transport.SSE

    @Volatile
    override var protocolVersion: String? = null

    @Volatile
    private var closed = false

    override val alive: Boolean get() = !closed

    private val job = Job(parent.coroutineContext[Job])
    // On the parent's dispatcher: DefaultMcpRepository's scope is already for blocking work.
    private val scope = CoroutineScope(parent.coroutineContext + job)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<RpcMessage>>()
    private val aside = Channel<RpcMessage>(Channel.UNLIMITED)
    private var endpoint: HttpUrl? = null
    private var call: Call? = null

    /** Opens the stream and waits for the endpoint event. */
    suspend fun open() {
        val ready = CompletableDeferred<HttpUrl>()
        val request = Request.Builder().url(url).get().header("Accept", "text/event-stream")
            .apply { headers().forEach { (k, v) -> header(k, v) } }.build()
        val c = stream.newCall(request)
        call = c
        scope.launch { for (m in aside) inbound(m)?.let { runSuspendCatching { send(it) } } }
        scope.launch {
            var why: McpException = McpException(McpException.Kind.UNREACHABLE, "the server closed its event stream")
            try {
                c.execute().use { response ->
                    response.requireSuccess(false)
                    val type = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
                    if (type != "text/event-stream") throw McpException(McpException.Kind.NOT_MCP, "the server answered with ${type ?: "nothing"}, not an event stream")
                    response.readEvents { event, data ->
                        if (event == "endpoint") {
                            url.resolve(data.trim())?.let(ready::complete)
                        } else {
                            for (m in data.rpcMessages()) {
                                if (m.method != null) aside.trySend(m) else m.idText?.let { pending.remove(it) }?.complete(m)
                            }
                        }
                        !closed
                    }
                }
            } catch (error: IOException) {
                why = error.asMcp()
            } finally {
                closed = true
                ready.completeExceptionally(why)
                pending.values.forEach { it.completeExceptionally(why) }
                pending.clear()
            }
        }
        endpoint = withTimeoutOrNull(OPEN_MS) { ready.await() }
            ?: throw McpException(McpException.Kind.NOT_MCP, "the event stream never said where to send messages").also { close() }
    }

    private suspend fun postTo(message: RpcMessage) {
        val to = endpoint ?: throw McpException(McpException.Kind.PROTOCOL, "not open")
        val request = Request.Builder().url(to).post(VisorJson.encodeToString(message).toRequestBody(JSON))
            .apply { headers().forEach { (k, v) -> header(k, v) } }.build()
        http.newCall(request).fetch { it.requireSuccess(false) }
    }

    override suspend fun request(id: Long, message: RpcMessage): RpcMessage {
        val answer = CompletableDeferred<RpcMessage>()
        pending[id.toString()] = answer
        try {
            postTo(message)
            return answer.await()
        } finally {
            pending.remove(id.toString())
        }
    }

    override suspend fun send(message: RpcMessage) = postTo(message)

    override fun close() {
        closed = true
        call?.cancel()
        aside.close()
        job.cancel()
    }

    private companion object {
        const val OPEN_MS = 10_000L
    }
}
