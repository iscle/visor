package com.macedonga.visor.json

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import com.macedonga.visor.AppDisk
import com.macedonga.visor.FakeHttp
import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.JsonReach
import com.macedonga.visor.Pb
import com.macedonga.visor.Wire
import com.macedonga.visor.data.assistant.asBytes
import com.macedonga.visor.data.assistant.asText
import com.macedonga.visor.data.glasses.connection.SessionHost
import com.macedonga.visor.data.glasses.protocol.Band
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.glasses.session.SessionEvent
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.internet.BloksRelay
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.maps.PlaceSearch
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.phone.PhoneCalls
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.webapps.Panels
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.model.band.BandMotion
import com.macedonga.visor.domain.model.settings.ConfigNote
import com.macedonga.visor.domain.model.settings.ConfigWrite
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.kit.protocol.GlassesSetting
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.MotionSample
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.SettingKind
import com.macedonga.visor.kit.protocol.Vector3
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.Routes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The glasses' services that carry JSON over the link or fetch it for them, each answering over a real link in memory. */
@OptIn(KitInternal::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ServicesJsonTest {
    private val thrift = Thrift()

    @Before fun keys() = FakeKeystore.install()

    private val glasses = FakeGlasses()
    private val r: JsonReach by lazy { reach() }

    private suspend fun Responder.ask(service: Int, type: Int, payload: ByteArray) = respond(FakeGlasses.message(service, type, payload), glasses.phone)
    private fun allow(vararg permission: String) = shadowOf(context as Application).grantPermissions(*permission)
    private fun gunzip(b: ByteArray) = GZIPInputStream(b.inputStream()).readBytes()
    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Meta's GraphQL answers [json]; its login is taken as done. */
    private fun meta(json: String) {
        r.metaLogin().restoreLogin("FRLA", "d")
        r.metaLogin().source.holdToken(Token("ar-test"))
        FakeHttp.ok(json, json)
    }

    /** The query Visor sent to Meta, its variables unfolded. */
    private fun asked(vararg unfold: String): JsonElement {
        val form = FakeHttp.requests.last().body.split('&').associate { p -> p.split('=').map { URLDecoder.decode(it, "UTF-8") }.let { it[0] to JsonPrimitive(it[1]) } }
        return Golden.unfold(JsonObject(form), "variables", *unfold)
    }

    private fun place(lat: Double, lon: Double) {
        allow(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = context.getSystemService(LocationManager::class.java)
        for (p in lm.allProviders) shadowOf(lm).setLastKnownLocation(p, Location(p).apply { latitude = lat; longitude = lon; time = 1 })
    }

    // --- svc43, Meta's screens -------------------------------------------------

    private fun bloks(app: String, params: Map<String, String>, ratio: Double = 2.0, prebundled: Boolean = false) =
        Wire.message { bytes(1, Wire.message { string(1, "ver/1"); double(2, ratio); bytes(3, Wire.message { string(1, "design"); string(2, "dark"); string(2, "a/b") }) }); string(3, app) } + params.entries.fold(ByteArray(0)) { b, (k, v) -> b + Wire.message { bytes(4, Wire.message { string(1, k); string(2, v) }) } } +
            Wire.message { varint(5, if (prebundled) 1 else 0) }

    private val inner = """{"data_type":"WEATHER","server_params":{"n":1.0,"u":"a\/b"}}"""

    @Test fun `bloks relay - a screen from Meta`() = runBlocking {
        meta("""{"data":{"n":null,"field":{"count":3,"text":"not it","bundle":"{\"layout\":{\"a\":\"b\\/c\",\"n\":1.0}}","x":"{}"}}}""")
        r.bloksRelay().ask(BloksRelay.SVC, 9, bloks("com.bloks.www.AppQuery", mapOf("params" to inner, "other" to "è \"x\"")))
        val answer = glasses.next()
        assertEquals(10, answer.info.messageType)
        assertEquals("the bundle as Meta wrote it", """{"layout":{"a":"b\/c","n":1.0}}""", gunzip(fields(answer.payload).bytes(1)).decodeToString())
        val sent = asked()
        Golden.check("bloks/component", Golden.strings(sent) { it }) { j -> opened(j) }
        meta("""{"data":{"f":{"b":"{}"}}}""")
        r.bloksRelay().ask(BloksRelay.SVC, 11, bloks("com.bloks.www.AppAction", emptyMap(), ratio = 1.75, prebundled = true))
        assertEquals(12, glasses.next().info.messageType)
        Golden.check("bloks/action", asked()) { j -> opened(j) }
    }

    /** variables.params.params: JSON in JSON, whose own "params" is the text the Display gave. */
    private fun opened(json: JsonElement): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { (k, v) ->
            if (k == "params" && v is JsonPrimitive) JsonObject(mapOf("JSON in a string" to Golden.parse(v.content))) else opened(v)
        })
        is JsonArray -> JsonArray(json.map(::opened))
        else -> json
    }

    @Test fun `bloks relay - refused by Meta`() = runBlocking {
        for (bad in listOf(
            """{"errors":[{"message":"no"}],"data":{"f":{"b":"{}"}}}""", """{"errors":[]}""", """{"error":{"message":"x"}}""", "{}", "", """{"data":null}""",
            """{"data":{"f":5}}""", """{"data":{"f":{"b":"text"}}}""", """{"data":{"f":{"b":{}}}}""",
        )) {
            meta(bad)
            r.bloksRelay().ask(BloksRelay.SVC, 9, bloks("com.bloks.www.AppQuery", emptyMap()))
            val m = glasses.next()
            assertEquals(bad, 0xC004, m.info.errorId)
        }
    }

    @Test fun `briefing cards - kept, shown, and their detail and clicks`() = runBlocking {
        val cards = r.briefingCards()
        cards.set("app.one", "c/1", "Card \"one\"", "heart", Layout { text("Front / è") }, Layout { text("Inside"); button("go/1", "Go") })
        cards.set("app.one", "c2", "Two", "heart", Layout { text("2") }, null)
        Golden.check("stored/briefing-cards", File(context.filesDir, "briefing_cards.json").readText()) { Golden.unfold(it, "payload").let { j -> emptyOr(j, "detail") } }
        val again = restarted().briefingCards().all.value
        assertEquals(cards.all.value.map { listOf(it.app, it.id, it.name, it.icon, it.payload, it.detail, it.key) }, again.map { listOf(it.app, it.id, it.name, it.icon, it.payload, it.detail, it.key) })
        assertNull(again[1].detail)

        val key = cards.all.value[0].key
        r.bloksRelay().ask(BloksRelay.SVC, 9, bloks("com.bloks.www.GlanceablesDetailQuery", mapOf("params" to """{"data_type":"$key","x\/y":1}""")))
        Golden.check("bloks/card-detail", gunzip(fields(glasses.next().payload).bytes(1)).decodeToString()) { Golden.unfold(it, "payload") }

        val click = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { cards.clicks.first().id }
        r.bloksRelay().ask(BloksRelay.SVC, 11, bloks("com.bloks.www.visor.card_click", mapOf("params" to """{"server_params":{"card":"$key","id":"go\/1"}}""")))
        Golden.check("bloks/card-click", gunzip(fields(glasses.next().payload).bytes(1)).decodeToString())
        assertEquals("go/1", click.soon())
        // Nobody's card: the same answer, and no click.
        for (p in listOf("", "[]", "{}", """{"server_params":null}""", """{"server_params":{"card":"$key"}}""", """{"server_params":{"card":"x","id":"y"}}""")) {
            r.bloksRelay().ask(BloksRelay.SVC, 11, bloks("com.bloks.www.visor.card_click", mapOf("params" to p)))
            assertEquals(p, 12, glasses.next().info.messageType)
        }
    }

    /** [Golden.unfold] for a text that may be empty. */
    private fun emptyOr(json: JsonElement, key: String): JsonElement = JsonArray((json as JsonArray).map { e ->
        JsonObject(e.jsonObject.mapValues { (k, v) -> if (k == key && v != JsonPrimitive("")) Golden.parse((v as JsonPrimitive).content) else v })
    })

    @Test fun `briefing cards - older and damaged files`() {
        val file = File(context.filesDir, "briefing_cards.json")
        file.writeText("""[{"app":"a","id":1,"name":"n","icon":"i","payload":"{}","new":1}]""")
        assertEquals(listOf("a", "1", null), restarted().briefingCards().all.value.single().run { listOf(app, id, detail) })
        for (bad in listOf("", "{}", """[{"app":"a"}]""")) {
            file.writeText(bad)
            assertEquals(bad, 0, restarted().briefingCards().all.value.size)
        }
        file.writeText("""[{"app":"a","id":"1","name":"n","icon":"i","payload":"{}"},5]""")
        assertEquals("only the bad one is lost", 1, restarted().briefingCards().all.value.size)
    }

    // --- svc9002, the Briefing panel -------------------------------------------

    private fun panel(persist: Boolean): ByteArray {
        fun card(id: String, name: String, on: Long, hash: String, panel: Long = 30) =
            Wire.message { bytes(7, Wire.message { string(1, id); string(2, name); varint(4, on); varint(5, panel); string(6, hash) }) }
        return Wire.message { bytes(
            2,
            Wire.message { varint(1, 1); string(4, "ver/1"); string(5, "design") } + card("w/1", "Weather", 1, "h1") + card("s", "Stocks", 0, "h2") + card("o", "Other", 1, "h3", 5) +
                Wire.message { varint(8, if (persist) 1 else 0); string(9, "req/1") },
        ) }
    }

    /** The panel as the Display gets it, as JSON. */
    private fun shown(payload: ByteArray): JsonElement {
        val command = fields(payload)
        val data = fields(command.bytes(10))
        val bloks = fields(gunzip(data.bytes(1)))
        fun s(f: Wire.Fields, n: Int) = JsonPrimitive(f.text(n))
        return JsonObject(mapOf(
            "command" to JsonPrimitive(command.varint(1)),
            "payloads" to JsonArray(bloks.repeatedBytes(1).map { fields(it) }.map { JsonObject(mapOf("id" to s(it, 1), "payload" to Golden.parse(it.text(2)), "hash" to s(it, 3))) }),
            "preview" to s(bloks, 2),
            "cards" to JsonArray(data.repeatedBytes(2).map { fields(it) }.map { JsonObject(mapOf("id" to s(it, 1), "name" to s(it, 2), "on" to JsonPrimitive(it.varint(4)), "hash" to s(it, 6), "icon" to s(it, 7))) }),
            "fresh" to JsonPrimitive(data.varint(3)), "ttl" to JsonPrimitive(data.varint(4)),
        ))
    }

    private val scripts = "\u0085"
    private val hash = "0123456789abcdef0123456789abcdef"

    /** Meta's cards: Weather with a click script on its root, as its servers write them. */
    private fun cards(): String {
        val payload = """{"layout":{"bloks_payload":{"data":[],"tree":{"k":{"$scripts":["(open \"Weather\" \"$hash\" 1.0)"],"t":"a\/b"}}}}}"""
        return """{"data":{"xfb_glanceables":{"l1_payload_list":[{"id":"Weather","content_hash":"h9","payload":${JsonPrimitive(payload)}},{"id":7}],
            "all_glanceables":[{"id":"Weather","name":"Weather \/ it","enabled":"true","icon_uri":"https:\/\/i.test\/w"},{"id":"s","name":"Stocks","enabled":false}],"preview":null,"fresh_ttl":"120","ttl":900}}}"""
    }

    @Test fun `panels - Meta's cards and an app's`() = runBlocking {
        place(45.4561, 9.0)
        meta(cards())
        r.panels().ask(Panels.SVC, 0, panel(persist = true))
        val plain = fields(glasses.next().payload)
        Golden.check("panels/query", asked()) { j -> listOf("timezone", "assistant_locale", "display_locale").fold(j) { a, k -> Golden.hide(a, k, Regex(".+")) } }
        // A payload left out is an empty text, which is no JSON: read here by hand.
        val bloks = fields(gunzip(fields(plain.bytes(10)).bytes(1))).repeatedBytes(1).map { fields(it) }
        assertEquals(listOf("Weather" to "h9", "7" to ""), bloks.map { it.text(1) to it.text(3) })
        assertEquals("", bloks[1].text(2))
        assertEquals("a null preview is none", "", fields(gunzip(fields(plain.bytes(10)).bytes(1))).text(2))

        val card = r.briefingCards().run { set("app.one", "c", "Mine", "heart", Layout { text("Hi") }, Layout { text("In") }); all.value.single() }
        meta(cards().replace(""",{"id":7}""", ""))
        r.panels().ask(Panels.SVC, 0, panel(persist = false))
        val both = glasses.next().payload
        Golden.check("panels/query-fresh", asked()) { j -> listOf("timezone", "assistant_locale", "display_locale").fold(j) { a, k -> Golden.hide(a, k, Regex(".+")) } }
        val mine = fields(gunzip(fields(fields(both).bytes(10)).bytes(1))).repeatedBytes(1).map { fields(it) }.last()
        // The hash is over the very text the Display gets.
        assertEquals(md5(mine.text(2)), mine.text(3))
        Golden.check("panels/both", shown(both)) { j -> Golden.strings(j) { it.replace(mine.text(3), "<md5>").replace(card.detailHash, "<detail md5>") } }
    }

    @Test fun `panels - Meta refuses`() = runBlocking {
        fun said(payload: ByteArray) = fields(payload).let { assertEquals(3L, it.varint(1)); fields(it.bytes(11)).text(1) }
        for ((answer, why) in listOf(
            """{"errors":[{"message":"no \/ no"}]}""" to "no / no", """{"errors":[5]}""" to "Meta refused it", """{"error":{"message":"gone","code":5}}""" to "gone", """{"x":1}""" to """{"x":1}""",
            """{"data":{}}""" to "No value for xfb_glanceables",
        )) {
            meta(answer)
            r.panels().ask(Panels.SVC, 0, panel(false))
            assertEquals(why, said(glasses.next().payload))
        }
        // An app's card shows without Meta's.
        r.briefingCards().set("app.one", "c", "Mine", "heart", Layout { text("Hi") }, null)
        meta("nonsense")
        r.panels().ask(Panels.SVC, 0, panel(false))
        Golden.check("panels/mine-alone", shown(glasses.next().payload)) { Golden.hide(it, "hash", Regex("[0-9a-f]{32}")) }
    }

    // --- svc9000, files for the Display ----------------------------------------

    private fun headersOf(json: String): Map<String, String> = runBlocking {
        FakeHttp.ok("body")
        val encoded = Base64.getEncoder().encodeToString(json.toByteArray())
        val target = Uri.parse("https://cdn.test/a").buildUpon().appendQueryParameter("k", "v").appendQueryParameter("headers", encoded).build()
        val link = Uri.parse("instagram://x").buildUpon().appendQueryParameter("target_url", target.toString()).build()
        r.dataFetcher().ask(DataFetcher.SVC, 0, Wire.message { string(1, link.toString()) })
        assertEquals("body", fields(glasses.next().payload).text(1))
        assertEquals(0, glasses.next().payload.size)
        val sent = FakeHttp.requests.single()
        assertEquals("https://cdn.test/a?k=v", sent.url)
        sent.headers
    }

    @Test fun `data fetcher - the headers in an instagram link`() {
        val none = headersOf("{}")
        assertEquals(mapOf("X-A" to "a/b", "N" to "5", "D" to "1.5", "B" to "true"), headersOf("""{"X-A":"a\/b","N":5,"D":1.5,"B":true}""") - none.keys)
        assertEquals("a null is no header", mapOf("Y" to "1"), headersOf("""{"X":null,"Y":1}""") - none.keys)
        for (bad in listOf("", "[]", "x", "{\"a\":")) assertEquals(bad, none, headersOf(bad))
    }

    // --- svc11006, recent calls --------------------------------------------------

    class CallLogProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
            MatrixCursor(projection!!).apply {
                addRow(arrayOf<Any?>(7L, "Anna \"A\" / è", "+39 1", 3, 1_700_000_000_000, 0, 0, null))
                addRow(arrayOf<Any?>(8L, null, null, 99, 1_600_000_000_000, 61, 1, null))
            }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Test fun `phone calls`() = runBlocking {
        FakeHttp.start { throw IOException() }
        r.phoneCalls().ask(PhoneCalls.SVC, 1, Wire.message { string(1, "r") })
        fields(glasses.next().payload).let { assertEquals(listOf("", 1L), listOf(it.text(2), it.varint(3))) }
        allow(Manifest.permission.READ_CALL_LOG)
        Robolectric.setupContentProvider(CallLogProvider::class.java, "call_log")
        r.phoneCalls().ask(PhoneCalls.SVC, 1, Wire.message { string(1, "r") })
        val f = fields(glasses.next().payload)
        assertEquals(listOf("r", 0L, 1L), listOf(f.text(1), f.varint(3), f.varint(4)))
        // A null name is a null, not a missing key.
        Golden.check("phone/calls", f.text(2))
    }

    // --- svc55072, places -----------------------------------------------------------

    private suspend fun places(answer: FakeHttp.Reply, query: String): Wire.Fields {
        FakeHttp.replies(answer)
        r.placeSearch().ask(PlaceSearch.SVC, 1, Pb.text(1, query))
        return fields(glasses.next().payload)
    }

    @Test fun `places`() = runBlocking {
        val f = places(FakeHttp.Reply(200, """[
            {"osm_type":"node","osm_id":"12345678901","name":"Caffè \/ Nero","lat":"45.5","lon":9,"category":"amenity","type":"fast_food","address":{"road":"Via Roma","house_number":5,"town":"Rho","postcode":20017,"country":"Italia"},"extratags":{"contact:phone":"+39 1"}},
            {"osm_type":"way","osm_id":2,"name":"","display_name":"Duomo, Milano","lat":"45.4","lon":"9.2","category":"building","type":"yes","extratags":null},
            {"name":"","address":{"road":"Via Po"},"lat":"1","lon":"2"},{"name":"no place"},{"lat":"1","lon":"2"}]"""), "caffè")
        fun one(p: Wire.Fields): List<Any> {
            val a = fields(p.bytes(3))
            val at = fields(p.bytes(4))
            return listOf(p.text(1), p.text(2), a.text(1), a.text(2), a.text(4), a.text(5), at.double(1, 0.0), at.double(2, 0.0), p.text(8), p.text(14))
        }
        assertEquals(0L, f.varint(1))
        assertEquals(
            listOf(
                listOf("osm:node/12345678901", "Caffè / Nero", "Via Roma 5", "Rho", "Italia", "20017", 45.5, 9.0, "Fast food", "+39 1"),
                listOf("osm:way/2", "Duomo", "", "", "", "", 45.4, 9.2, "", ""),
                listOf("osm:/0", "Via Po", "Via Po", "", "", "", 1.0, 2.0, "", ""),
            ),
            f.repeatedBytes(2).map { one(fields(it)) },
        )
        assertTrue(FakeHttp.requests.single().url, FakeHttp.requests.single().url.startsWith("https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&extratags=1&limit=10&accept-language="))
    }

    @Test fun `places - a null name is no name`() = runBlocking {
        assertEquals("Real", fields(places(FakeHttp.Reply(200, """[{"name":null,"display_name":"Real, name","lat":"1","lon":"2"}]"""), "x").bytes(2)).text(2))
    }

    @Test fun `places - an answer that is no list`() = runBlocking {
        val f = places(FakeHttp.Reply(200, """{"error":"x"}"""), "x")
        assertEquals(listOf(1L, 0L), listOf(f.varint(1), f.varint(4)))
    }

    @Test fun `places - an element that is no place is left out`() = runBlocking {
        val f = places(FakeHttp.Reply(200, """[5,{"name":"P","lat":"1","lon":"2","address":[],"extratags":null}]"""), "x")
        assertEquals(listOf(0L, listOf("P")), listOf(f.varint(1), f.repeatedBytes(2).map { fields(it).text(2) }))
    }

    // --- svc11004, Maps -------------------------------------------------------------

    @Test fun `maps - whether the Display wants the location`() {
        fun wants(json: String) = Private.call(r.mapsConstellation(), "wantsLocation", json)
        assertEquals(true, wants("""{"channel_options":{"receiveLocation":true,"x":1}}"""))
        assertEquals(true, wants("""{"channel_options":{"receiveLocation":"TRUE"}}"""))
        for (off in listOf("{}", """{"channel_options":null}""", """{"channel_options":{}}""", """{"channel_options":{"receiveLocation":1}}""", """{"channel_options":{"receiveLocation":null}}""", """{"channel_options":[]}""")) assertEquals(off, false, wants(off))
        for (bad in listOf("", "x", "[]", "{")) assertNull(bad, wants(bad))
    }

    // --- svc15, the Display's own tools ------------------------------------------------

    @Test fun `the glasses' tools called over the link`() = runBlocking {
        val a = r.metaAssistant()
        val tools = Seams.glassesTools(a)
        val link = Seams.link(a, glasses.phone, glasses.phone.openChannel(15))

        /** What the glasses were asked, and [answer] given back. */
        suspend fun asked(answer: String): String {
            val event = thrift.loads(glasses.next().payload)
            assertEquals(311L, event[1])
            val json = (thrift.loads(event[2].asBytes())[1]).asText()
            tools.glassesReply(link, ThriftWriter().str(1, answer).done())
            return json
        }

        val call = async(Dispatchers.Default) { Seams.glassesCall(tools, link, "com.meta.setVolume", """{"percent":40.0,"why":"a\/b","n":null}""") }
        Golden.check("assistant/glasses-call", asked("""{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"ok \/ done"}]}}"""))
        assertEquals(ToolResult("ok / done", false), call.soon())

        // The id may come back as text.
        val list = async(Dispatchers.Default) { Seams.describeTools(tools, link, listOf("web.draw")) }
        Golden.check("assistant/glasses-list", asked("""{"id":"2","result":{"tools":[{"name":"web.draw","description":"Draws","inputSchema":{"type":"object"}}]}}"""))
        assertEquals(mapOf("web.draw" to ("Draws" to """{"type":"object"}""")), list.soon())
        // Unreadable ones wait on.
        for (bad in listOf("", "[]", "{}")) tools.glassesReply(link, ThriftWriter().str(1, bad).done())
    }

    // --- the band's motion for an app -------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    @Test fun `an app gets the band's motion, no faster than asked`() = runBlocking {
        AppDisk.leave(Shelf.SETTINGS, "band_shared", "true")
        val r = restarted()
        val readings = Private.get(r.bandLink(), "_motion") as MutableSharedFlow<BandMotion>
        val band = launch(Dispatchers.Default) {
            while (true) { readings.emit(BandMotion(Band.IMU_ACCEL, 1, 1, floatArrayOf(1f, 2f, 3f))); delay(1) }
        }
        val samples = withTimeout(20_000) { (Private.call(r.kitRoutes(), "bandMotion", 50) as Flow<MotionSample>).take(4).toList() }
        band.cancel()
        assertEquals(Vector3(1f, 2f, 3f), samples[0].accelerometer)
        assertTrue(samples.zipWithNext { a, b -> b.time - a.time }.toString(), samples.zipWithNext().all { (a, b) -> b.time - a.time >= 20_000_000 })
    }

    // --- web apps: scans and the rpc in them -----------------------------------------------

    private val magic = byteArrayOf(0x56, 0x44, 0x4B, 0x31)
    private fun frame(id: Int, body: ByteArray, more: Boolean) = magic + byteArrayOf(if (more) 1 else 0) + ByteBuffer.allocate(4).putInt(id).array() + body

    @Test fun `a web app's messages in a scan, and its answers`() = runBlocking {
        val origin = "https://app.test"
        AppDisk.leave(Shelf.SETTINGS, "web_app_bluetooth", """["$origin"]""")
        val kit = restarted().kitWebApps()
        val routes = Routes()
        val written = Channel<Pair<String, String>>(Channel.UNLIMITED)
        routes.answer(Methods.SETTINGS_SET) { _, write -> written.send(write.key to write.value); GlassesSetting(write.key, SettingKind.STRING, write.value, "0") }
        kit.start(Dispatcher("9.9", object : Gate {
            override fun admit(uid: Int): Caller? = null
            override fun granted(caller: Caller) = Methods.all.mapNotNull { it.scope }.toSet()
            override fun grants() = emptyMap<String, Set<Scope>>()
            override fun setGranted(packageName: String, scopes: Set<Scope>) = false
            override fun greeted(caller: Caller, hello: Hello) = Unit
        }, routes) {})
        fun scan(id: Int, json: String, cut: Int = 0) {
            val b = json.toByteArray()
            if (cut > 0) kit.onScan(glasses.phone, FakeGlasses.CHANNEL, "req", frame(id, b.copyOf(cut), more = true))
            kit.onScan(glasses.phone, FakeGlasses.CHANNEL, "req", frame(id, b.copyOfRange(cut, b.size), more = false))
        }
        // Not taken: no JSON, another origin, a session not open.
        scan(1, "nonsense")
        scan(2, """{"origin":"https://other.test","session":"s","open":true}""")
        scan(3, """{"origin":"$origin","session":"s","rpc":{"jsonrpc":"2.0","id":1,"method":"settings.set"}}""")
        scan(4, """{"origin":"https:\/\/app.test","session":"s","open":"true"}""")
        val rpc = """{"jsonrpc":"2.0","id":4102444800000,"method":"settings.set","params":{"key":"a\/b","value":"è \"q\" 1.0"}}"""
        scan(5, """{"origin":"$origin","session":"s","rpc":$rpc}""", cut = 40)
        assertEquals("a/b" to "è \"q\" 1.0", withTimeout(20_000) { written.receive() })
        // JSON in and out again: an id of 2.0 becomes the whole number a request needs.
        scan(6, """{"origin":"$origin","session":"s","rpc":{"id":2.0,"method":"settings.set","params":{"key":"k","value":"v"}}}""")
        assertEquals("k" to "v", withTimeout(20_000) { written.receive() })
        // The answers come back as advertisements of their own.
        var heard = ""
        while ("4102444800000" !in heard) heard = Wire.parse(glasses.next().payload).let { Wire.parse(it.bytes(8)).bytes(2) }.decodeToString()
        Unit
    }

    // --- MobileConfig written to the glasses -------------------------------------------------

    /** A session whose work runs at once over [glasses]. */
    private fun connect(reach: JsonReach) {
        val queue = Channel<suspend (DataXConnection) -> Unit>(Channel.UNLIMITED)
        CoroutineScope(Dispatchers.Default).async { for (w in queue) w(glasses.phone) }
        Private.set(reach.glassesConnection(), "host", object : SessionHost {
            override val events: Flow<SessionEvent> = emptyFlow()
            override val trustComplete = true
            override val credentialReceived = true
            override val handshake: String? = null
            override fun start(scope: CoroutineScope) = Unit
            override suspend fun stop() = Unit
            override fun submit(work: suspend (DataXConnection) -> Unit) { queue.trySend(work) }
        })
    }

    /** Takes the next file the app sends on airship, as the glasses do. */
    private suspend fun airship(reach: JsonReach): ByteArray {
        val receiver = Private.get(reach.glassesConfig(), "airship") as AirshipReceiver
        val offer = glasses.next()
        val size = fields(offer.payload).varint(2)
        val channel = offer.info.channelId and 0x7FFF
        receiver.respond(FakeGlasses.message(20, 2, ByteArray(0), channel), glasses.phone)
        val out = ByteArrayOutputStream()
        while (out.size() < size) glasses.next().takeIf { it.info.messageType == 4 }?.let { out.write(it.payload) }
        while (glasses.next().info.messageType != 6) { /* what is left of the data */ }
        receiver.respond(FakeGlasses.message(20, 7, ByteArray(0), channel), glasses.phone)
        return out.toByteArray()
    }

    @Test fun `web apps allowed to scan - the list sent to the glasses, and the way back kept`() = runBlocking {
        val folder = File(context.filesDir, "mobileconfig/none").apply { mkdirs() }
        val param = "web_on_hn.webapp_ble_scan_allowed_origins"
        val config = r.glassesConfig()
        r.mediaImport().bugReportReader!!(MobileConfig.report("""[{"$param":"[]","value_source":0},{"cfg/one.ratio":1.5,"value_source":0}]""", listOf("7:cfg/one:2:ratio", "9:web_on_hn:0:webapp_ble_scan_allowed_origins"), listOf(longArrayOf(7, 2, 4, 0), longArrayOf(9, 0, 3, 0))))
        connect(r)
        suspend fun allow(url: String, on: Boolean): String {
            val done = async(Dispatchers.Default) { r.webAppBluetooth().allow(url, on) }
            val zip = airship(r)
            assertEquals(ConfigWrite.Sent, done.soon())
            assertEquals(ConfigNote.Kind.SENT, config.state.value.note!!.kind)
            val value = (config.state.value.values.getValue(param) as McValue.Text).value
            val tables = ZipInputStream(zip.inputStream()).use { z -> generateSequence { z.nextEntry }.map { z.readBytes().toString(Charsets.ISO_8859_1) }.toList() }
            assertTrue("in the table as it is", tables.any { value in it })
            return value
        }
        Golden.same("""["https://b.test"]""", allow("https://b.test/page", true))
        Golden.same("""["https://a.test","https://b.test"]""", allow("https://a.test", true))
        Golden.same("""["https://a.test"]""", allow("https://b.test", false))
        assertEquals(setOf("https://a.test"), restarted().webAppBluetooth().allowed.value)
        // From before the first write, and what was written last.
        fun sorted(json: JsonElement) = JsonArray((json as JsonArray).sortedBy { it.toString() })
        Golden.check("stored/glasses-config-baseline", File(folder, "baseline.json").readText(), normalise = ::sorted)
        Golden.check("stored/glasses-config-written", File(folder, "values.json").readText()) { sorted(Golden.unfold(it, param)) }
        assertFalse(File(folder, "baseline.json").readText().contains("a.test"))
    }
}
