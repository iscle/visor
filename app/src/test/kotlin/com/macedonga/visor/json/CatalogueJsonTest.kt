package com.macedonga.visor.json

import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.data.glasses.settings.loadSpecs
import com.macedonga.visor.domain.model.settings.Control
import com.macedonga.visor.domain.model.settings.ProtoSchema
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.presentation.settings.FlagsViewModel
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The catalogues the app ships (settings, MobileConfig notes) and the two settings whose value is JSON or described by it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogueJsonTest {
    @Before fun keys() = FakeKeystore.install()

    // --- settings_ui.json ----------------------------------------------------

    private fun p(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is String -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Collection<*> -> JsonArray(v.map(::p))
        is Control.Option -> row("value" to v.value, "label" to v.label, "hidden" to v.hidden, "detail" to v.detail, "products" to v.products, "notProducts" to v.notProducts)
        is Control.BitField -> row("label" to v.label, "shift" to v.shift, "width" to v.width, "options" to v.options)
        is Control -> control(v)
        is ProtoSchema -> row(
            "root" to v.root, "readOnly" to v.readOnly,
            "messages" to v.messages.map { (name, fields) -> listOf(name) + fields.map { "${it.number} ${it.label} ${it.type} ${it.ref} ${it.repeated}" } },
            "enums" to v.enums.map { (name, options) -> listOf(name) + options.map { "${it.value} ${it.label}" } },
        )
        else -> error("$v")
    }

    /** What is as it always is (false, null, nothing) is left out, to keep the golden readable. */
    private fun row(vararg of: Pair<String, Any?>) =
        JsonObject(of.filterNot { (_, v) -> v == null || v == false || v is Collection<*> && v.isEmpty() && v !is List<*> }.associate { (k, v) -> k to p(v) })

    private fun control(c: Control) = when (c) {
        is Control.Choice -> row("is" to "choice", "options" to c.options)
        is Control.Range -> row("is" to "range", "min" to c.min, "max" to c.max, "step" to c.step, "unit" to c.unit)
        is Control.Number -> row("is" to "number", "unit" to c.unit, "min" to c.min, "max" to c.max)
        is Control.Text -> row("is" to "text", "max" to c.max, "what" to c.what)
        is Control.App -> row("is" to "app", "role" to c.role, "extra" to c.extra)
        is Control.PhoneList -> row("is" to "phones", "separator" to c.separator)
        is Control.Bits -> row("is" to "bits", "fields" to c.fields)
        is Control.Structured -> row("is" to "structured", "format" to c.format, "schema" to Seams.protoSchema(c))
        Control.Toggle -> row("is" to "toggle")
        Control.Locale -> row("is" to "locale")
        Control.Schedule -> row("is" to "schedule")
        Control.ReadOnly -> row("is" to "read only")
    }

    private fun spec(s: SettingSpec) = row(
        "key" to s.key, "label" to s.label, "note" to s.note, "group" to s.group, "control" to s.control,
        "invert" to s.invert, "confidence" to s.confidence, "products" to s.products, "notProducts" to s.notProducts,
    )

    @Test fun `every setting in the catalogue`() {
        val specs = loadSpecs()
        assertEquals(370, specs.size)
        assertTrue(specs.all { (k, v) -> k == v.key })
        Golden.check("catalogue/settings", JsonArray(specs.values.map(::spec)))
    }

    /** The catalogue as a phone in [language] reads it: the language is settled once, when the class loads, so it loads again here. */
    private fun catalogue(language: String): List<SettingSpec> {
        val name = "com.macedonga.visor.data.glasses.settings.SettingSpecKt"
        val app = Class.forName(name).classLoader!!
        val own = object : ClassLoader(app) {
            val type: Class<*> = app.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes().let { defineClass(name, it, 0, it.size) }
        }
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag(language))
        try {
            @Suppress("UNCHECKED_CAST")
            return (Private.call(own.type, "loadSpecs") as Map<String, SettingSpec>).values.toList()
        } finally {
            Locale.setDefault(before)
        }
    }

    private fun texts(json: JsonElement): List<String> = when (json) {
        is JsonObject -> json.values.flatMap(::texts)
        is JsonArray -> json.flatMap(::texts)
        is JsonPrimitive -> listOf(json.content)
    }

    @Test fun `the catalogue's translations`() {
        val english = catalogue("en").map(::spec)
        assertEquals(loadSpecs().values.map(::spec), english)
        for (language in listOf("it", "ru", "zh")) {
            val there = catalogue(language).map(::spec)
            val pairs = english.zip(there).flatMap { (e, t) ->
                val (a, b) = texts(e) to texts(t)
                assertEquals(a.size, b.size)
                a.zip(b).filter { it.first != it.second }.map { listOf(it.first, it.second) }
            }
            Golden.check("catalogue/settings-$language", p(pairs))
        }
        // No translation there: the English.
        for (language in listOf("es", "ko", "vi", "de")) assertEquals(language, english, catalogue(language).map(::spec))
    }

    @Test fun `a setting as hand-written JSON`() {
        fun read(json: String) = spec(Seams.spec(json)).toString()
        fun of(control: String) = Seams.spec("""{"key":"k","label":"L","group":"G","control":$control}""").control
        Golden.same("""{"key":"k","label":"L \/ l","group":"G","control":{"is":"toggle"},"confidence":"low"}""", read("""{"key":"k","label":"L \/ l","group":"G","control":{"type":"toggle"},"new":[]}"""))
        // The phone's language first (English here), and an empty text is none.
        Golden.same(
            """{"key":"5","label":"Mine","note":"null","group":"G","control":{"is":"toggle"},"invert":true,"confidence":"high","products":[1,2],"notProducts":[3]}""",
            read("""{"key":5,"label":"L","label_en":"Mine","label_xx":"No","note":null,"note_en":"","group":"G","control":{"type":"toggle"},"invert":"true","confidence":"high","products":[1,"2",2],"not_products":[3]}"""),
        )
        assertEquals(Control.ReadOnly, of("""{"type":"something new"}"""))
        assertEquals(Control.Range(0.0, 1.5, 1.0, ""), of("""{"type":"range","min":0,"max":"1.5"}"""))
        assertEquals(Control.Number("s", 0, null), of("""{"type":"number","unit":"s","min":0.9}"""))
        assertEquals(Control.Number("", null, 4_102_444_800_000), of("""{"type":"number","max":4102444800000}"""))
        assertEquals(Control.Text(100, ""), of("""{"type":"text"}"""))
        assertEquals(Control.PhoneList(","), of("""{"type":"phone_list"}"""))
        assertEquals(Control.App("sms", listOf(Control.Option("1", "One", detail = "D"))), of("""{"type":"app","role":"sms","extra":[{"value":1,"label":"One","detail":"D"}]}"""))
        assertEquals(Control.Bits(listOf(Control.BitField("B", 3, 1, emptyList()))), of("""{"type":"bits","fields":[{"label":"B","shift":3}]}"""))
        assertNull("no schema", Seams.protoSchema(of("""{"type":"structured","format":"f"}""") as Control.Structured))
        for (bad in listOf("{}", "[]", "5", """{"type":"choice"}""", """{"type":"range","min":0}""", """{"type":"number","min":null}""", """{"type":"choice","options":[{"value":"v"}]}""", """{"type":"choice","options":["v"]}""", """{"type":"structured"}""")) {
            assertTrue(bad, runCatching { of(bad) }.isFailure)
        }
        for (bad in listOf("{}", """{"key":"k","group":"G","control":{"type":"toggle"}}""", """{"key":"k","label":"","group":"G","control":{"type":"toggle"}}""", """{"key":"k","label":"L","group":"G","control":{"type":"toggle"},"products":["x"]}""")) {
            assertTrue(bad, runCatching { Seams.spec(bad) }.isFailure)
        }
    }

    @Test fun `an encoded setting's layout`() {
        Golden.same(
            """{"root":"R","readOnly":true,"messages":[["R","1 A int null false","2 B message M true"],["M"]],"enums":[["E","0 Zero"]]}""",
            p(Seams.protoSchema("""{"root":"R","read_only":"true","messages":{"R":[{"n":"1","label":"A","type":"int","ref":""},{"n":2,"label":"B","type":"message","ref":"M","repeated":true}],"M":[]},"enums":{"E":[{"v":0,"label":"Zero"}]}}""")).toString(),
        )
        for (none in listOf("{}", """{"root":""}""", """{"root":"R"}""", """{"root":"R","messages":[]}""")) assertNull(none, Seams.protoSchema(none))
        for (bad in listOf("""{"root":"R","messages":{"R":{}}}""", """{"root":"R","messages":{"R":[{"n":1}]}}""", """{"root":"R","messages":{},"enums":{"E":[5]}}""")) assertTrue(bad, runCatching { Seams.protoSchema(bad) }.isFailure)
    }

    // --- the camera's calendar -------------------------------------------------

    private val editor = Class.forName("com.macedonga.visor.presentation.settings.components.ScheduleEditorKt")
    private fun calendar(json: String?): Any? = Private.call(editor, "parseCalendar", json)
    private fun again(json: String?): String = Private.call(editor, "toJson", calendar(json)!!) as String

    @Test fun `the camera's calendar`() {
        val whole = """{"version":3,"default":"work \/ è","profiles":{"work \/ è":{"settings":[{"name":"a","type":"bool","arg":true},{"name":"b","type":"int","arg":4102444800000}]},"off":{"settings":[]}},
            "schedule":[{"day":"tue","start":"08:15","end":"12:00","profile":"off"}]}"""
        // The glasses read it: names in the order they came.
        Golden.same(whole, again(whole), ordered = true)
        Golden.same("""{"version":1,"default":"","profiles":{},"schedule":[]}""", again(null), ordered = true)
        for (empty in listOf("", " ", "{}", """{"profiles":null,"schedule":{},"default":null}""")) Golden.same("""{"version":1,"default":"","profiles":{},"schedule":[]}""", again(empty))
        // What is missing gets its default, and a profile nobody knows is none.
        Golden.same(
            """{"version":2,"default":"","profiles":{"p":{"settings":[{"name":"a","type":"bool","arg":true},{"name":"b","type":"bool","arg":false},{"name":"c","type":"int","arg":7},{"name":"d","type":"int","arg":0},{"name":"5","type":"int","arg":1}]},"q":{"settings":[]}},
            "schedule":[{"day":"mon","start":"09:00","end":"17:00","profile":""},{"day":"1","start":"null","end":"17:00","profile":"p"}]}""",
            again("""{"version":"2","default":"gone","new":1,"profiles":{"p":{"settings":[{"name":"a","arg":"true"},{"name":"b","arg":1},{"name":"c","type":"int","arg":"7"},{"name":"d","type":"int","arg":true},{"name":5,"type":"int","arg":1.9}]},"q":{}},
            "schedule":[{},{"day":1,"start":null,"profile":"p"}]}"""),
        )
        for (bad in listOf("x", "[]", "{", """{"profiles":{"p":5}}""", """{"profiles":{"p":{"settings":[{}]}}}""", """{"schedule":[5]}""")) assertNull(bad, calendar(bad))
    }

    // --- the MobileConfig notes ---------------------------------------------------

    @Test fun `the notes on the flags`() {
        val r = reach()
        val model = FlagsViewModel(r.glassesConfig(), r.glassesConnection(), context)
        val notes = await("the notes") { model.notes.value.takeIf { it.isNotEmpty() } }
        val file = Golden.parse(context.assets.open("mobileconfig_notes.json").bufferedReader().use { it.readText() }).jsonObject
        assertEquals(file.keys, notes.keys)
        for ((key, note) in notes) {
            val o = file.getValue(key).jsonObject
            assertEquals(key, listOf(o["product"], o["does"], o["change"]).map { it?.jsonPrimitive?.contentOrNull?.ifEmpty { null } }, listOf(note.product, note.does, note.change))
        }
    }
}
