package com.macedonga.visor

import java.io.IOException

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

    fun install() = apply { FakeHttp.start { r -> answer(r.url, r.body).run { FakeHttp.Reply(code, body) } } }

    fun remove() = FakeHttp.stop()
}
