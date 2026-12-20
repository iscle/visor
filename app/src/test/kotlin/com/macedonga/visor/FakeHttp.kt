package com.macedonga.visor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler

/** Stands in for the network: every http and https connection of the test asks [answer], and fails when that is null. */
object FakeHttp {
    class Reply(val code: Int = 200, val body: ByteArray = ByteArray(0), val headers: List<Pair<String, String>> = emptyList(), val message: String = "OK") {
        constructor(json: String) : this(body = json.toByteArray())
    }
    class Request(val url: String, val method: String, val headers: Map<String, String>, val body: String)

    @Volatile
    var answer: ((Request) -> Reply)? = null

    private val handler = object : URLStreamHandler() {
        override fun openConnection(url: URL): URLConnection = Connection(url)
        override fun openConnection(url: URL, proxy: Proxy?): URLConnection = Connection(url)
    }

    // Java takes one factory for its whole life and keeps what it made, so tests before and after this one get it too.
    private val installed by lazy { URL.setURLStreamHandlerFactory { if (it == "http" || it == "https") handler else null } }

    fun install(reply: (Request) -> Reply) { installed; answer = reply }

    private class Connection(url: URL) : HttpURLConnection(url) {
        private val sent = ByteArrayOutputStream()
        private val asked = LinkedHashMap<String, String>()
        private val reply by lazy { (answer ?: throw IOException("no network in tests"))(Request(url.toString(), method, asked, sent.toString())) }
        override fun setRequestProperty(key: String, value: String) { asked[key] = value }
        override fun getOutputStream() = sent
        override fun getResponseCode(): Int = reply.code
        override fun getResponseMessage(): String = reply.message
        override fun getInputStream(): InputStream = if (reply.code >= 400) throw IOException("HTTP ${reply.code}") else reply.body.inputStream()
        override fun getErrorStream(): InputStream = reply.body.inputStream()
        override fun getHeaderFields(): Map<String?, List<String>> =
            linkedMapOf<String?, List<String>>(null to listOf("HTTP/1.1 ${reply.code}")) + reply.headers.groupBy({ it.first }, { it.second })
        override fun getHeaderField(name: String): String? = reply.headers.lastOrNull { it.first.equals(name, ignoreCase = true) }?.second
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }
}
