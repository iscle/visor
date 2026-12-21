package com.macedonga.visor.json

import android.net.Uri
import android.util.Base64
import com.macedonga.visor.FakeHttp
import com.macedonga.visor.OwnDisk
import com.macedonga.visor.data.assistant.CloudSpeech
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.ModelList
import com.macedonga.visor.data.assistant.SpeechError
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.ChatGptSignIn
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.model.assistant.ModelsError
import com.macedonga.visor.domain.model.assistant.ModelsFailure
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.testScopes
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The model lists, the cloud voices and the ChatGPT plan: everything asked of a service besides an answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelServicesTest {
    private fun outcome(block: suspend () -> Any?): String = try {
        runBlocking { block() }.toString()
    } catch (e: ModelsError) {
        "! ${e.message} (${e.failure is ModelsFailure.KeyRefused}, ${e.failure.why})"
    } catch (e: SpeechError) {
        "! ${e.message}"
    } catch (e: IllegalStateException) {
        "! ${e.message}"
    } catch (e: IOException) {
        throw e
    } catch (_: Exception) {
        "! unreadable"
    }

    // --- Model lists ---------------------------------------------------------

    @Test fun `claude's models, across pages`() {
        FakeHttp.ok(
            """{"data":[{"type":"model","id":"claude-a","display_name":"Claude A","created_at":"2026-01-01T00:00:00Z"},{"id":"claude-b","created_at":"soon"}],"has_more":true,"last_id":"claude-b/1"}""",
            """{"data":[{"id":"claude-c","display_name":"","created_at":"2027-01-01T00:00:00Z"}],"has_more":"false","last_id":"claude-c"}""",
        )
        assertEquals(
            listOf(ModelInfo("claude-c", "claude-c", 1798761600), ModelInfo("claude-a", "Claude A", 1767225600), ModelInfo("claude-b", "claude-b", 0)),
            runBlocking { ModelList(FakeHttp.ktor).list(AssistantConfig(apiKey = "sk-ant")) },
        )
        assertEquals(listOf("GET https://api.anthropic.com/v1/models?limit=1000", "GET https://api.anthropic.com/v1/models?limit=1000&after_id=claude-b%2F1"), FakeHttp.requests.map { it.toString() })
    }

    @Test fun `a compatible server's models and refusals`() {
        fun models(code: Int, body: String) = run {
            FakeHttp.replies(FakeHttp.Reply(code, body))
            outcome { ModelList(FakeHttp.ktor).list(AssistantConfig(provider = Provider.OPENAI_COMPATIBLE, baseUrl = "http://lm.test/v1")).map { "${it.id} ${it.created}" } }
        }
        assertEquals("[c 30, d 20, b 1, a 0]", models(200, """{"object":"list","data":[{"id":"a"},{"id":"b","created":1.9},{"id":"c","created":"30"},{"id":"d","created":20,"x":null}]}"""))
        assertEquals("[5 0]", models(200, """{"data":[{"id":null},{"id":5,"created":null}]}"""))
        assertEquals("[]", models(200, "{}"))
        assertEquals("[]", models(200, """{"data":null}"""))
        assertEquals("[]", models(200, """{"data":["a"]}"""))
        assertEquals("[]", models(200, """{"data":[{"name":"a"}]}"""))
        assertEquals("! unreadable", models(200, "[]"))
        assertEquals("! Incorrect API key (true, KEY)", models(401, """{"error":{"message":"Incorrect API key"}}"""))
        assertEquals("! HTTP 500 (false, null)", models(500, ""))
        assertEquals("! {\"error\":\"x\"} (false, null)", models(500, """{"error":"x"}"""))
    }

    // --- Cloud voices --------------------------------------------------------

    /** A WAV of two samples. */
    private val wav = ByteArrayOutputStream().apply {
        fun le(n: Int, size: Int) = write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array(), 0, size)
        write("RIFF".toByteArray()); le(40, 4); write("WAVEfmt ".toByteArray()); le(16, 4); le(1, 2); le(1, 2); le(24_000, 4); le(48_000, 4); le(2, 2); le(16, 2)
        write("data".toByteArray()); le(4, 4); le(1, 2); le(2, 2)
    }.toByteArray()

    private fun tts(host: String, voice: String = "") = AssistantConfig(ttsBaseUrl = "https://$host/v1/", ttsModel = "tts-1", ttsApiKey = " sk-tts ", ttsVoice = voice)

    @Test fun `speech, in the first shape and then the second`() {
        // The shape found is kept per address for as long as the process lives: one address a test.
        FakeHttp.replies(FakeHttp.Reply(200, wav))
        runBlocking { CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).speak(tts("tts-a.test"), "Ciao \"a\"/b") }
        checkRequests("tts/speech")
        val audio = Base64.encodeToString(wav, Base64.NO_WRAP).replace("/", "\\/")
        FakeHttp.replies(FakeHttp.Reply(404, "not here"), FakeHttp.Reply(200, """{"choices":[{"message":{"content":null,"audio":{"id":"x","data":"$audio"}}}]}"""))
        runBlocking { CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).speak(tts("tts-b.test", "mia"), "Ciao") }
        checkRequests("tts/chat")
    }

    @Test fun `speech refused`() {
        var n = 0
        fun speech(code: Int, body: String) = run { FakeHttp.replies(FakeHttp.Reply(code, body)); outcome { CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).speak(tts("tts-c${n++}.test"), "Ciao") } }
        assertEquals("! no such model", speech(404, """{"error":{"message":"no such model"}}"""))
        assertEquals("! {\"error\":{\"message\":null}}", speech(400, """{"error":{"message":null}}"""))
        assertEquals("! {\"error\":\"flat\"}", speech(400, """{"error":"flat"}"""))
        assertEquals("! HTTP 500", speech(500, ""))
        FakeHttp.replies(FakeHttp.Reply(404, ""), FakeHttp.Reply(200, """{"choices":[{"message":{"content":"text"}}]}"""))
        assertEquals("! the service sent no audio in its answer", outcome { CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).speak(tts("tts-d.test"), "Ciao") })
    }

    @Test fun `the voices, in every shape a service lists them`() {
        fun voices(body: String, code: Int = 200) = run { FakeHttp.replies(FakeHttp.Reply(code, body)); outcome { CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).voices(tts("tts-e.test")) } }
        assertEquals("[alba, bo, cy, di]", voices("""{"voices":["alba",{"id":"bo"},{"id":"","voice_id":"cy"},{"name":"di"},{"x":1},5,null," ","alba"]}"""))
        assertEquals("GET https://tts-e.test/v1/audio/voices?model=tts-1", FakeHttp.requests[0].toString())
        assertEquals("[b]", voices("""{"data":[{"model":"x","voices":["a"]},{"model":"tts-1","voices":["b"]}]}"""))
        assertEquals("[a]", voices("""{"data":[{"model":"x","voices":["a"]}]}"""))
        assertEquals("[]", voices("""{"data":[{"model":"x","voices":["a"]},{"model":"y","voices":["b"]}]}"""))
        assertEquals("[v1]", voices("""{"data":[{"id":"v1"}]}"""))
        for (none in listOf("{}", "[]", "", "<html>", """{"voices":null}""", """{"voices":"a"}""")) assertEquals(none, "[]", voices(none))
        assertEquals("[]", voices("""{"voices":["a"]}""", 404))
    }

    @Test fun `a voice with a null id goes by its name`() {
        FakeHttp.ok("""{"voices":[{"id":null,"name":"Real"}]}""")
        assertEquals("[Real]", outcome { CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying).voices(tts("tts-f.test")) })
    }

    // --- The ChatGPT plan ----------------------------------------------------

    private val disk = OwnDisk()
    private val store by lazy { DefaultAssistantConfigRepository(disk.stores).apply { update { it.copy(provider = Provider.CHATGPT) } } }
    private val plan by lazy { DefaultChatGptRepository(disk.stores, store, FakeHttp.ktor, FakeHttp.client, testScopes()) }
    private val state = """{"host_id":"urn:uuid:h","client_id":"client-test","access":"at-test","refresh":"rt/test","expires_at":4102444800000,"id_token":"a.b.c","email":"a@b.test","plan_note_shown":true}"""

    @Test fun `the plan's sign-in, kept and given back`() {
        assertNull(Seams.exportPlan(plan))
        Seams.importPlan(plan, state)
        assertEquals("a@b.test", store.config.value.chatGpt)
        Golden.same(state, Seams.exportPlan(plan)!!)
        // After a restart, what is missing or empty changes nothing.
        val plan = disk.reopen().let { DefaultChatGptRepository(it, DefaultAssistantConfigRepository(it), FakeHttp.ktor, FakeHttp.client, testScopes()) }
        Golden.same(state, Seams.exportPlan(plan)!!)
        Seams.importPlan(plan, """{"access":"","refresh":"rt-2","expires_at":"12","unknown":{}}""")
        Golden.same(state.replace("rt\\/test", "rt-2").replace("rt/test", "rt-2").replace("4102444800000", "12"), Seams.exportPlan(plan)!!)
    }

    @Test fun `a null in the plan's kept sign-in changes nothing`() {
        Seams.importPlan(plan, """{"access":null,"email":null}""")
        assertEquals("", store.config.value.chatGpt)
    }

    @Test fun `the plan's models`() {
        Seams.importPlan(plan, state)
        fun models(body: String, code: Int = 200) = run { FakeHttp.replies(FakeHttp.Reply(code, body)); outcome { plan.models().map { "${it.id}=${it.name}" } } }
        assertEquals("[b=B, a=a]", models("""{"models":[{"slug":"b","display_name":"B","visibility":"list"},{"slug":"a","visibility":"list"},{"slug":"h","visibility":"hide"},{"slug":" ","visibility":"list"},{"visibility":"list"}]}"""))
        assertEquals("[]", models("{}"))
        assertEquals("[]", models("""{"models":["a"]}"""))
        assertEquals("! not shared (true, null)", models("""{"error":{"message":"not shared"}}""", 403))
        assertEquals("! busy (false, null)", models("""{"detail":"busy"}""", 503))
        assertEquals("! HTTP 500 (false, null)", models("[]", 500))
    }

    private fun ask(stream: String, code: Int = 200): String {
        Seams.importPlan(plan, state)
        FakeHttp.replies(FakeHttp.Reply(code, stream))
        return outcome { Golden.parse(Seams.respond(plan, QUESTION)) }
    }

    @Test fun `the plan's stream - the last event, else the items, else the text`() {
        fun events(vararg e: String) = e.joinToString("") { "data: $it\n\n" }
        assertEquals("""{"output":[{"type":"message"}],"status":""}""", ask(events("""{"type":"response.completed","response":{"output":[{"type":"message"}],"id":"r"}}""")))
        Golden.same("""{"model":"m","instructions":"i","input":[],"store":false,"stream":true}""", FakeHttp.requests[0].body)
        assertEquals(
            """{"output":[{"type":"reasoning"},{"type":"message","n":1}],"status":"completed"}""",
            ask(events("""{"type":"response.output_item.done","item":{"type":"reasoning"}}""", "not json", "{", """{"type":"response.output_item.done","item":{"type":"message","n":1}}""", """{"type":"response.completed","response":{"status":"completed","output":[]}}""")),
        )
        assertEquals(
            """{"output":[{"content":[{"text":"a/b7","type":"output_text"}],"type":"message","role":"assistant"}],"status":"incomplete"}""",
            ask(events("""{"type":"response.output_text.delta","delta":"a\/b"}""", """{"type":"response.output_text.delta","delta":7}""", """{"type":"response.incomplete","response":{"status":"incomplete"}}""")),
        )
        assertEquals("""{"output":[],"status":""}""", ask(events("""{"type":"response.completed","response":{"output":null}}""")))
        assertEquals("! the answer stopped before it was complete", ask(events("""{"type":"response.created"}""")))
        assertEquals("! unreadable", ask(events("""{"type":"response.completed"}""")))
    }

    @Test fun `the plan's refusals, in a status or mid-stream`() {
        assertEquals("! the model answered 400: bad tool", ask("""{"error":{"message":"bad tool"}}""", 400))
        assertEquals("! the model answered 403: no", ask("""{"detail":"no"}""", 403))
        assertEquals("! the model answered 500: no reason given", ask("<html>", 500))
        assertEquals("! the model answered 400: No such tool", ask("""{"error":{"code":"subscription_sharing_unsupported_capability","message":"No such tool"}}""", 422))
        assertEquals("! the model answered 429: ChatGPT usage limit reached", ask("data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}}\n\n"))
        assertEquals(true, plan.limited.value)
        assertEquals("! the model answered 403: ChatGPT does not share this account's plan with Visor", ask("""{"code":"subscription_sharing_user_not_eligible"}""", 403))
        assertEquals("! the model answered 502: overloaded", ask("data: {\"type\":\"error\",\"code\":\"overloaded\",\"message\":\"\"}\n\n"))
    }

    @Test fun `a refused token is renewed once`() {
        Seams.importPlan(plan, state)
        FakeHttp.replies(
            FakeHttp.Reply(401, "{}"), FakeHttp.Reply(200, """{"access_token":"at-2","refresh_token":"rt-2","expires_in":"3600"}"""),
            FakeHttp.Reply(200, "data: {\"type\":\"response.completed\",\"response\":{\"output\":[{}]}}\n\n"),
        )
        runBlocking { Seams.respond(plan, QUESTION) }
        assertEquals("grant_type=refresh_token&client_id=client-test&refresh_token=rt%2Ftest&resource=https%3A%2F%2Fapi.openai.com%2Fv1", FakeHttp.requests[1].body)
        assertEquals("Bearer at-2", FakeHttp.requests[2].header("Authorization"))
        Golden.same(state.replace("at-test", "at-2").replace("rt/test", "rt-2").replace("4102444800000", "\"<expires_at, a number>\""), Seams.exportPlan(plan)!!) { Golden.hide(it, "expires_at", Golden.MILLIS) }
    }

    @Test fun `a renewal refused for good signs out, any other does not`() {
        fun renew(code: Int, body: String) = run {
            Seams.importPlan(plan, state)
            FakeHttp.replies(FakeHttp.Reply(401, ""), FakeHttp.Reply(code, body))
            outcome { Seams.respond(plan, QUESTION) } to store.config.value.chatGpt
        }
        assertEquals("! busy: later" to "a@b.test", renew(503, """{"error":"busy","error_description":"later"}"""))
        assertEquals("! the sign-in answered 500" to "a@b.test", renew(500, "<html>"))
        assertEquals("! unreadable" to "a@b.test", renew(200, """{"token_type":"bearer"}"""))
        assertEquals("! the ChatGPT sign-in expired; sign in again in Meta AI settings" to "", renew(400, """{"error":"invalid_grant"}"""))
    }

    @Test fun `signing in reads the token and the identity in it`() {
        plan.start()
        val page = Uri.parse(await("the page") { (plan.signIn.value as? ChatGptSignIn.Waiting)?.url })
        val claims = """{"iss":"https:\/\/auth.openai.com","aud":["client-new"],"nonce":"${page.getQueryParameter("nonce")}","email":"new@b.test","extra":null}"""
        val jwt = "h." + Base64.encodeToString(claims.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) + ".s"
        FakeHttp.ok("""{"access_token":"at-new","refresh_token":"rt-new","expires_in":3600,"scope":"openid chatgpt.tokens.use.direct","id_token":"$jwt"}""")
        val back = Uri.parse(page.getQueryParameter("redirect_uri"))
        Socket("127.0.0.1", back.port).use {
            it.getOutputStream().write("GET ${back.path}?state=${page.getQueryParameter("state")}&code=c%2B1&client_id=client-new HTTP/1.1\r\n\r\n".toByteArray())
            it.getInputStream().readBytes()
        }
        awaitTrue("the sign-in") { store.config.value.chatGpt == "new@b.test" }
        val kept = Seams.exportPlan(plan)!!
        Golden.same("""{"host_id":"<host_id>","client_id":"client-new","access":"at-new","refresh":"rt-new","expires_at":"<expires_at, a number>","id_token":"$jwt","email":"new@b.test","plan_note_shown":false}""", kept) {
            Golden.hide(Golden.hide(it, "expires_at", Golden.MILLIS), "host_id", Regex("urn:uuid:" + Golden.UUID.pattern))
        }
    }

    // --- What each provider was set to ---------------------------------------

    private fun saved(field: String) = Json.parseToJsonElement(disk.saved(Shelf.SECRETS, "assistant")).jsonObject.getValue(field).toString()

    @Test fun `each provider's key and models are kept while another is in use`() {
        val s = DefaultAssistantConfigRepository(disk.stores)
        s.update { it.copy(apiKey = "sk-ant", model = "claude / x", linesModel = "l") }
        s.switchProvider(Provider.GROQ)
        Golden.same("""{"CLAUDE":{"key":"sk-ant","model":"claude / x","lines":"l"}}""", saved("slots"))
        assertEquals("", s.config.value.apiKey)
        s.update { it.copy(apiKey = "gsk") }
        Golden.same("""{"CLAUDE":{"key":"sk-ant","model":"claude / x","lines":"l"},"GROQ":{"key":"gsk","model":"","lines":""}}""", Seams.exportSlots(s))
        s.switchProvider(Provider.CLAUDE)
        assertEquals(listOf("sk-ant", "claude / x", "l"), s.config.value.run { listOf(apiKey, model, linesModel) })
        // What is empty is kept as empty, not left out.
        Golden.same("""{"CLAUDE":{"key":"sk-ant","model":"claude / x","lines":"l"},"GROQ":{"key":"gsk","model":"","lines":""}}""", saved("slots"))

        s.switchLiveProvider(Provider.OPENAI_COMPATIBLE)
        s.update { it.copy(liveApiKey = "k", liveModel = "omni", liveVoice = "v", liveBaseUrl = "http://h/v1") }
        s.switchLiveProvider(Provider.GROQ)
        Golden.same("""{"OPENAI_COMPATIBLE":{"key":"k","model":"omni","voice":"v","url":"http://h/v1"}}""", saved("liveSlots"))
        assertEquals("gsk", s.config.value.liveApiKey)
        s.switchLiveProvider(Provider.GEMINI)
        s.update { it.copy(liveApiKey = "AIza") }
        Golden.check("assistant/live-slots", Seams.exportLiveSlots(s))
    }

    @Test fun `slots from a backup`() {
        val s = DefaultAssistantConfigRepository(disk.stores)
        Seams.importSlots(s, """{"CLAUDE":{"key":"a","extra":1},"NOBODY":{"key":"b"},"GROQ":"x","OPENAI":{"key":null,"model":7}}""")
        Golden.same("""{"CLAUDE":{"key":"a","model":"","lines":""},"OPENAI":{"key":"","model":"7","lines":""}}""", saved("slots"))
        Seams.importLiveSlots(s, """{"OPENAI":{"key":"a","url":"u"},"CLAUDE":{"key":"not live"}}""")
        Golden.same("""{"OPENAI":{"key":"a","model":"","voice":"","url":"u"}}""", saved("liveSlots"))
    }

    private companion object {
        const val QUESTION = """{"model":"m","instructions":"i","input":[]}"""
    }
}
