package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.data.assistant.AppTool
import com.macedonga.visor.data.assistant.Audience
import com.macedonga.visor.data.assistant.Exchange
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.json.BrainRig.Companion.JPEG
import com.macedonga.visor.json.BrainRig.Companion.PAST
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Anthropic's Messages API. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrainClaudeTest {
    private fun rig(search: Boolean = false, vararg tool: AppTool, memories: String? = null) =
        BrainRig(memories, tool.toList()) { copy(provider = Provider.CLAUDE, apiKey = "sk-ant-test", webSearch = search) }

    private fun said(text: String, stop: String = "end_turn") = """{"content":[{"type":"text","text":"$text"}],"stop_reason":"$stop"}"""

    @Test fun `a plain question`() {
        FakeHttp.ok(said("330 m\\u00e8tres \\/ high."))
        assertEquals("330 mètres / high.", rig().ask("How tall is \"it\"? È alto/basso \n 🗼"))
        checkRequests("claude/plain")
    }

    @Test fun `past exchanges, a photo, search and what it remembers`() {
        FakeHttp.ok(said("Yes."))
        val r = rig(true, memories = """[{"id":"m00001","text":"Your sister is called Giulia.","at":1700000000000}]""")
        assertEquals("Yes.", r.ask(past = PAST, image = JPEG))
        checkRequests("claude/full")
    }

    @Test fun `the phone's wording, the instructions and no more than twelve exchanges`() {
        FakeHttp.ok(said("Yes."))
        val r = rig()
        r.store.update { it.copy(model = "claude-opus-5-5", instructions = "Be short.") }
        val many = (1..14).map { Exchange("q$it", "a$it") }
        runBlocking { r.brain.answer("Hi", Locale.ITALY, many, note = "Note.", audience = Audience.PHONE, canEnd = true) }
        checkRequests("claude/phone")
    }

    @Test fun `a tool round - the model's blocks go back as they came`() {
        FakeHttp.ok(
            """{"id":"msg_1","content":[{"type":"thinking","thinking":"hm","signature":"s/1=="},{"type":"text","text":"Let me."},
                {"type":"tool_use","id":"tu_1","name":"remember","input":{"fact":"You like tea / coffee.","deep":{"n":1.0,"i":1,"z":null,"big":12345678901}}},
                {"type":"tool_use","id":"tu_2","name":"nothing_like_this","input":{}},
                {"type":"tool_use","id":"tu_3","name":"remember","input":null}],"stop_reason":"tool_use"}""",
            said("Kept."),
        )
        val r = rig()
        val reply = runBlocking { r.brain.answer("Remember I like tea", Locale.US) }
        assertEquals("Kept.", reply.text)
        assertEquals(listOf("You like tea / coffee."), reply.remembered)
        assertEquals(listOf("You like tea / coffee."), r.diary.memories.value.map { it.text })
        checkRequests("claude/tool-round")
    }

    @Test fun `a photo taken for the model comes back as an image block, then the camera is used up`() {
        FakeHttp.ok(
            """{"content":[{"type":"tool_use","id":"a","name":"look_at_view","input":{}},{"type":"tool_use","id":"b","name":"take_photo","input":{}}],"stop_reason":"tool_use"}""",
            said("A cat."),
        )
        val reply = runBlocking {
            rig().brain.answer("What is that?", Locale.US, canEnd = true, capturePhoto = { JPEG }, cameraAction = { _: CameraAction -> true })
        }
        assertEquals("A cat.", reply.text)
        checkRequests("claude/photo-round")
    }

    @Test fun `an app's tool gets its arguments and the glasses' tools theirs`() {
        FakeHttp.ok(
            """{"content":[{"type":"tool_use","id":"a","name":"count","input":{"n":3,"x":2.50,"s":"a/b","list":[1,null,true]}},
                {"type":"tool_use","id":"b","name":"glasses_setVolume","input":{"percent":40}}],"stop_reason":"tool_use"}""",
            said("Done."),
        )
        val got = ArrayList<String>()
        val tool = Seams.appTool("count", "Counter", "Counts.", """{"type":"object","properties":{"z":{"type":"integer","minimum":0,"maximum":10.5},"a":{"enum":["x",1,null]}}}""") {
            got += it
            ToolResult("3 / 3", false)
        }
        val glasses = Seams.glassesTools(listOf("com.meta.setVolume")) { full, input -> got += "$full $input"; ToolResult("no", true) }
        runBlocking { rig(false, tool).brain.answer("Count", Locale.US, glasses = glasses) }
        Golden.same("""{"n":3,"x":2.50,"s":"a/b","list":[1,null,true]}""", got[0])
        assertEquals("com.meta.setVolume {\"percent\":40}", got[1])
        checkRequests("claude/app-tool")
    }

    @Test fun `what is read from odd answers`() {
        fun reading(body: String) = run { FakeHttp.ok(body); rig().ask() }
        assertEquals("a b", reading("""{"content":[{"type":"text","text":"a "},{"type":"server_tool_use","x":1},{"type":"text","text":"b"}],"stop_reason":null,"more":[]}"""))
        assertEquals("12", reading("""{"content":[{"type":"text","text":12}]}"""))
        assertEquals("true", reading("""{"content":[{"type":"text","text":true}]}"""))
        assertEquals("kept", reading("""{"content":[{"type":null},{},{"type":"text","text":"kept"}],"stop_reason":"tool_use"}"""))
        assertEquals("loose", reading("""{content:[{type:text,"text":"loose",}], stop_reason: end_turn /* so */}"""))
        assertEquals("! the model gave an empty answer", reading("""{"content":[]}"""))
        assertEquals("! the model used its whole answer thinking", reading("""{"content":[],"stop_reason":"max_tokens"}"""))
        assertEquals("! the model gave an empty answer", reading("""{"content":[{"type":"text"}]}"""))
        assertEquals("! unreadable", reading("""{"content":["text"]}"""))
        assertEquals("! unreadable", reading("""{"content":null}"""))
        assertEquals("! unreadable", reading("{}"))
        assertEquals("! unreadable", reading(""))
        assertEquals("! unreadable", reading("<html>"))
    }

    @Test fun `a null text is no answer`() {
        FakeHttp.ok("""{"content":[{"type":"text","text":null}]}""")
        assertEquals("! the model gave an empty answer", rig().ask())
    }

    @Test fun refusals() {
        fun refused(code: Int, body: String) = run { FakeHttp.replies(FakeHttp.Reply(code, body)); rig().ask() }
        assertEquals("! the model answered 401: invalid x-api-key (KEY)", refused(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
        assertEquals("! the model answered 400: Your credit balance is too low (CREDIT)", refused(400, """{"error":{"message":"Your credit balance is too low"}}"""))
        assertEquals("! the model answered 500: 7 (null)", refused(500, """{"error":{"message":7}}"""))
        assertEquals("! the model answered 500: {\"error\":\"flat\"} (null)", refused(500, """{"error":"flat"}"""))
        assertEquals("! the model answered 500: {\"error\":{}} (null)", refused(500, """{"error":{}}"""))
        assertEquals("! the model answered 502: <html>bad</html> (null)", refused(502, "<html>bad</html>"))
        assertEquals("! the model answered 503:  (null)", refused(503, ""))
        assertEquals("! the model answered 429: ${"x".repeat(200)} (LIMIT)", refused(429, "x".repeat(300)))
        assertEquals("! the model answered 500: {\"error\":{\"message\":null}} (null)", refused(500, """{"error":{"message":null}}"""))
    }

    @Test fun `a refused search is asked again without it, once`() {
        FakeHttp.replies(FakeHttp.Reply(400, """{"error":{"message":"no web search here"}}"""), FakeHttp.Reply(200, said("Fine.")), FakeHttp.Reply(200, said("Again.")))
        val r = rig(true)
        assertEquals("Fine.", r.ask())
        assertEquals("Again.", r.ask())
        val tools = FakeHttp.requests.map { "web_search_20250305" in it.body }
        assertEquals(listOf(true, false, false), tools)
        assertEquals(setOf("CLAUDE claude-sonnet-5-5"), r.store.noSearch.value)
    }

    @Test fun `a day's lines and a phrase`() {
        FakeHttp.ok(said(" You asked. "), said("Hello."))
        val r = rig()
        r.store.update { it.copy(linesModel = "claude-haiku-5-5") }
        assertEquals("You asked.", runBlocking { r.brain.dayLines("10:00 q / a", Locale.ITALY) })
        assertEquals("Hello.", runBlocking { r.brain.phrase("Say hello", Locale.ITALY) })
        checkRequests("claude/lines")
        assertTrue(FakeHttp.requests.none { "tools" in it.body })
    }
}
