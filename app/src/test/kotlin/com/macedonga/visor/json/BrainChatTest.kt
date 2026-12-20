package com.macedonga.visor.json

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.json.BrainRig.Companion.JPEG
import com.macedonga.visor.json.BrainRig.Companion.PAST
import com.macedonga.visor.json.BrainRig.Companion.WAV
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Chat Completions: OpenAI, Gemini, Grok, OpenRouter and Groq without search, and any compatible server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrainChatTest {
    private fun rig(change: AssistantConfig.() -> AssistantConfig = { this }) =
        BrainRig { copy(provider = Provider.OPENAI_COMPATIBLE, baseUrl = "http://lm.test/v1/", model = "qwen/q 3").change() }

    private fun said(text: String) = """{"id":"x","choices":[{"index":0,"message":{"role":"assistant","content":"$text"},"finish_reason":"stop"}]}"""
    private fun body(i: Int) = FakeHttp.requests[i].body
    private val refusal = { why: String -> FakeHttp.Reply(400, """{"error":{"message":"$why"}}""") }

    @Test fun `a plain question to a server without a key`() {
        FakeHttp.ok(said("<think>hm\\n</think>330 \\/ m."))
        val r = rig()
        assertEquals("330 / m.", r.ask())
        checkRequests("chat/plain")
        Golden.same("""{"http://lm.test/v1/chat/completions qwen/q 3":{"reasoning_off":true,"completion_tokens":false,"thinks":false}}""", prefs())
    }

    private fun prefs() = context.getSharedPreferences("assistant", 0).getString("server_fields", null)!!

    @Test fun `past exchanges, a photo and the recording, to OpenAI`() {
        FakeHttp.ok(said("Yes."))
        assertEquals("Yes.", rig { copy(provider = Provider.OPENAI, apiKey = "sk-test", model = "gpt-6", audioInput = true) }.ask(past = PAST, image = JPEG, audio = WAV))
        checkRequests("chat/openai-full")
    }

    @Test fun `the searches a server runs itself`() {
        FakeHttp.ok(said("It is tall ([site](https://x.y/z))."), said("Tall [1](https://x.y)."))
        assertEquals("It is tall.", rig { copy(provider = Provider.OPENROUTER, apiKey = "sk-or", webSearch = true) }.ask())
        val first = body(0)
        assertEquals("Tall.", rig { copy(provider = Provider.GROQ, apiKey = "gsk", webSearch = true) }.ask())
        Golden.same("""{"type":"openrouter:web_search"}""", firstTool(first))
        Golden.same("""{"type":"browser_search"}""", firstTool(body(1)))
    }

    private fun firstTool(body: String) = ((Golden.parse(body) as kotlinx.serialization.json.JsonObject)["tools"] as kotlinx.serialization.json.JsonArray)[0].toString()

    @Test fun `a tool round - the message goes back as it came, arguments in any shape`() {
        FakeHttp.ok(
            """{"choices":[{"message":{"role":"assistant","content":null,"refusal":null,"reasoning_content":"r","tool_calls":[
                {"id":"c1","type":"function","function":{"name":"remember","arguments":"{\"fact\":\"You like tea \\/ coffee.\"}"}},
                {"id":"c2","type":"function","function":{"name":"remember","arguments":"{fact: \"loosely written\", }"}},
                {"id":"c3","type":"function","function":{"name":"remember","arguments":"{fact: \"loosely written\"}"}},
                {"id":"c4","type":"function","function":{"name":"remember","arguments":""}},
                {"id":"c5","type":"function","function":{"name":"remember","arguments":{"fact":"an object, not text"}}},
                {"id":"c6","type":"function","function":{"name":"remember","arguments":"{\"fact\": 42}"}},
                {"id":7,"type":"function","function":{"name":"remember"}}]},"finish_reason":"tool_calls"}]}""",
            said("Kept."),
        )
        val r = rig()
        val reply = runBlocking { r.brain.answer("Remember", Locale.US) }
        assertEquals("Kept.", reply.text)
        assertEquals(listOf("You like tea / coffee.", "loosely written", "loosely written", "an object, not text", "42"), reply.remembered)
        checkRequests("chat/tool-round")
    }

    @Test fun `a null fact is not remembered`() {
        FakeHttp.ok("""{"choices":[{"message":{"content":"","tool_calls":[{"id":"c1","function":{"name":"remember","arguments":"{\"fact\":null}"}}]}}]}""", said("Kept."))
        val r = rig()
        assertEquals("Kept.", r.ask())
        assertEquals(emptyList<String>(), r.diary.memories.value.map { it.text })
    }

    @Test fun `a photo taken for the model follows as the wearer's message`() {
        FakeHttp.ok("""{"choices":[{"message":{"content":"","tool_calls":[{"id":"c1","function":{"name":"look_at_view","arguments":"{}"}}]}}]}""", said("A cat."))
        val reply = runBlocking { rig().brain.answer("What is that?", Locale.US, capturePhoto = { JPEG }) }
        assertEquals("A cat.", reply.text)
        checkRequests("chat/photo-round")
    }

    @Test fun `a server without tools - the question goes again without them`() {
        FakeHttp.replies(refusal("tools are not supported"), refusal("Tool use is off"), FakeHttp.Reply(200, said("Hi.")))
        val r = rig()
        val reply = runBlocking { r.brain.answer("What is that?", Locale.US, capturePhoto = { JPEG }, cameraAction = { _: CameraAction -> true }) }
        assertEquals("Hi.", reply.text)
        assertEquals(3, FakeHttp.requests.size)
        Golden.check("chat/no-tools", FakeHttp.requests[2].seen(), normalise = Golden::clock)
    }

    @Test fun `refused fields are found once and kept`() {
        FakeHttp.replies(
            refusal("Request contains an invalid argument."), refusal("use max_completion_tokens instead"), FakeHttp.Reply(200, said("One.")), FakeHttp.Reply(200, said("Two.")),
        )
        val r = rig()
        assertEquals("One.", r.ask())
        assertEquals("Two.", r.ask())
        fun shape(i: Int) = listOf("reasoning_effort", "max_tokens", "max_completion_tokens").filter { "\"$it\":" in body(i) }
        assertEquals(listOf(listOf("reasoning_effort", "max_tokens"), listOf("max_tokens"), listOf("max_completion_tokens"), listOf("max_completion_tokens")), (0..3).map(::shape))
        Golden.same("""{"http://lm.test/v1/chat/completions qwen/q 3":{"reasoning_off":false,"completion_tokens":true,"thinks":false}}""", prefs())
    }

    @Test fun `a model that only thought gets more room`() {
        val empty = """{"choices":[{"message":{"role":"assistant","content":null},"finish_reason":"length"}]}"""
        FakeHttp.replies(refusal("reasoning_effort"), FakeHttp.Reply(200, empty), FakeHttp.Reply(200, said("Now.")))
        val r = rig()
        assertEquals("Now.", r.ask())
        assertTrue("\"max_tokens\":400" in body(1) && "\"max_tokens\":4400" in body(2))
        Golden.same("""{"http://lm.test/v1/chat/completions qwen/q 3":{"reasoning_off":false,"completion_tokens":false,"thinks":true}}""", prefs())
    }

    @Test fun `what is read from odd answers`() {
        fun reading(body: String) = run { FakeHttp.ok(body); rig().ask() }
        assertEquals("12", reading("""{"choices":[{"message":{"content":12}}]}"""))
        assertEquals("spoken", reading("""{"choices":[{"message":{"content":null,"audio":{"transcript":"spoken"}}}]}"""))
        assertEquals("""[{"type":"text","text":"parts"}]""", reading("""{"choices":[{"message":{"content":[{"type":"text","text":"parts"}]}}]}"""))
        assertEquals("ok", reading("""{"choices":[{"message":{"content":"ok","tool_calls":null}}]}"""))
        assertEquals("ok", reading("""{"choices":[{"message":{"content":"ok","tool_calls":[]}}],"usage":null}"""))
        assertEquals("! the model gave an empty answer", reading("""{"choices":[{"message":{}}]}"""))
        assertEquals("! the model used its whole answer thinking", reading("""{"choices":[{"message":{"content":" "},"finish_reason":"length"}]}"""))
        for (bad in listOf("""{"choices":[]}""", """{"choices":[{"message":null}]}""", """{"choices":[{"delta":{}}]}""", """{"error":"x"}""", "[]", "", "data: {}")) {
            assertEquals(bad, "! unreadable", reading(bad))
        }
    }

    @Test fun `refusals`() {
        fun refused(code: Int, body: String) = run { FakeHttp.replies(FakeHttp.Reply(code, body)); rig().ask() }
        assertEquals("! the model answered 402: Insufficient credits (CREDIT)", refused(402, """{"error":{"message":"Insufficient credits","code":402}}"""))
        assertEquals("! the model answered 404: The model `x` does not exist (MODEL)", refused(404, """{"error":{"message":"The model `x` does not exist"}}"""))
        assertEquals("! the model answered 422: {\"detail\":[{\"msg\":\"bad\"}]} (null)", refused(422, """{"detail":[{"msg":"bad"}]}"""))
        // Google's compatible endpoint wraps the error in an array.
        assertEquals("! the model answered 503: [{\"error\":{\"message\":\"busy\"}}] (null)", refused(503, """[{"error":{"message":"busy"}}]"""))
    }

    @Test fun `what is kept about servers reads back, an older one and a damaged one`() {
        val p = context.getSharedPreferences("assistant", 0)
        fun fields(json: String?) = p.edit().putString("server_fields", json).commit().let { com.macedonga.visor.data.assistant.AssistantConfigStore(context).fields("u m") }
        assertEquals(com.macedonga.visor.data.assistant.Fields(true, false), fields("""{"u m":{"reasoning_off":true,"completion_tokens":false}}"""))
        assertEquals(com.macedonga.visor.data.assistant.Fields(true, false, true), fields("""{"u m":{"reasoning_off":"true","completion_tokens":"FALSE","thinks":"true","new":1}}"""))
        for (bad in listOf(null, "", "{", "[]", """{"u m":null}""", """{"u m":{"reasoning_off":true}}""", """{"u m":{"reasoning_off":1,"completion_tokens":0}}""")) assertEquals(bad, null, fields(bad))
        // A damaged list is started over.
        p.edit().putString("server_fields", "{broken").commit()
        com.macedonga.visor.data.assistant.AssistantConfigStore(context).keep("a", com.macedonga.visor.data.assistant.Fields(false, false))
        Golden.same("""{"a":{"reasoning_off":false,"completion_tokens":false,"thinks":false}}""", prefs())
    }
}
