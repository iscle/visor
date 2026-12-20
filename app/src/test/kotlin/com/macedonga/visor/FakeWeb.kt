package com.macedonga.visor

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Answers the app's own https requests, so none leaves the computer; what [pages] does not know is offline. */
class FakeWeb {
    class Page(val code: Int, val body: ByteArray) {
        constructor(text: String, code: Int = 200) : this(code, text.toByteArray())
    }

    private val pages = LinkedHashMap<String, (String) -> Page>()
    private val asked = ArrayList<String>()

    /** An address containing [part] is answered by [answer], which gets what was posted. */
    fun page(part: String, answer: (String) -> Page) = synchronized(this) { pages[part] = answer }

    fun offline() = synchronized(this) { pages.clear() }

    fun askedFor(part: String): Int = synchronized(this) { asked.count { part in it } }

    private fun answer(url: String, body: String): Page = synchronized(this) {
        asked += url
        pages.entries.lastOrNull { it.key in url }?.value ?: throw IOException("offline: $url")
    }.invoke(body)

    private inner class Call(url: URL) : HttpURLConnection(url) {
        private val sent = ByteArrayOutputStream()
        private val page by lazy { answer(url.toString(), sent.toString()) }
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = sent
        override fun getResponseCode() = page.code
        override fun getInputStream() = if (page.code < 400) ByteArrayInputStream(page.body) else throw IOException("${page.code}")
        override fun getErrorStream() = ByteArrayInputStream(page.body)
    }

    fun install() = apply { Urls.open(::Call) }

    fun remove() = Urls.close()
}
