package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.json.BrainRig.Companion.JPEG
import com.macedonga.visor.json.BrainRig.Companion.PAST
import com.macedonga.visor.json.BrainRig.Companion.WAV
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Responses API: OpenAI and Grok when they search, and the ChatGPT plan always. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrainResponsesTest {
    private fun rig(change: AssistantConfig.() -> AssistantConfig = { this }) =
        BrainRig { copy(provider = Provider.OPENAI, apiKey = "sk-test", model = "gpt-6", webSearch = true).change() }

    /** Signed in to a ChatGPT plan, with a token good for years. */
    private fun planRig() = BrainRig { copy(provider = Provider.CHATGPT, model = "gpt-6-codex") }.apply {
        Seams.importPlan(plan, """{"access":"at-test","refresh":"rt-test","expires_at":4102444800000,"email":"a@b.test","id_token":"","host_id":"host-test","client_id":"client-test"}""")
    }

    private fun said(text: String) = """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"$text"}]}]}"""
    private val refusal = { why: String -> FakeHttp.Reply(400, """{"error":{"message":"$why"}}""") }

    @Test fun `past exchanges, a photo, the recording and search`() {
        FakeHttp.ok(said("Yes, tall [1](https:\\/\\/a.b)."))
        assertEquals("Yes, tall.", rig { copy(audioInput = true) }.ask(past = PAST, image = JPEG, audio = WAV))
        checkRequests("responses/full")
    }

    @Test fun `a tool round - the model's items go back as they came`() {
        FakeHttp.ok(
            """{"status":"completed","output":[{"type":"reasoning","id":"rs_1","summary":[],"encrypted_content":"gAAA/b=="},
                {"type":"function_call","id":"fc_1","call_id":"call_1","name":"visor.remember","arguments":"{\"fact\":\"You like tea.\"}"},
                {"type":"function_call","call_id":"call_2","name":"visor__look_at_view","arguments":null}]}""",
            said("Kept."),
        )
        val reply = runBlocking { rig().brain.answer("Remember", Locale.US, capturePhoto = { JPEG }) }
        assertEquals("Kept.", reply.text)
        assertEquals(listOf("You like tea."), reply.remembered)
        checkRequests("responses/tool-round")
    }

    @Test fun `a model that does not reason is asked without it from then on`() {
        FakeHttp.replies(refusal("Unsupported parameter: 'reasoning.effort'"), FakeHttp.Reply(200, said("One.")), FakeHttp.Reply(200, said("Two.")))
        val r = rig { copy(provider = Provider.GROK, apiKey = "xai", model = "grok-5") }
        assertEquals("One.", r.ask())
        assertEquals("Two.", r.ask())
        assertEquals(listOf(true, false, false), FakeHttp.requests.map { "\"reasoning\"" in it.body && "\"include\"" in it.body })
        Golden.check("responses/unreasoned", FakeHttp.requests[1].seen(), normalise = Golden::clock)
    }

    @Test fun `what is read from odd answers`() {
        fun reading(body: String) = run { FakeHttp.ok(body); rig().ask() }
        assertEquals("ab", reading("""{"output":[{"type":"web_search_call"},{"type":"message","content":[{"type":"output_text","text":"a"},{"type":"refusal","refusal":"no"}]},{"type":"message","content":[{"type":"output_text","text":"b"}]},{}]}"""))
        assertEquals("7", reading("""{"output":[{"type":"message","content":[{"type":"output_text","text":7}]}]}"""))
        assertEquals("! the model gave an empty answer", reading("""{"output":[{"type":"message","content":null}]}"""))
        assertEquals("! the model gave an empty answer", reading("""{"output":[{"type":"message","content":[{"type":"output_text"}]}]}"""))
        assertEquals("! the model gave an empty answer", reading("{}"))
        assertEquals("! the model gave an empty answer", reading("""{"output":"text"}"""))
        assertEquals("! the model used its whole answer thinking", reading("""{"status":"incomplete","output":null}"""))
        for (empty in listOf("""{"output":["x"]}""", """{"output":[null]}""", """{"output":[{"type":"message","content":["x"]}]}""")) assertEquals(empty, "! the model gave an empty answer", reading(empty))
        for (bad in listOf("[]", "")) assertEquals(bad, "! unreadable", reading(bad))
    }

    @Test fun `a null text is no answer`() {
        FakeHttp.ok("""{"output":[{"type":"message","content":[{"type":"output_text","text":null}]}]}""")
        assertEquals("! the model gave an empty answer", rig().ask())
    }

    private fun stream(answer: String) = "event: response.created\ndata: {\"type\":\"response.created\",\"response\":{}}\n\n" +
        "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":${Golden.parse(answer)}}\n\ndata: [DONE]\n\n"

    @Test fun `the ChatGPT plan - functions in a namespace, the answer as a stream`() {
        FakeHttp.ok(stream(said("Yes.")))
        assertEquals("Yes.", planRig().ask(past = PAST, image = JPEG))
        checkRequests("responses/plan")
    }

    @Test fun `the ChatGPT plan - a refused namespace makes a plain list`() {
        FakeHttp.replies(refusal("Unknown tool type: namespace"), FakeHttp.Reply(200, stream(said("Yes."))), FakeHttp.Reply(200, stream(said("Again."))))
        val r = planRig()
        assertEquals("Yes.", r.ask())
        assertEquals("Again.", r.ask())
        assertEquals(listOf(true, false, false), FakeHttp.requests.map { "\"namespace\"" in it.body })
        Golden.check("responses/plan-flat", FakeHttp.requests[1].seen(), normalise = Golden::clock)
    }
}
