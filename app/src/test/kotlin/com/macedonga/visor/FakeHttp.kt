package com.macedonga.visor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.http.Http
import io.ktor.client.HttpClient
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Collections
import java.util.zip.GZIPInputStream
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request as OkRequest
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer

/**
 * Stands in for the network behind the app's one HTTP client: every request of the test is answered here, and one no test
 * expects fails. Only 127.0.0.1 is really asked; see [com.macedonga.visor.json.LocalServer].
 */
object FakeHttp {
    class Request(val method: String, val url: String, val headers: Map<String, String>, val body: String) {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun toString() = "$method $url"
    }

    class Reply(
        val code: Int = 200, val body: ByteArray = ByteArray(0), val headers: List<Pair<String, String>> = emptyList(), val message: String = "OK",
    ) {
        constructor(json: String) : this(200, json)
        constructor(code: Int, body: String) : this(code, body.toByteArray())
    }

    val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())

    /** The body as the server reads it: a gzipped one unzipped. */
    private fun sent(asked: OkRequest): String {
        val bytes = Buffer().also { asked.body?.writeTo(it) }.readByteArray()
        val gzipped = asked.header("Content-Encoding").equals("gzip", ignoreCase = true)
        return (if (gzipped) GZIPInputStream(ByteArrayInputStream(bytes)).readBytes() else bytes).decodeToString()
    }

    @Volatile
    private var answer: (Request) -> Reply = OFFLINE

    fun start(answer: (Request) -> Reply) {
        requests.clear()
        this.answer = answer
        client
    }

    /** The app's client: the graph's when the test runs Visor's app, else one made the same way. Always behind the fake. */
    val client: OkHttpClient
        get() = (if (ApplicationProvider.getApplicationContext<Context>() is VisorApp) graph().httpClient() else own).also(::cover)

    /** [client] under Ktor, as the graph hands it out. */
    val ktor: HttpClient
        get() {
            client
            return if (ApplicationProvider.getApplicationContext<Context>() is VisorApp) graph().ktorClient() else ownHttp.ktor
        }

    /** [ktor] that hands a redirect back. */
    val ktorStaying: HttpClient
        get() {
            client
            return if (ApplicationProvider.getApplicationContext<Context>() is VisorApp) graph().stayingKtorClient() else ownHttp.ktorStaying
        }

    // It keeps no context, so one serves every test.
    private val ownHttp by lazy { Http(ApplicationProvider.getApplicationContext()) }
    private val own get() = ownHttp.client

    /**
     * Puts the fake behind [client], the one a graph hands out, in place: what Hilt handed out before the test began is
     * this same client. Each new graph has its own, so [graph] covers each.
     */
    fun cover(client: OkHttpClient) {
        if (Answers !in client.interceptors) {
            OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }.set(client, client.interceptors + Answers)
        }
    }

    fun stop() = start(OFFLINE)

    /** Answers in turn; a request after the last one fails. */
    fun replies(vararg reply: Reply) {
        val left = ArrayDeque(reply.toList())
        start { synchronized(left) { left.removeFirstOrNull() ?: throw IOException("no reply left for $it") } }
    }

    fun ok(vararg body: String) = replies(*body.map { Reply(200, it) }.toTypedArray())

    private object Answers : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val asked = chain.request()
            if (asked.url.host == "127.0.0.1") return chain.proceed(asked)
            val request = Request(asked.method, asked.url.toString(), asked.headers.toMap(), sent(asked))
            requests += request
            val reply = answer(request)
            return Response.Builder().request(asked).protocol(Protocol.HTTP_1_1).code(reply.code).message(reply.message)
                .apply { for ((name, value) in reply.headers) addHeader(name, value) }
                .body(Body(reply)).build()
        }
    }

    /** As long as the reply's headers say, which may be nothing. */
    private class Body(private val reply: Reply) : ResponseBody() {
        private val source = Buffer().write(reply.body)
        override fun contentType(): MediaType? = null
        override fun contentLength() = reply.headers.lastOrNull { it.first == "Content-Length" }?.second?.toLong() ?: -1
        override fun source() = source
    }
}

private val OFFLINE: (FakeHttp.Request) -> FakeHttp.Reply = { throw IOException("no web in tests: $it") }
