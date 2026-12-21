package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.assistant.CloudSpeech
import com.macedonga.visor.data.assistant.ModelList
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.fetchText
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.readEvents
import com.macedonga.visor.data.http.send
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.http.within
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.internet.PhoneHttpRelay
import com.macedonga.visor.data.language.PackDownload
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.settings.PackOffer
import com.macedonga.visor.json.LocalServer
import com.macedonga.visor.json.LocalServer.Reply
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What goes over the wire to a real server: requests as Android's HttpURLConnection sent them, the relays and event streams. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HttpTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }
    private val gone = CountDownLatch(1)
    private var answer: (LocalServer.Request) -> Reply = { Reply(404) }
    private val server = LocalServer { answer(it) }
    private val agent = System.getProperty("http.agent")

    @Before fun agent() { System.setProperty("http.agent", "Dalvik/2.1.0 (Linux; Ph\u00f6ne)") }

    @After fun tearDown() {
        if (agent == null) System.clearProperty("http.agent") else System.setProperty("http.agent", agent)
        FakeHttp.stop()
        server.close()
    }

    /** Keeps writing [line] until the other side hangs up. */
    private fun OutputStream.until(line: String) = try {
        while (true) { write(line.toByteArray()); flush(); Thread.sleep(10) }
    } catch (_: IOException) {
        gone.countDown()
    }

    private fun hungUp() = assertTrue("the connection is still open", gone.await(10, TimeUnit.SECONDS))

    // --- Requests ---

    @Test fun `a request as Android sent it`() = runBlocking {
        answer = { Reply(body = "ok") }
        suspend fun send(headers: Map<String, String>, body: String?) =
            FakeHttp.client.call(server.url, headers, body?.toByteArray()).read { it.body.bytes().decodeToString() }.let { server.requests.last() }
        send(emptyMap(), null).run {
            assertEquals("GET /", toString())
            assertEquals("Dalvik/2.1.0 (Linux; Ph?ne)", header("User-Agent"))
            assertNull(header("Content-Type"))
        }
        send(mapOf("user-agent" to "Visor", "content-type" to "application/json", "X-Key" to "caf\u00e9"), "{}").run {
            assertEquals(listOf("POST /", "{}", "Visor", "application/json", "2"), listOf(toString(), body, header("User-Agent"), header("Content-Type"), header("Content-Length")))
            assertEquals("UTF-8, as Android sends it", "caf\u00e9", header("X-Key")!!.toByteArray(Charsets.ISO_8859_1).decodeToString())
        }
        assertEquals("application/x-www-form-urlencoded", send(emptyMap(), "a=1").header("Content-Type"))
        assertTrue(runCatching { FakeHttp.client.call(server.url, mapOf("X-Key" to "a\r\nX-B: 1")).request() }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `a question on a dead connection is sent again, an answered one is not`() = runBlocking {
        suspend fun post() = FakeHttp.client.call(server.url, body = "q".toByteArray()).read { it.code }
        answer = { Reply() }
        assertEquals(200, post())
        // The second question finds the connection closing.
        answer = { if (server.requests.size == 2) throw IOException() else Reply() }
        assertEquals(200, post())
        assertEquals(listOf("q", "q", "q"), server.requests.map { it.body })
        for ((code, header) in listOf(307 to "Location", 308 to "Location", 503 to "Retry-After")) {
            answer = { Reply(code, headers = listOf(header to if (code == 503) "0" else "/else")) }
            server.requests.clear()
            assertEquals(code to 1, post() to server.requests.size)
        }
    }

    @Test fun `a Ktor request as Android sent it`() = runBlocking {
        answer = { Reply(body = "ok") }
        suspend fun send(headers: Map<String, String>, body: String?) =
            FakeHttp.ktor.send(server.url, 1_000, 1_000, headers, body?.toByteArray()).text().let { server.requests.last() }
        send(emptyMap(), null).run {
            assertEquals("GET /", toString())
            assertEquals("Dalvik/2.1.0 (Linux; Ph?ne)", header("User-Agent"))
            assertNull(header("Content-Type"))
        }
        send(mapOf("user-agent" to "Visor", "content-type" to "application/json", "X-Key" to " k\t1\r\n"), "{}").run {
            assertEquals(listOf("POST /", "{}", "Visor", "application/json", "2", "k\t1"), listOf(toString(), body, header("User-Agent"), header("Content-Type"), header("Content-Length"), header("X-Key")))
        }
        assertEquals("application/x-www-form-urlencoded", send(emptyMap(), "a=1").header("Content-Type"))
        assertTrue(runCatching { send(mapOf("X-Key" to "a\r\nX-B: 1"), null) }.exceptionOrNull() is IllegalArgumentException)
        // Sent, OkHttp would refuse it with an error no caller expects.
        assertTrue(runCatching { send(mapOf("X-Key" to "caf\u00e9"), null) }.exceptionOrNull() is IOException)
        for (bad in listOf("", "nonsense", "ftp://a.b", "http://", "http://a b/")) {
            assertTrue(bad, runCatching { FakeHttp.ktor.send(bad, 1_000, 1_000) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun `a Ktor question is sent again on a dead connection, and not where a redirect points`() = runBlocking {
        suspend fun post() = FakeHttp.ktor.send(server.url, 1_000, 1_000, body = "q".toByteArray()).status.value
        answer = { Reply() }
        assertEquals(200, post())
        answer = { if (server.requests.size == 2) throw IOException() else Reply() }
        assertEquals(200, post())
        assertEquals(listOf("q", "q", "q"), server.requests.map { it.body })
        for ((code, header) in listOf(307 to "Location", 308 to "Location", 503 to "Retry-After")) {
            answer = { Reply(code, headers = listOf(header to if (code == 503) "0" else "/else")) }
            server.requests.clear()
            assertEquals(code to 1, post() to server.requests.size)
        }
        // A GET follows, as OkHttp does.
        answer = { if (it.path == "/a") Reply(302, headers = listOf("Location" to "/b")) else Reply(body = it.path) }
        assertEquals("/b", FakeHttp.ktor.send(server.url + "/a", 1_000, 1_000).text())
    }

    @Test fun `Ktor answers are not errors, and a cancelled one is gone`() = runBlocking {
        answer = { Reply(500, "no") }
        assertEquals(500 to "no", FakeHttp.ktor.send(server.url, 1_000, 1_000).let { it.status.value to it.text() })
        assertTrue(runCatching { FakeHttp.ktor.fetchText(server.url, 1_000) }.exceptionOrNull() is IOException)
        answer = { Reply(body = "late").also { Thread.sleep(5_000) } }
        val asking = launch(Dispatchers.IO) { FakeHttp.ktor.send(server.url, 1_000, 10_000) }
        while (server.requests.size < 3) Thread.sleep(10)
        withTimeout(2_000) { asking.cancelAndJoin() }
    }

    @Test fun `a header's loose ends are cut off`() =
        assertEquals("a\tb", FakeHttp.client.call(server.url, mapOf("X-Key" to " a\tb\r\n")).request().header("X-Key"))

    @Test fun `every client shares the connections`() {
        val other = FakeHttp.client.within(1, 2)
        assertSame(FakeHttp.client.connectionPool, other.connectionPool)
        assertSame(FakeHttp.client.dispatcher, other.dispatcher)
        assertEquals(listOf(1, 2, 0, 0), other.run { listOf(connectTimeoutMillis, readTimeoutMillis, writeTimeoutMillis, callTimeoutMillis) })
    }

    @Test fun `an address typed wrong is an error like any other`() = runBlocking {
        for (bad in listOf("", "nonsense", "ftp://a.b", "http://", "http://a b/")) {
            assertTrue(bad, runCatching { FakeHttp.client.call(bad).request() }.exceptionOrNull() is IOException)
        }
        assertEquals(emptyList<String>(), CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).voices(AssistantConfig(ttsBaseUrl = "my server", ttsModel = "m")))
        assertTrue(runCatching { ModelList(FakeHttp.ktor).list(AssistantConfig(provider = Provider.OPENAI_COMPATIBLE, baseUrl = "my server")) }.exceptionOrNull() is IOException)
    }

    @Test fun `the speech key does not follow a redirect`() = runBlocking {
        answer = { if (it.path.startsWith("/v1")) Reply(302, headers = listOf("Location" to "/else")) else Reply(body = """{"voices":["a"]}""") }
        assertEquals(emptyList<String>(), CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).voices(AssistantConfig(ttsBaseUrl = server.url + "/v1", ttsModel = "m", ttsApiKey = "k")))
        assertEquals(listOf("GET /v1/audio/voices?model=m"), server.requests.map { it.toString() })
        assertEquals("Bearer k", server.requests[0].header("Authorization"))
    }

    @Test fun `a download goes on where it stopped`() = runBlocking {
        val file = File(app.cacheDir, "pack.zip")
        File(file.path + ".part").writeText("abc")
        answer = { Reply(206, "def") }
        PackDownload(FakeHttp.ktor, ioDispatcher = Dispatchers.IO).fetch(PackOffer("f", "r", "1", server.url + "/p", 6, ""), file, 0) {}
        assertEquals("abcdef" to "bytes=3-", file.readText() to server.requests.single().header("Range"))
    }

    // --- The relays to the glasses ---

    private class Relayed(val status: Long, val message: String, val headers: List<Pair<String, String>>, val body: String, val end: Long)

    private fun field(b: Map<Int, List<Any>>, f: Int) = (b[f]?.single() as? ByteArray)?.decodeToString().orEmpty()

    /** What the Display gets for a request of [method] to [url], whose [body] it streams when there is one. */
    private suspend fun Line.relay(url: String, method: String = "", body: String? = null, headers: List<Pair<String, String>> = emptyList(), stay: Boolean = false): Relayed {
        val relay = PhoneHttpRelay(DefaultRequestLogRepository(), log, FakeHttp.client, testScopes())
        val asked = Pb.text(2, url) + headers.fold(ByteArray(0)) { all, (k, v) -> all + Pb.bytes(5, Pb.text(1, k) + Pb.text(2, v)) } +
            Pb.int(6, if (body == null) 0 else 1) + Pb.text(7, method) + Pb.int(8, if (stay) 1 else 0)
        relay.handle(message(0x8001, 41111, 8, asked), mux)
        if (body != null) relay.handle(message(0x8001, 41111, 10, body.toByteArray()), mux)
        var head = emptyMap<Int, List<Any>>()
        val got = ByteArrayOutputStream()
        while (true) {
            val m = next()
            when (m.type ?: 12) {
                11 -> head = Pb.read(m.payload)
                13 -> return Relayed(
                    head[1]?.single() as Long? ?: 0, field(head, 2),
                    head[3].orEmpty().map { h -> Pb.read(h as ByteArray).let { field(it, 1) to field(it, 2) } }, got.toString(), Pb.read(m.payload)[4]!!.single() as Long,
                )
                else -> got.write(m.payload)
            }
        }
    }

    @Test fun `the relay follows a redirect, or hands it on`() = lineTest { line ->
        answer = { if (it.path == "/a") Reply(302, "moved", headers = listOf("Location" to "/b")) else Reply(body = it.method) }
        line.relay(server.url + "/a").run { assertEquals(listOf(200L, "GET", 4096L), listOf(status, body, end)) }
        line.relay(server.url + "/a", stay = true).run {
            assertEquals(listOf(302L, "moved", 4096L), listOf(status, body, end))
            assertTrue(headers.toString(), "Location" to "/b" in headers)
        }
        // A form that is answered with a redirect goes on as a GET, without its body.
        line.relay(server.url + "/a", "POST", "x=1").run { assertEquals(200L to "GET", status to body) }
        // Never from http to https, and no body a second time.
        answer = { Reply(302, headers = listOf("Location" to "https://127.0.0.1:1/")) }
        assertEquals(302L, line.relay(server.url).status)
        answer = { if (it.path == "/a") Reply(307, headers = listOf("Location" to "/b")) else Reply(body = it.method) }
        assertEquals(307L, line.relay(server.url + "/a", "POST", "x=1").status)
        assertEquals(200L, line.relay(server.url + "/a").status)
    }

    @Test fun `the relay hands on headers and errors as they came`() = lineTest { line ->
        answer = { Reply(418, "short and stout", "text/plain", listOf("X-Tea" to "1", "Set-Cookie" to "a=1", "x-tea" to "2", "Set-Cookie" to "b=2")) }
        line.relay(server.url, headers = listOf("X-A" to "1", "x-a" to "2", "User-Agent" to "Display")).run {
            assertEquals(listOf(418L, "X", "short and stout", 4096L), listOf(status, message, body, end))
            assertEquals(
                listOf("Content-Length" to "15", "Content-Type" to "text/plain", "Set-Cookie" to "a=1", "Set-Cookie" to "b=2", "X-Tea" to "1", "X-Tea" to "2"), headers,
            )
        }
        server.requests.single().run { assertEquals(listOf("2", "Display"), listOf(header("X-A"), header("User-Agent"))) }
    }

    @Test fun `the relay's methods, with a body and without`() = lineTest { line ->
        answer = { Reply(body = "${it.method} ${it.header("Content-Length")} ${it.header("Content-Type")} ${it.body}") }
        assertEquals("POST 0 application/x-www-form-urlencoded ", line.relay(server.url, "POST").body)
        assertEquals("PUT 0 application/x-www-form-urlencoded ", line.relay(server.url, "PUT").body)
        assertEquals("PATCH 3 a/b x=1", line.relay(server.url, "PATCH", "x=1", listOf("content-type" to "a/b")).body)
        assertEquals("DELETE null null ", line.relay(server.url, "DELETE").body)
        assertEquals("DELETE 1 application/x-www-form-urlencoded x", line.relay(server.url, "DELETE", "x").body)
        assertEquals("a GET with a body is a POST", "POST 1 application/x-www-form-urlencoded x", line.relay(server.url, "GET", "x").body)
        for (bad in listOf("HEAD" to "x", "get" to null, "BREW" to null)) assertEquals(4097L, line.relay(server.url, bad.first, bad.second).end)
    }

    @Test fun `the relay unpacks only what it asked to have packed`() = lineTest { line ->
        val packed = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write("text".toByteArray()) } }.toByteArray()
        answer = { r ->
            assertEquals("gzip", r.header("Accept-Encoding"))
            Reply(headers = listOf("Content-Encoding" to "gzip"), stream = { it.write(packed) })
        }
        line.relay(server.url).run {
            assertEquals("text", body)
            assertFalse(headers.toString(), headers.any { it.first == "Content-Encoding" })
        }
        line.relay(server.url, headers = listOf("accept-encoding" to "gzip")).run {
            assertNotEquals("text", body)
            assertTrue(headers.toString(), "Content-Encoding" to "gzip" in headers)
        }
    }

    @Test fun `a response that breaks off ends as failed`() = lineTest { line ->
        answer = { Reply(headers = listOf("Content-Length" to "9"), stream = { it.write("half".toByteArray()) }) }
        line.relay(server.url).run { assertEquals(listOf(200L, "half", 4097L), listOf(status, body, end)) }
    }

    @Test fun `the fetcher follows redirects, and hangs up when the Display does`() = lineTest { line ->
        val fetcher = DataFetcher(app, log, DefaultRequestLogRepository(), FakeHttp.client, testScopes())
        answer = { if (it.path == "/a") Reply(301, headers = listOf("Location" to "/b")) else Reply(body = "bytes") }
        line.ask(fetcher, DataFetcher.SVC, 0, Pb.text(1, server.url + "/a"))
        Pb.read(line.next().payload).let { assertEquals("bytes" to 5L, it.getValue(1).single().let { b -> (b as ByteArray).decodeToString() } to it.getValue(3).single()) }
        line.next()
        val asked = CompletableDeferred<Unit>()
        // Nothing comes: a blocked read, which only hanging up ends.
        answer = { Reply(stream = { o -> asked.complete(Unit); Thread.sleep(300); o.until("x") }) }
        line.ask(fetcher, DataFetcher.SVC, 0, Pb.text(1, server.url), channel = 0x8002)
        asked.await()
        fetcher.respond(message(0x8002, DataFetcher.SVC, 0, closed = true), line.mux)
        hungUp()
    }

    // --- Event streams ---

    private suspend fun events(onEvent: (String, String) -> Boolean) = FakeHttp.client.call(server.url).read { it.readEvents(onEvent) }

    private fun stream(text: String) { answer = { Reply(type = null, body = text) } }

    @Test fun `events with names, comments and several lines`() = runBlocking {
        val got = ArrayList<Pair<String, String>>()
        stream(": hello\n\nevent: a\nid: 1\ndata: one\ndata:two\ndata\n\nevent: lost\n\ndata: {\"x\":1}\r\n\r\nretry: 5\ndata: cut short")
        events { name, data -> got += name to data; true }
        assertEquals(listOf("a" to "one\ntwo\n", "message" to "{\"x\":1}", "message" to "cut short"), got)
    }

    @Test fun `reading events stops when told, and fails as its reader does`() = runBlocking {
        answer = { Reply(type = "text/event-stream", stream = { it.until("data: again\n\n") }) }
        var n = 0
        events { _, _ -> ++n < 3 }
        assertEquals(3, n)
        hungUp()
        stream("data: 1\n\ndata: 2\n\n")
        val e = runCatching { events { _, _ -> error("no good") } }.exceptionOrNull()
        assertTrue("$e", e is IllegalStateException && e.message == "no good")
    }

    @Test fun `an event stream that breaks off is an error`() = runBlocking {
        answer = { Reply(headers = listOf("Content-Length" to "99"), stream = { it.write("data: 1\n\n".toByteArray()) }) }
        val got = ArrayList<String>()
        assertTrue(runCatching { events { _, data -> got += data; true } }.exceptionOrNull() is IOException)
        assertEquals(listOf("1"), got)
    }

    @Test fun `cancelling ends an event stream that says nothing more`() = runBlocking {
        val first = CompletableDeferred<Unit>()
        // The quiet is longer than the test waits for the job.
        answer = { Reply(type = "text/event-stream", stream = { o -> o.write("data: 1\n\n".toByteArray()); o.flush(); Thread.sleep(3_000); o.until(": still here\n") }) }
        val job = launch(Dispatchers.IO) { events { _, _ -> first.complete(Unit) } }
        first.await()
        val from = System.nanoTime()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue("it waited for the stream", System.nanoTime() - from < 2_000_000_000)
        hungUp()
    }
}
