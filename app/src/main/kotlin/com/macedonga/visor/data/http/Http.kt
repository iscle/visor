package com.macedonga.visor.data.http

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.util.AttributeKey
import java.io.IOException
import java.net.MalformedURLException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSource
import okio.buffer

/** The app's one HTTP client. Others are made from it with newBuilder(), so they share its connections and threads. */
@Singleton
class Http @Inject constructor(@ApplicationContext private val context: Context) {
    val client: OkHttpClient = OkHttpClient.Builder()
        // No redirect between https and http, where a key would go out in the clear.
        .followSslRedirects(false)
        // A long question or photo takes the time the network needs.
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        // Whoever made the request, its body is [Bytes], so the rule below holds for Ktor's too; Ktor's stand-in agent
        // goes, for OkHttp's own.
        .addInterceptor { chain -> chain.proceed(chain.request().withBytes().withoutKtorAgent()) }
        // Before OkHttp looks at the answer, and so whether to follow it.
        .addNetworkInterceptor { chain -> chain.proceed(chain.request()).also { (chain.request().body as? Bytes)?.answered = true } }
        .build()

    /**
     * [client] under Ktor's API: OkHttp alone follows redirects, by its rules above; Android's user agent unless a
     * request names one; and an answer is never an error by itself. Never closed: that would stop [client]'s threads.
     */
    val ktor: HttpClient = ktorOver(follow = true)

    /** [ktor] that hands a redirect back rather than follow it: for a key that goes only where the wearer typed. */
    val ktorStaying: HttpClient = ktorOver(follow = false)

    private fun ktorOver(follow: Boolean) = HttpClient(OkHttp) {
        engine {
            preconfigured = client
            // The engine turns OkHttp's own off, for Ktor's; back as [client] has them, unless staying.
            config {
                followRedirects(follow && client.followRedirects)
                followSslRedirects(follow && client.followSslRedirects)
            }
        }
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout)
        install(ANDROID_AGENT)
    }

    /** Lets go of idle connections when the phone changes network: one may hang on a Wi-Fi that lost its internet. */
    fun followNetwork() {
        context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = client.connectionPool.evictAll()
        })
    }
}

/** This client with these timeouts: to connect, and between two reads. */
fun OkHttpClient.within(connectMs: Long, readMs: Long): OkHttpClient =
    newBuilder().connectTimeout(connectMs, TimeUnit.MILLISECONDS).readTimeout(readMs, TimeUnit.MILLISECONDS).build()

/**
 * A call under Android's own user agent, unless [headers] name one; a [body] is a form unless they say otherwise.
 * An [url] that is no web address throws an [IOException].
 */
fun OkHttpClient.call(
    url: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null, method: String = if (body == null) "GET" else "POST",
): Call = newCall(request(url, headers, body, method))

/** The body of a 200 answer to a GET of [url], with these [headers], waiting [timeoutMs] each to connect and to read; throws on any other. */
suspend fun OkHttpClient.fetchText(url: String, timeoutMs: Int, headers: Map<String, String> = emptyMap()): String =
    within(timeoutMs.toLong(), timeoutMs.toLong()).call(url, headers).read {
        if (it.code != 200) throw IOException("${it.request.url.host} answered ${it.code}")
        it.text()
    }

private fun request(url: String, headers: Map<String, String>, body: ByteArray?, method: String): Request {
    val address = url.toHttpUrlOrNull() ?: throw MalformedURLException("not a web address")
    val all = Headers.Builder()
    androidAgent()?.let { all["User-Agent"] = it }
    for ((name, given) in headers) {
        val value = given.trim()
        // OkHttp's own check would also refuse what is not ASCII, such as an accent in a key typed wrong.
        require(value.none { it < ' ' && it != '\t' || it == '\u007f' }) { "a control character in $name" }
        all.removeAll(name).addUnsafeNonAscii(name, value)
    }
    return Request.Builder().url(address).headers(all.build()).method(method, body?.let { Bytes(it, FORM.takeIf { all["Content-Type"] == null }) }).build()
}

/** Android's user agent on a request that names none, and no Accept that Ktor adds of its own: as OkHttp sent them. */
private val ANDROID_AGENT = createClientPlugin("AndroidAgent") {
    val ownAccept = AttributeKey<Boolean>("OwnAccept")
    onRequest { request, _ ->
        val agent = androidAgent()
        if (agent != null && HttpHeaders.UserAgent !in request.headers) request.headers[HttpHeaders.UserAgent] = agent
        request.attributes.put(ownAccept, HttpHeaders.Accept in request.headers)
    }
    on(SendingRequest) { request, _ ->
        if (!request.attributes[ownAccept]) request.headers.remove(HttpHeaders.Accept)
    }
}

/** Android's own user agent, with what a header cannot carry as `?`; none on a JVM that sets none. */
private fun androidAgent(): String? = System.getProperty("http.agent")?.replace(NOT_ASCII, "?")

private val NOT_ASCII = Regex("[^ -~]")
private val FORM = "application/x-www-form-urlencoded".toMediaType()

/**
 * [bytes] of a [type] the headers do not say. Sent again when a kept connection turns out to be dead, but not once
 * [answered]: a 307 or 308 does not take a question and its key elsewhere.
 */
private class Bytes(private val bytes: ByteArray, private val type: MediaType?) : RequestBody() {
    @Volatile var answered = false

    override fun contentType() = type
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = answered
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
}

/** This request with its body as [Bytes]; one that is already, streams or is sent once is left as it is. */
private fun Request.withBytes(): Request {
    val given = body ?: return this
    if (given is Bytes || given.isDuplex() || given.isOneShot()) return this
    val bytes = Buffer().also(given::writeTo).readByteArray()
    return newBuilder().method(method, Bytes(bytes, given.contentType())).build()
}

private fun Request.withoutKtorAgent(): Request =
    if (header("User-Agent") == KTOR_AGENT) newBuilder().removeHeader("User-Agent").build() else this

// What Ktor's engine names a request that names no agent.
private const val KTOR_AGENT = "ktor-client"

/** Runs the call, cancelled for real with the coroutine; [take] gets the response, which is closed after. */
suspend fun <T> Call.read(take: suspend (Response) -> T): T = coroutineScope {
    val call = this@read
    // Unconfined: there before the call starts, and cancelled without waiting for a thread.
    val watcher = launch(Dispatchers.Unconfined) { try { awaitCancellation() } finally { call.cancel() } }
    try {
        withContext(Dispatchers.IO) { call.execute().use { take(it) } }
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        throw error
    } finally {
        watcher.cancel()
    }
}

/** The body as UTF-8, whatever it says it is; a redirect not followed has none worth showing. */
fun Response.text(): String = if (code in 300..399) "" else body.bytes().decodeToString()

/** The body's Server-Sent Events, each as its name and data; reading stops when [onEvent] says false. */
fun Response.readEvents(onEvent: (event: String, data: String) -> Boolean) {
    // OkHttp drops an event with no empty line after it, and some servers leave out the last one.
    val ended = object : ForwardingSource(body.source()) {
        private var over = false
        override fun read(sink: Buffer, byteCount: Long): Long {
            val n = super.read(sink, byteCount)
            if (n >= 0 || over) return n
            over = true
            sink.writeUtf8("\n\n")
            return 2
        }
    }.buffer()
    var stopped = false
    var failure: Throwable? = null
    EventSources.processResponse(
        newBuilder().body(ended.asResponseBody(EVENT_STREAM)).build(),
        object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (onEvent(type.orEmpty().ifEmpty { "message" }, data)) return
                stopped = true
                eventSource.cancel()
            }

            // Stopping early comes here too.
            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (!stopped) failure = t
            }
        },
    )
    failure?.let { throw it }
}

private val EVENT_STREAM = "text/event-stream".toMediaType()
