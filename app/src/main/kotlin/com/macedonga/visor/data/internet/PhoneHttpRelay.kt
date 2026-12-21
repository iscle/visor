package com.macedonga.visor.data.internet

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.within
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.proto.meta.internetproxy.remote.protobuf.HttpRequest
import com.macedonga.visor.data.proto.meta.internetproxy.remote.protobuf.httpHeader
import com.macedonga.visor.data.proto.meta.internetproxy.remote.protobuf.httpResponse
import com.macedonga.visor.domain.model.log.RequestSource
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * svc41111, internet_proxy_remote, HTTP relay: the Display sends an HttpRequest (type 8) on a channel of its own, then a
 * streamed request's body in pieces (9) and its end (10). The phone answers on that channel with an HttpResponse
 * (11), the body in pieces (12), then the end, an HttpResponse with only an error (13). A request that fails before its
 * response gets only the end.
 */
@Singleton
class PhoneHttpRelay @Inject constructor(
    private val requests: RequestLog,
    private val log: EventLog,
    private val http: OkHttpClient,
) {
    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            log.add("Internet: a request failed: $e")
        })

    // Requests whose body the Display streams after them, by channel.
    private val streaming = ConcurrentHashMap<Int, Streamed>()

    fun handle(message: DataXMessage, connection: DataXConnection) {
        val channel = message.info.channelId
        when (message.info.messageType) {
            MT_REQUEST -> {
                val request = runCatching { HttpRequest.parseFrom(message.payload) }.getOrElse {
                    scope.launch { failed(channel, connection) }
                    return
                }
                // Only a streamed request has a body; any other is served at once, as the Meta app does.
                if (request.streamRequestBody) streaming[channel] =
                    Streamed(request, connection, ByteArrayOutputStream())
                else scope.launch { serve(channel, request, null, connection) }
            }

            MT_REQUEST_BODY -> streaming[channel]?.body?.write(message.payload)
            // The end may carry the body's last bytes.
            MT_REQUEST_END -> streaming.remove(channel)?.let {
                it.body.write(message.payload)
                scope.launch { serve(channel, it.request, it.body.toByteArray(), it.mux) }
            }
        }
    }

    fun forget(channel: Int) {
        streaming.remove(channel)
    }

    fun clear() = streaming.clear()

    private suspend fun serve(
        channel: Int,
        request: HttpRequest,
        body: ByteArray?,
        mux: DataXConnection
    ) {
        val method = request.method.ifEmpty { "GET" }
        val id = requests.start(request.url, RequestSource.TUNNEL, method)
        val reply = DataXConnection.mirror(channel)
        try {
            // HTTP/2 would leave out the words after the status and write every header's name in small letters.
            val client = http.within(CONNECT_MS, READ_MS).newBuilder()
                .protocols(listOf(Protocol.HTTP_1_1)).followRedirects(!request.disableRedirects)
                .build()
            asked(client, request, method, body).read { response ->
                mux.send(reply, head(response), messageType = MT_RESPONSE)
                var sent = 0L
                val input = response.body.byteStream()
                val buffer = ByteArray(CHUNK)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    mux.send(reply, buffer.copyOf(n), messageType = MT_BODY)
                    sent += n
                }
                mux.send(reply, httpResponse { error = END_OK }.toByteArray(), messageType = MT_END)
                requests.finish(
                    id,
                    "HTTP ${response.code}",
                    failed = response.code >= 400,
                    bytes = sent
                )
            }
        } catch (e: Exception) {
            requests.finish(id, "failed: ${e.message}", failed = true)
            failed(channel, mux)
        }
    }

    /** The end of a request the phone could not serve, so the Display stops waiting. */
    private suspend fun failed(channel: Int, mux: DataXConnection) {
        runCatching {
            mux.send(
                DataXConnection.mirror(channel),
                httpResponse { error = END_FAILED }.toByteArray(),
                messageType = MT_END
            )
        }
    }

    private fun asked(client: OkHttpClient, request: HttpRequest, method: String, body: ByteArray?): Call {
        require(method in METHODS) { "no such method: $method" }
        // What has a body is no GET; what must have one gets an empty one.
        val sent = if (body != null && method == "GET") "POST" else method
        return client.call(
            request.url,
            request.headersList.associate { it.key to it.value },
            body ?: ByteArray(0).takeIf { method in WITH_BODY },
            sent
        )
    }

    private fun head(response: Response): ByteArray = httpResponse {
        statusCode = response.code
        statusMessage = response.message
        for (name in response.headers.names()) for (value in response.headers.values(name)) headers += httpHeader {
            this.key = name
            this.value = value
        }
    }.toByteArray()

    private class Streamed(
        val request: HttpRequest,
        val mux: DataXConnection,
        val body: ByteArrayOutputStream
    )

    companion object {
        private const val MT_REQUEST = 8
        private const val MT_REQUEST_BODY = 9
        private const val MT_REQUEST_END = 10
        private const val MT_RESPONSE = 11
        private const val MT_BODY = 12
        private const val MT_END = 13

        // HttpResponse.error in the end: the response came whole, or the request failed.
        private const val END_OK = 4096
        private const val END_FAILED = 4097

        // The chunk size the data fetcher uses by default, which the Display already reads.
        private const val CHUNK = 1024
        private const val CONNECT_MS = 10_000L
        private const val READ_MS = 30_000L
        private val WITH_BODY = setOf("POST", "PUT", "PATCH")
        private val METHODS = WITH_BODY + setOf("GET", "HEAD", "OPTIONS", "DELETE", "TRACE")
    }
}
