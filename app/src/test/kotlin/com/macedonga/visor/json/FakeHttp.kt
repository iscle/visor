package com.macedonga.visor.json

import com.macedonga.visor.Urls
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections

/**
 * What java.net.URL reaches in these tests: every http(s) connection is answered here, and one no test expects fails.
 * OkHttp does not come through here; see [LocalServer].
 */
object FakeHttp {
    class Request(val method: String, val url: String, val headers: Map<String, String>, val body: String) {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun toString() = "$method $url"
    }

    class Reply(val code: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
        constructor(code: Int, body: String) : this(code, body.toByteArray())
    }

    val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())

    @Volatile
    private var answer: (Request) -> Reply = { throw IOException("no answer set") }

    fun start(answer: (Request) -> Reply) {
        requests.clear()
        this.answer = answer
        Urls.open(::Connection)
    }

    /** Answers in turn; a request after the last one fails. */
    fun replies(vararg reply: Reply) {
        val left = ArrayDeque(reply.toList())
        start { synchronized(left) { left.removeFirstOrNull() ?: throw IOException("no reply left for $it") } }
    }

    fun ok(vararg body: String) = replies(*body.map { Reply(200, it) }.toTypedArray())

    private class Connection(url: URL) : HttpURLConnection(url) {
        private val sent = ByteArrayOutputStream()
        private val headers = LinkedHashMap<String, String>()
        private val reply by lazy {
            val r = Request(if (method == "GET" && doOutput) "POST" else method, url.toString(), headers.toMap(), sent.toByteArray().decodeToString())
            requests += r
            answer(r)
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun setRequestProperty(key: String, value: String) { headers[key] = value }
        override fun getOutputStream() = sent
        override fun getResponseCode() = reply.code
        override fun getInputStream(): InputStream = reply.run { if (code >= 400) throw IOException("HTTP $code") else ByteArrayInputStream(body) }
        override fun getErrorStream(): InputStream? = reply.run { if (code >= 400) ByteArrayInputStream(body) else null }
        override fun getHeaderField(name: String?) = reply.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun getContentLengthLong() = reply.body.size.toLong()
    }
}
