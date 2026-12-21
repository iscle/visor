package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.data.assistant.HandsetTools
import com.macedonga.visor.data.assistant.PhoneTools
import com.macedonga.visor.data.assistant.toGlassesResult
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.kit.protocol.Capture
import com.macedonga.visor.kit.protocol.CaptureType
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.ToolAnswer
import com.macedonga.visor.kit.protocol.ToolSpec
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.Routes
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Collections
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tools offered to the model by the phone, the glasses and VDK apps, what their arguments are read as, and the webhooks. */
@OptIn(KitInternal::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolsJsonTest {
    @Before fun keys() = FakeKeystore.install()

    // --- the phone's ---------------------------------------------------------

    @Test fun `the phone's tools`() {
        Golden.check("handed/phone", Seams.tools(PhoneTools(FakePhone())))
        Golden.check("handed/handset", Seams.tools(HandsetTools(FakePhone()) { null }))
    }

    @Test fun `what a model's arguments are read as`() = runBlocking {
        val phone = FakePhone()
        val media = PhoneTools(phone)
        val handset = HandsetTools(phone) { null }
        suspend fun asked(name: String, input: String): String {
            phone.asked.clear()
            val (result, _) = Seams.run(media, name, input) ?: Seams.run(handset, name, input)!!
            return phone.asked.singleOrNull() ?: "! ${result.text}"
        }
        assertEquals("directions|Via Roma / 1|walking", asked("directions", """{"destination":" Via Roma \/ 1 ","mode":"walking","x":1}"""))
        assertEquals("directions|5|", asked("directions", """{"destination":5}"""))
        assertEquals("! no destination", asked("directions", "{}"))
        assertEquals("a null destination", "! no destination", asked("directions", """{"destination":null,"mode":null}"""))
        assertEquals("play||", asked("play_media", "{}"))
        assertEquals("play|[\"a\"]|true", asked("play_media", """{"query":["a"],"app":true}"""))
        assertEquals("control|PAUSE", asked("media_control", """{"action":"Pause"}"""))
        assertEquals("! unknown action", asked("media_control", """{"action":1}"""))
        assertEquals("call|39012345|mobile|true", asked("call", """{"who":39012345,"kind":"mobile","app":"WhatsApp"}"""))
        assertEquals("text|Anna|{\"a\":1}|hi", asked("send_text", """{"to":"Anna","text":"hi","kind":{"a":1}}"""))
        assertEquals("! no message; ask the wearer what to say", asked("send_text", """{"to":"Anna"}"""))
        assertEquals("recentCalls|5|false", asked("recent_calls", "{}"))
        assertEquals("recentCalls|3|true", asked("recent_calls", """{"count":"3","missed":"true"}"""))
        assertEquals("recentCalls|20|true", asked("recent_calls", """{"count":99,"missed":"TRUE"}"""))
        assertEquals("recentCalls|2|false", asked("recent_calls", """{"count":2.9,"missed":1}"""))
        assertEquals("recentCalls|5|false", asked("recent_calls", """{"count":"many","missed":null}"""))
        assertEquals("recentCalls|2|false", asked("recent_calls", """{"count":"2.9","missed":"yes"}"""))
        assertEquals("calendar|0|1", asked("calendar", """{"from":null,"days":null}"""))
        assertEquals("calendar|-7|14", asked("calendar", """{"from":-30,"days":1e3}"""))
        assertEquals("weather||1", asked("weather", "{}"))
        assertEquals("weather|Roma|2", asked("weather", """{"place":"Roma","days":2.0}"""))
        assertEquals("findPhone|true", asked("find_phone", """{"stop":"True"}"""))
        assertEquals("findPhone|false", asked("find_phone", """{"stop":0}"""))
        val at = LocalDateTime.of(2030, 1, 2, 9, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("remind|Call Anna|$at", asked("set_reminder", """{"text":" Call Anna ","time":"2030-01-02T09:30"}"""))
        assertEquals("a space and seconds", "remind|Call Anna|$at", asked("set_reminder", """{"text":"Call Anna","time":"2030-01-02 09:30:00"}"""))
        assertEquals("remind|Milk|none", asked("set_reminder", """{"text":"Milk","time":null}"""))
        assertEquals("a Z is UTC", "remind|Milk|1893576600000", asked("set_reminder", """{"text":"Milk","time":"2030-01-02T09:30Z"}"""))
        assertEquals("! the time \"tomorrow\" is not understood; give it as 2026-12-20T18:30", asked("set_reminder", """{"text":"Milk","time":"tomorrow"}"""))
        assertEquals("! that time has passed; ask the wearer when", asked("set_reminder", """{"text":"Milk","time":"2001-01-01T10:00"}"""))
        assertEquals("! nothing to remind of; ask the wearer what", asked("set_reminder", """{"time":"2030-01-02T09:30"}"""))
        assertEquals("reminders", asked("reminders", "{}"))
        assertEquals("forgetReminder|milk", asked("delete_reminder", """{"text":" milk "}"""))
    }

    // --- the glasses' --------------------------------------------------------

    @Test fun `the glasses' tools`() {
        val known = Private.static(Class.forName("com.macedonga.visor.data.assistant.GlassesToolsKt"), "KNOWN") as Map<*, *>
        val box = Seams.glassesTools(known.keys.map { "com.meta.$it" } + listOf("web.app/do it", "com.meta.getVolume", "x.getVolume")) { _, _ -> ToolResult("", false) }!!
        Golden.check("handed/glasses", "[" + box.tools.joinToString(",") { """{"name":"${it.short}","full":"${it.full}","help":"${it.help}","generic":${it.generic},"schema":${Seams.schema(it)}}""" } + "]")
    }

    @Test fun `the glasses' descriptions`() {
        val d = Seams.described(
            """{"result":{"tools":[{"name":"a.b.c","description":"C \/ c","inputSchema":{"type":"object","properties":{"z":{"type":"number","minimum":1.0},"a":{"type":["string","null"],"default":null}}}},
            {"name":"t","title":"Title","inputSchema":"no"},{"name":"bare"},{"description":"no name"},"x",null,{"name":7,"description":8},{"name":"z.c","description":"second"}]}}""",
        )
        assertEquals(setOf("a.b.c", "c", "t", "bare", "7", "z.c"), d.keys)
        assertEquals(listOf("C / c", "C / c", "Title", "The glasses' tool bare.", "8", "second"), listOf("a.b.c", "c", "t", "bare", "7", "z.c").map { d.getValue(it).first })
        Golden.same("""{"type":"object","properties":{"z":{"type":"number","minimum":1.0},"a":{"type":["string","null"],"default":null}}}""", d.getValue("c").second)
        Golden.same("""{"type":"object"}""", d.getValue("t").second)
        for (none in listOf("", "[]", "{}", """{"result":null}""", """{"result":{"tools":{}}}""", """{"error":{"message":"x"}}""")) assertEquals(none, 0, Seams.described(none).size)
        assertEquals("a null description", "The glasses' tool n.", Seams.described("""{"result":{"tools":[{"name":"n","description":null}]}}""").getValue("n").first)
    }

    @Test fun `the glasses' answers`() {
        fun read(json: String) = json.toGlassesResult().let { (if (it.isError) "! " else "") + it.text }
        assertEquals("a / b\nc", read("""{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"a \/ b"},{"type":"image"},5,{"text":""},{"text":"c"}]}}"""))
        assertEquals("! boom", read("""{"error":{"code":-1,"message":"boom"},"result":{"content":[]}}"""))
        assertEquals("! failed", read("""{"error":{}}"""))
        assertEquals("! no", read("""{"result":{"isError":"true","content":[{"text":"no"}]}}"""))
        assertEquals("done", read("""{"result":{}}"""))
        assertEquals("done", read("""{"error":null,"result":{"content":null,"isError":null}}"""))
        assertEquals("5", read("""{"result":{"content":[{"text":5}]}}"""))
        assertEquals("{\"a\":1}", read("""{"result":{"content":[{"text":{"a":1}}]}}"""))
        assertEquals("! no result from the glasses", read("""{"result":"ok"}"""))
        for (bad in listOf("", "text", "[]")) assertEquals("! unreadable answer from the glasses", read(bad))
        assertEquals("a null text", "done", read("""{"result":{"content":[{"text":null}]}}"""))
    }

    // --- VDK apps' -----------------------------------------------------------

    @Test fun `an app's tools and their calls`() = runBlocking {
        val kit = reach().kitTools()
        val schema = """{"type":"object","properties":{"z":{"type":"integer","default":1.0,"enum":[1,2.5]},"a":{"type":"string","pattern":"a\/b\\d"}},"required":["z"],"additionalProperties":false,"x-null":null}"""
        val calls = Collections.synchronizedList(ArrayList<Pair<String, String>>())
        val offer = launch(Dispatchers.Default) {
            kit.offer("app.one", listOf(ToolSpec("play", "Plays \"it\" / now", Golden.parse(schema)), ToolSpec("stop", "Stops"))).collect { call ->
                calls += call.tool to call.arguments.toString()
                kit.answer("app.one", ToolAnswer(call.id, "done / ${calls.size}", call.tool == "stop"))
            }
        }
        val tools = await("the offer") { kit.tools().takeIf { it.isNotEmpty() } }
        assertEquals(listOf("play", "stop"), tools.map { it.name })
        assertEquals("[app.one] Plays \"it\" / now", tools[0].help)
        Golden.same(schema, Seams.schema(tools[0]))
        Golden.same("""{"type":"object"}""", Seams.schema(tools[1]))
        assertEquals(ToolResult("done / 1", false), Seams.run(tools[0], """{"z":1.0,"a":"è \/","n":null,"deep":{"l":[1,"1",true]},"big":4102444800000}"""))
        Golden.same("""{"z":1,"a":"è /","n":null,"deep":{"l":[1,"1",true]},"big":4102444800000}""", calls[0].second)
        assertEquals(ToolResult("done / 2", true), Seams.run(tools[1], "{}"))
        assertEquals("stop" to "{}", calls[1])
        offer.cancel()
    }

    // --- webhooks ------------------------------------------------------------

    private fun dispatcher(routes: Routes) = Dispatcher("9.9", object : Gate {
        override fun admit(uid: Int): Caller? = null
        override fun granted(caller: Caller) = setOf(Scope.CAMERA)
        override fun grants() = emptyMap<String, Set<Scope>>()
        override fun setGranted(packageName: String, scopes: Set<Scope>) = false
        override fun greeted(caller: Caller, hello: Hello) = Unit
    }, routes) {}

    @Test fun `a webhook's events`() {
        FakeHttp.start { FakeHttp.Reply(204, "") }
        val clients = reach().networkClients()
        val hook = NetworkClient("home/1", setOf(Scope.CAMERA), "ab".repeat(32), "https://hook.test/a", listOf("captures.available", "captures.imported"))
        clients.restore(true, false, listOf(hook))
        val routes = Routes()
        routes.stream(Topics.CAPTURES_AVAILABLE) { _, _ -> flowOf(Capture("c/1", CaptureType.PHOTO, 1_700_000_000_000, 5)) }
        routes.stream(Topics.CAPTURES_IMPORTED) { _, _ -> flowOf(Capture("c/2", CaptureType.VIDEO, uri = "content://media/1")) }
        reach().kitWebhooks().start(dispatcher(routes))
        awaitTrue("two posts") { FakeHttp.requests.size == 2 }
        for (post in FakeHttp.requests.sortedBy { it.body.contains("captures.imported") }) {
            val topic = if ("captures.imported" in post.body) "imported" else "available"
            Golden.check("kit/webhook-$topic", post.body, normalise = { Golden.hide(it, "time", Golden.MILLIS) })
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hook.tokenHash.toByteArray(), "HmacSHA256")) }
            // Over the very bytes sent, however they are spaced or escaped.
            assertEquals("sha256=" + mac.doFinal(post.body.toByteArray()).joinToString("") { "%02x".format(it) }, post.header("X-Visor-Signature"))
            assertEquals("https://hook.test/a" to "application/json", post.url to post.header("Content-Type"))
        }
        clients.setOn(false)
    }
}
