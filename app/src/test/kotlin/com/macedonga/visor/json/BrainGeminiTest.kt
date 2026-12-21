package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.data.assistant.AppTool
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.json.BrainRig.Companion.JPEG
import com.macedonga.visor.json.BrainRig.Companion.PAST
import com.macedonga.visor.json.BrainRig.Companion.WAV
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Gemini's own API, used when it searches or hears the recording. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrainGeminiTest {
    private fun rig(vararg tool: AppTool, change: AssistantConfig.() -> AssistantConfig = { this }) =
        BrainRig(apps = tool.toList()) { copy(provider = Provider.GEMINI, apiKey = "AIza-test", model = "models/gemini-3.8-flash", webSearch = true).change() }

    private fun said(text: String) = """{"candidates":[{"content":{"role":"model","parts":[{"text":"$text"}]},"finishReason":"STOP"}]}"""
    private val refusal = { why: String -> FakeHttp.Reply(400, """{"error":{"code":400,"message":"$why","status":"INVALID_ARGUMENT"}}""") }

    @Test fun `past exchanges, a photo, the recording and search`() {
        FakeHttp.ok(said("Yes."))
        assertEquals("Yes.", rig { copy(audioInput = true) }.ask(past = PAST, image = JPEG, audio = WAV))
        checkRequests("gemini/full")
    }

    @Test fun `the recording without search, to a model of the second generation`() {
        FakeHttp.ok(said("Yes."))
        assertEquals("Yes.", rig { copy(audioInput = true, webSearch = false, model = "gemini-2.5-flash") }.ask(question = "", audio = WAV))
        checkRequests("gemini/audio")
    }

    @Test fun `a tool round - the model's turn goes back as it came`() {
        FakeHttp.ok(
            """{"candidates":[{"content":{"role":"model","parts":[{"text":"thinking","thought":true},{"toolCall":{"toolType":"GOOGLE_SEARCH","args":{"q":["a/b"]}},"thoughtSignature":"x/y+=="},
                {"functionCall":{"id":"f1","name":"remember","args":{"fact":"You like tea."}},"thoughtSignature":"AAA/"},
                {"functionCall":{"name":"look_at_view"}},{"functionCall":{"id":"","name":"nope","args":{"n":1.0}}}]}}]}""",
            said("Kept."),
        )
        val reply = runBlocking { rig().brain.answer("Remember", Locale.US, capturePhoto = { JPEG }) }
        assertEquals("Kept.", reply.text)
        assertEquals(listOf("You like tea."), reply.remembered)
        checkRequests("gemini/tool-round")
    }

    @Test fun `a refused thinking level is left out from then on`() {
        FakeHttp.replies(refusal("Thinking level is not supported"), FakeHttp.Reply(200, said("One.")), FakeHttp.Reply(200, said("Two.")))
        val r = rig()
        assertEquals("One.", r.ask())
        assertEquals("Two.", r.ask())
        assertEquals(listOf(true, false, false), FakeHttp.requests.map { "thinkingConfig" in it.body })
    }

    @Test fun `a refused search falls back to the chat API`() {
        FakeHttp.replies(refusal("no pair"), FakeHttp.Reply(200, """{"choices":[{"message":{"content":"Fine."}}]}"""))
        assertEquals("Fine.", rig().ask())
        assertEquals("POST https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", FakeHttp.requests[1].toString())
    }

    @Test fun `what is read from odd answers`() {
        fun reading(body: String) = run { FakeHttp.ok(body); rig().ask() }
        assertEquals("ab", reading("""{"candidates":[{"content":{"parts":[{"text":"a","thought":false},{"text":"x","thought":"true"},{"inlineData":{}},{"text":"b","thought":null}]}}]}"""))
        assertEquals("3", reading("""{"candidates":[{"content":{"parts":[{"text":3}]}}]}"""))
        assertEquals("! the model gave no answer (SAFETY)", reading("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        assertEquals("! the model gave no answer ()", reading("""{"promptFeedback":{}}"""))
        assertEquals("! the model gave no answer", reading("""{"candidates":[]}"""))
        assertEquals("! the model gave no answer", reading("{}"))
        assertEquals("! the model gave an empty answer", reading("""{"candidates":[{"finishReason":"STOP"}]}"""))
        assertEquals("! the model used its whole answer thinking", reading("""{"candidates":[{"content":{"role":"model"},"finishReason":"MAX_TOKENS"}]}"""))
        assertEquals("! the model gave an empty answer", reading("""{"candidates":[{"content":{"parts":["x"]}}]}"""))
        assertEquals("! unreadable", reading("""[{"candidates":[]}]"""))
    }

    @Test fun `a null text is no answer`() {
        FakeHttp.ok("""{"candidates":[{"content":{"parts":[{"text":null}]}}]}""")
        assertEquals("! the model gave an empty answer", rig().ask())
    }

    @Test fun `any tool's schema in the subset Gemini reads`() {
        val schemas = listOf(
            """{"${'$'}schema":"http://json-schema.org/draft-07/schema#","additionalProperties":false,"title":"T","type":"object","required":["a","gone",3],"properties":{
                "a":{"type":["string","null"],"default":"x","pattern":"^a/b$","format":"uri"},
                "b":{"type":["null"]},"c":{"const":5},"c2":{"const":null},"c3":{"const":{"k":"a/b"}},"c4":{"const":1.0},
                "d":{"enum":[1,2.0,true,null,"x/y",[1]],"description":"d"},
                "e":{"type":"array","items":{"type":"object","properties":{"z":{"type":"integer","minimum":0,"maximum":1.0,"exclusiveMinimum":0}},"required":["z"]},"minItems":1,"maxItems":"3"},
                "f":{"anyOf":[{"type":"string"},{"type":"null"},{"${'$'}ref":"#/x"}]},"g":{"type":"object","additionalProperties":true,"required":["q"]},
                "h":{},"i":"not a schema","j":null,"k":{"type":"array","items":[{"type":"string"}]},"l":{"nullable":true,"type":"number"},"m":{"oneOf":[{"type":"string"}]}}}""",
            """{"type":"object","properties":{}}""",
            """{"type":"object"}""",
            """{}""",
            """{"type":"object","properties":{"only":null},"required":["only"]}""",
            """{"type":5,"properties":{"x":{"type":5,"description":null}},"required":"x"}""",
        )
        FakeHttp.ok(said("Yes."))
        rig(*schemas.mapIndexed { i, s -> Seams.appTool("t$i", "App", "Help.", s) { ToolResult("", false) } }.toTypedArray()).ask()
        val tools = (Golden.parse(FakeHttp.requests[0].body) as JsonObject)["tools"] as JsonArray
        val made = ((tools[1] as JsonObject)["functionDeclarations"] as JsonArray).filter { (it as JsonObject)["description"].toString() == "\"[App] Help.\"" || it["description"].toString() == "\"Help.\"" }
        assertEquals(schemas.size, made.size)
        Golden.check("gemini/schemas", JsonArray(made))
    }
}
