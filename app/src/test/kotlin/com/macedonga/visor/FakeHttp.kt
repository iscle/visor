package com.macedonga.visor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Stands in for the network: every http and https connection of the test asks [answer], and fails when that is null. */
object FakeHttp {
    class Reply(val code: Int = 200, val body: ByteArray = ByteArray(0), val headers: List<Pair<String, String>> = emptyList(), val message: String = "OK") {
        constructor(json: String) : this(body = json.toByteArray())
    }
    class Request(val url: String, val method: String, val headers: Map<String, String>, val body: String)

    @Volatile
    var answer: ((Request) -> Reply)? = null

    fun install(reply: (Request) -> Reply) {
        answer = reply
        Urls.open(::Connection)
    }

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
