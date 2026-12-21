package com.macedonga.visor.json

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import com.macedonga.visor.AppDisk
import com.macedonga.visor.FakeHttp
import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.Pb
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.SVC_TAR
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.band.BandRecord
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.media.Assembly
import com.macedonga.visor.data.media.GalleryIndex
import com.macedonga.visor.data.media.PlaceLog
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.toolkit.ToolkitPair
import com.macedonga.visor.domain.model.apps.KitGrant
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.model.assistant.ActionKind
import com.macedonga.visor.domain.model.assistant.DayLines
import com.macedonga.visor.domain.model.assistant.Memory
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.TurnSource
import com.macedonga.visor.domain.model.display.CaptionLine
import com.macedonga.visor.domain.model.display.CaptionsState
import com.macedonga.visor.domain.model.display.SavedCaptions
import com.macedonga.visor.domain.model.glasses.Hinge
import com.macedonga.visor.domain.model.glasses.PeerBuildInfo
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.FrameStyle
import com.macedonga.visor.domain.model.glasses.GlassesBattery
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.PairSeen
import com.macedonga.visor.domain.model.glasses.Storage
import com.macedonga.visor.domain.model.glasses.Volume
import com.macedonga.visor.domain.model.media.Asset
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.Edit
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.LocationFix
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.testScopes
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** The files and preferences kept as JSON: what is written, what a restart reads back, and what an older or damaged one gives. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoredJsonTest {
    @Before fun keys() {
        FakeKeystore.install()
        FakeHttp.start { throw IOException("no network in tests: $it") }
    }

    private fun file(path: String) = File(context.filesDir, path).apply { parentFile!!.mkdirs() }

    // --- DefaultDiaryRepository ---------------------------------------------------------------

    private val dir get() = file("diary")
    private fun diary() = DefaultDiaryRepository(dir, testScopes())
    private fun at(date: LocalDate) = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val day = LocalDate.of(2026, 3, 4)

    @Test fun `diary - a day with everything, and memories`() {
        val d = diary()
        val whole = TurnRecord(
            "id/1", at(day), "How \"far\"?\n", "È 🗼", TurnProblem.Failed("why / not"), 1200, 1300, 1400, "/p/1.jpg", "/a/1.wav", "c1", TurnSource.entries.last(), "s1",
            listOf("likes tea"), listOf(ToolAction("Home", "light/on", false, ActionKind.of("kind"), "lamp")),
        )
        d.record(whole)
        d.record(TurnRecord("id2", at(day) + 1, "Plain"))
        d.setLines(day, "A day.\nTwo lines.")
        val m = d.remember(" Has a dog / cat ")
        val written = file("diary/days/2026-03-04.json")
        await("the day and the memories") { if (written.exists() && "linesAt" in written.readText() && file("diary/memories.json").exists()) true else null }
        Golden.check("stored/diary-day", written.readText()) { Golden.hide(Golden.hide(it, "linesAt", Golden.MILLIS), "at", Regex("1772\\d{9}")) }
        Golden.check("stored/diary-memories", file("diary/memories.json").readText()) { Golden.hide(Golden.hide(it, "at", Golden.MILLIS), "id", Regex("m[0-9a-f]{6}")) }
        val again = diary()
        assertEquals(d.turns.value, again.turns.value)
        assertEquals(whole, again.turn("id/1"))
        assertEquals(d.lines.value, again.lines.value)
        assertEquals(listOf(m), again.memories.value)
        assertEquals("Has a dog / cat", m.text)
    }

    @Test fun `diary - older and damaged days`() {
        file("diary/days/2026-03-04.json").writeText(
            """{"turns":[{"id":"a","at":"5","question":7,"answer":true,"source":"NEW","modelMs":"12","new":[1]},{"id":"b"},{"at":3},"x",null,{"id":8,"at":2,"playedMs":null,
            "remembered":["x",5],"actions":[{"server":"S","what":"w"},{"ok":"false"}]},{"id":"c","at":9,"question":null,"problem":null}],"lines":"","linesAt":4}""",
        )
        file("diary/days/2026-03-05.json").writeText("""{"lines":"Only lines"}""")
        file("diary/days/2026-03-06.json").writeText("""{"turns":[{"id":"cut","at":""")
        file("diary/days/2026-03-07.json").writeText("")
        file("diary/days/2026-03-08.json").writeText("""{"turns":"x","lines":null}""")
        file("diary/days/notes.json").writeText("""{"turns":[{"id":"n","at":1}]}""")
        file("diary/memories.json").writeText("""[{"id":1,"text":2}]""")
        val d = diary()
        assertEquals(
            listOf(
                TurnRecord("8", 2, "", remembered = listOf("x", "5"), actions = listOf(ToolAction("S", "w", true), ToolAction("", "", false))),
                TurnRecord("a", 5, "7", "true", modelMs = 12), TurnRecord("c", 9, ""),
            ),
            d.turns.value,
        )
        assertEquals(mapOf(LocalDate.of(2026, 3, 5) to DayLines("Only lines", 0)), d.lines.value)
        assertEquals(listOf(Memory("1", "2", 0)), d.memories.value)
        file("diary/memories.json").writeText("""[{"id":"ok","text":"t","at":1},{"id":"no text"}]""")
        assertEquals("one bad memory is passed over", listOf(Memory("ok", "t", 1)), diary().memories.value)
    }

    // --- photos --------------------------------------------------------------

    @Test fun `gallery index`() {
        val g = GalleryIndex(context)
        val all = listOf(
            Kept("h/1", "content://media/1", CaptureType.LIVE, 1_700_000_000_000, 12_345, 33_333, 9_000_000_000, 45.0, -9.123456789012345, Edit(500_000, -1.5f, listOf(0.1f, 0f, 1f, 0.75f))),
            Kept("h2", "content://media/2", CaptureType.PHOTO, 5),
            Kept("h3", "content://media/3", CaptureType.VIDEO, 6, edit = Edit(angle = 2f)),
        )
        all.forEach(g::put)
        g.dismiss("x/1")
        g.dismiss("x2")
        Golden.check("stored/gallery", file("gallery.json").readText())
        Golden.same("""["x/1","x2"]""", file("dismissed.json").readText())
        val again = GalleryIndex(context)
        assertEquals(all, again.entries.value.values.toList())
        assertEquals(setOf("x/1", "x2"), again.dismissed.value)
    }

    @Test fun `gallery index - older and damaged`() {
        file("gallery.json").writeText(
            """[{"handle":"old","uri":"u","type":"PHOTO","takenAt":"7"},{"handle":"no type","uri":"u","takenAt":1},"x",{"handle":"new","uri":"u","type":"HOLOGRAM","takenAt":1},
            {"handle":"e","uri":5,"type":"LIVE","takenAt":1.5,"lat":"1.5","lon":2,"edit":{"crop":[0,0,"1",1,9]},"more":{}},{"handle":"c","uri":"u","type":"LIVE","takenAt":1,"edit":{"angle":1,"crop":[0,0]}},{"handle":"n","uri":"u","type":"PHOTO","takenAt":1,"lat":null}]""",
        )
        file("dismissed.json").writeText("""["a",5,null]""")
        val g = GalleryIndex(context)
        val e = g.entries.value.getValue("e")
        assertEquals(setOf("old", "e"), g.entries.value.keys)
        assertEquals(Kept("old", "u", CaptureType.PHOTO, 7), g.entries.value["old"])
        assertEquals(listOf("5", 1L, 1.5, 2.0, listOf(0f, 0f, 1f, 1f), null), listOf(e.uri, e.takenAt, e.lat, e.lon, e.edit.crop, e.edit.frameUs))
        assertEquals("an edit without an angle", 0f, e.edit.angle)
        g.put(Kept("later", "u", CaptureType.PHOTO, 8))
        assertEquals("it can be saved again", g.entries.value, GalleryIndex(context).entries.value)
        assertEquals(setOf("a", "5"), g.dismissed.value)
        file("gallery.json").writeText("{}")
        file("dismissed.json").writeText("")
        assertEquals(0, GalleryIndex(context).run { entries.value.size + dismissed.value.size })
    }

    @Test fun `place log`() {
        val p = PlaceLog(context)
        p.record(LocationFix(1_700_000_000_000, 45.0, -9.5, 12.5f))
        p.record(LocationFix(1_700_000_900_001, 0.1, 1e-7, 3f))
        Golden.check("stored/places", file("places.json").readText())
        assertEquals(LocationFix(1_700_000_000_000, 45.0, -9.5, 12.5f), PlaceLog(context).near(1_700_000_000_005))
        assertEquals(LocationFix(1_700_000_900_001, 0.1, 1e-7, 3f), PlaceLog(context).near(1_700_000_900_001))
        file("places.json").writeText("""[["5","1.5",2,"3"]]""")
        assertEquals(LocationFix(5, 1.5, 2.0, 3f), PlaceLog(context).near(5))
        file("places.json").writeText("[[5,1,2,3],[6,1")
        assertNull(PlaceLog(context).near(5))
    }

    @Test fun `place log - a bad entry loses only itself`() {
        for (bad in listOf("[6,1]", "null", "[6,1,null,3]", "[\"x\",1,2,3]", "{}")) {
            file("places.json").writeText("[$bad,[5,1,2,3]]")
            assertEquals(bad, LocationFix(5, 1.0, 2.0, 3f), PlaceLog(context).near(6))
        }
    }

    private class Saved { val ids = CopyOnWriteArrayList<String>() }

    private fun assembly(saved: Saved, index: GalleryIndex = GalleryIndex(context)) =
        Assembly(context, reach().albums(), index, PlaceLog(context), {}, { saved.ids += it }, { h, why -> saved.ids += "$h: $why" }, { false }, { _, _ -> true }, testScopes())

    @Test fun `a capture on its way - the note beside its pieces`() {
        val video = Capture("cap", 3074, listOf(Asset("v", 1, 10), Asset("imu", 3, 5)), 1_700_000_000_000_000_000, landscape = true, stabilization = 2)
        val piece = File.createTempFile("piece", "bin").apply { writeText("log") }
        assembly(Saved()).take(video, "imu", piece)
        Golden.check("stored/staging-meta", file("staging/cap/meta.json").readText())
    }

    @Test fun `a capture on its way - read back after a restart`() {
        fun staged(name: String, meta: String) {
            file("staging/$name/main").writeText("not really a video")
            file("staging/$name/meta.json").writeText(meta)
        }
        staged("ok", """{"type":"VIDEO","takenAt":"1700000000000","new":1}""")
        staged("type", """{"takenAt":1}""")
        staged("time", """{"type":"VIDEO","takenAt":"x"}""")
        staged("cut", """{"type":""")
        val saved = Saved()
        val index = GalleryIndex(context)
        assembly(saved, index).saveStragglers(0)
        awaitTrue("four ends") { saved.ids.size == 4 }
        val ok = index.entries.value.getValue("ok")
        assertEquals(listOf(CaptureType.VIDEO, 1_700_000_000_000), listOf(ok.type, ok.takenAt))
        assertEquals(listOf("cut", "ok", "time", "type"), saved.ids.map { it.substringBefore(':') }.sorted())
    }

    // --- timers --------------------------------------------------------------

    @Test fun `timers`() = runBlocking {
        val kept = file("timers.json")
        val glasses = FakeGlasses()
        val tar = Pb.text(1, "t/1") + Pb.int(2, 1) + Pb.text(6, "tè") + Pb.bytes(101, Pb.int(1, 60_000) + Pb.int(2, 4_102_444_800_000))
        val ring = Pb.text(1, "al") + Pb.int(2, 2) + byteArrayOf(0x3A, 2, -1, -2)
        val t = Timers(kept)
        t.respond(FakeGlasses.message(SVC_TAR, 1, Pb.bytes(1, tar)), glasses.phone)
        t.respond(FakeGlasses.message(SVC_TAR, 1, Pb.bytes(1, ring)), glasses.phone)
        Golden.same("""[{"raw":"${Base64.getEncoder().encodeToString(tar)}"},{"raw":"${Base64.getEncoder().encodeToString(ring)}"}]""", kept.readText())

        suspend fun asked(timers: Timers): List<ByteArray> {
            val g = FakeGlasses()
            timers.respond(FakeGlasses.message(SVC_TAR, 7, Pb.bytes(1, ByteArray(0))), g.phone)
            return fields(g.next().payload).repeatedBytes(2)
        }
        val back = asked(Timers(kept))
        assertArrayEquals(tar, back[0])
        assertArrayEquals(ring, back[1])
        kept.writeText("""[{"raw":"${Base64.getEncoder().encodeToString(ring)}","more":1}]""")
        assertEquals(1, asked(Timers(kept)).size)
        for (bad in listOf("", "{}", "[{}]", "[5]")) {
            kept.writeText(bad)
            assertEquals(bad, 0, asked(Timers(kept)).size)
        }
    }

    // --- the glasses' configuration -------------------------------------------

    private val NAMES = """["7:cfg\/one:0:on:1:count:2:ratio:3:text:4:none","8:smartglasses_test_config:0:test_1"]"""

    /** Config 7's five params (bool, int, double, string, bool) and config 8's one. */
    private val PARAMS = listOf(longArrayOf(7, 0, 1, 0), longArrayOf(7, 1, 2, 0), longArrayOf(7, 2, 4, 0), longArrayOf(7, 3, 3, 0), longArrayOf(7, 4, 1, 1), longArrayOf(8, 0, 1, 2))

    @Before fun folder() { File(context.filesDir, "mobileconfig/none").mkdirs() }

    private fun report(values: String?, names: String = NAMES, session: String? = MobileConfig.SESSION) = MobileConfig.report(values, names, PARAMS, session)

    private val VALUES = """[{"cfg\/one.on":true,"value_source":0},{"cfg/one.count":5,"value_source":0},{"cfg/one.ratio":1.0,"value_source":0},{"cfg/one.text":"a\/b \"q\"","value_source":"0"},
        {"cfg/one.none":false,"value_source":1},{"cfg/one.none":true},{"cfg/one.none":null,"value_source":0},{"big":4102444800000,"value_source":0},{"half":0.5,"value_source":0},{"list":[1],"value_source":0}]"""

    @Test fun `glasses configuration - a report read, values written and read back`() {
        val c = reach().glassesConfig()
        reach().mediaImport().bugReportReader!!(report(VALUES))
        val s = c.state.value
        assertEquals(setOf("cfg/one.on", "cfg/one.count", "cfg/one.ratio", "cfg/one.text", "cfg/one.none", "smartglasses_test_config.test_1"), s.params.keys)
        assertEquals(
            mapOf(
                "cfg/one.on" to McValue.Bool(true), "cfg/one.count" to McValue.Int64(5), "cfg/one.ratio" to McValue.Real(1.0),
                "cfg/one.text" to McValue.Text("a/b \"q\""), "big" to McValue.Int64(4_102_444_800_000), "half" to McValue.Real(0.5),
            ),
            s.values - "list",
        )
        assertEquals(McValue.Raw(JsonArray(listOf(JsonPrimitive(1)))), s.values["list"])
        assertNull(s.baseline)
        assertTrue(c.preview(emptyMap()).first.contains("_11111111-2222-4333-8444-555555555555_"))

        val text = Private.call(c, "valuesJson", s.values - "list" + mapOf("cfg/one.count" to McValue.Int64(6), "whole" to McValue.Real(3.0))) as String
        // A name per object, in any order of the objects.
        Golden.check("stored/glasses-config-values", text) { all -> JsonArray((all as JsonArray).sortedBy { it.toString() }) }
        File(context.filesDir, "mobileconfig/none/baseline.json").writeText(text)
        reach().mediaImport().bugReportReader!!(report(null, session = null))
        val again = c.state.value
        // A whole number comes back as a Long, whatever it was.
        assertEquals(McValue.Int64(3), again.baseline!!["whole"])
        assertEquals(listOf(McValue.Int64(6), McValue.Int64(1), McValue.Real(0.5)), listOf("cfg/one.count", "cfg/one.ratio", "half").map { again.baseline[it] })
        assertEquals("a report without values keeps the last", McValue.Int64(5), again.values["cfg/one.count"])
    }

    @Test fun `glasses configuration - a pair without a session gets one, and damaged reports`() {
        val c = reach().glassesConfig()
        reach().mediaImport().bugReportReader!!(report("[]", session = """{"session_id":null}"""))
        val name = c.preview(mapOf("cfg/one.on" to McValue.Bool(true))).first
        Golden.check("stored/glasses-config-session", File(context.filesDir, "mobileconfig/none/session_info.json").readText()) { Golden.hide(it, "session_id", Golden.UUID) }
        assertEquals(88, name.length)
        assertTrue(runCatching { reach().mediaImport().bugReportReader!!(report("[5]")) }.isFailure)
        assertTrue(runCatching { reach().mediaImport().bugReportReader!!(report("[]", names = "{}")) }.isFailure)
        assertTrue(runCatching { reach().mediaImport().bugReportReader!!(report("[]", names = "[\"x:y\"]")) }.isFailure)
    }

    // --- bands, toolkit, apps --------------------------------------------------

    @Test fun `bands`() {
        val band = BandRecord("B/1", "AA:BB:CC:DD:EE:03", byteArrayOf(-1, -2, -3), "S1", byteArrayOf(1, 2, 3))
        reach().bands().save(band)
        reach().bands().save(BandRecord("B2", "a", null, null))
        Golden.check("stored/bands", file("bands.json").readText()) { Golden.hide(it, "key", Regex("[A-Za-z0-9+/]*=*")) }
        val back = restarted().bands().all.value
        assertEquals(listOf("B/1", "B2"), back.map { it.serial })
        assertArrayEquals(byteArrayOf(1, 2, 3), back[0].key)
        assertArrayEquals(byteArrayOf(-1, -2, -3), back[0].publicKey)
        assertEquals(listOf(null, null, null), listOf(back[1].key, back[1].publicKey, back[1].glasses))
    }

    @Test fun `bands - a file that does not read is put aside`() {
        file("bands.json").writeText("""[{"serial":"a"}]""")
        // The app's own graph read the file before this test wrote it.
        val b = restarted().bands()
        assertEquals(0, b.all.value.size)
        b.save(BandRecord("B", "a", null, null))
        assertEquals("""[{"serial":"a"}]""", file("bands.json.bad").readText())
        file("bands.json").writeText("""[{"serial":1,"address":2,"new":3}]""")
        assertEquals(listOf("1", "2", null), restarted().bands().all.value.single().run { listOf(serial, address, glasses) })
    }

    @Test fun `bands - one that does not read loses only itself, and the file is put aside`() {
        val before = """[{"serial":"a"},{"serial":"B1","address":"x","glasses":null},5,{"serial":"B2","address":"y","key":"%%%"}]"""
        file("bands.json").writeText(before)
        val b = restarted().bands()
        assertEquals(listOf(BandRecord("B1", "x", null, null)), b.all.value)
        b.save(BandRecord("B", "a", null, null))
        assertEquals(before, file("bands.json.bad").readText())
        assertEquals(listOf("B1", "B"), restarted().bands().all.value.map { it.serial })
    }

    @Test fun `toolkit`() {
        val t = reach().toolkitStore()
        assertNull(Seams.exportToolkit(t))
        val (_, public) = t.appKey()
        t.allowed = true
        val key = Base64.getEncoder().encodeToString(t.appKey().first.encoded)
        t.save("S/1", ToolkitPair(Base64.getDecoder().decode(key), byteArrayOf(1, -1), 7, byteArrayOf(2), byteArrayOf(3), linkedSetOf("a", "b"), true, 5, null))
        val text = restarted().toolkitStore().let { assertArrayEquals(public, it.appKey().second); Seams.exportToolkit(it)!! }
        Golden.check("stored/toolkit", text) { j -> listOf("app_key", "app_pub", "authority").fold(j) { a, k -> Golden.hide(a, k, Regex("[A-Za-z0-9+/]+=*")) } }
        // Written by an older Visor: no format, no manifest, no devices.
        Seams.importToolkit(t, """{"pairs":{"S":{"authority":"$key","authority_pub":"01","version":"3","salt":"02","group":"03"}}}""")
        val old = t.pair("S")!!
        assertEquals(listOf(3L, emptySet<String>(), false, 1, null, false), listOf(old.version, old.devices, old.granted, old.format, old.manifest, t.allowed))
    }

    @Test fun `network clients`() {
        val c = reach().networkClients()
        c.add("web/1", linkedSetOf(Scope("media.read"), Scope("camera")), "https://hook.test/a", listOf("link", "media"))
        c.add("bare", emptySet(), null, listOf("lost"))
        Golden.check("stored/network-clients", AppDisk.saved(Shelf.SECRETS, "kit_network")) { Golden.hide(it, "hash", Regex("[0-9a-f]{64}")) }
        assertEquals(c.all.value, restarted().networkClients().all.value)
    }

    @Test fun `network clients, kit grants - a damaged entry is dropped alone`() {
        AppDisk.leave(Shelf.SECRETS, "kit_network", """{"on":true,"clients":[{"name":"n"},5,{"name":null,"hash":"h","scopes":[]},{"name":"ok","hash":"h","scopes":["a"]}]}""")
        AppDisk.leave(Shelf.SETTINGS, "kit_grants", """{"a":5,"b":{"scopes":["x"]},"c":{"certificate":null,"scopes":["x"]},"d":{"certificate":"1","scopes":["x"]}}""")
        val r = restarted()
        assertEquals(listOf(NetworkClient("ok", setOf(Scope("a")), "h")), r.networkClients().all.value)
        assertTrue(r.networkClients().on.value)
        assertEquals(mapOf("d" to KitGrant("1", setOf(Scope("x")))), r.kitGrants().all.value)
        for (bad in listOf("null", "\"\"", "[]")) {
            AppDisk.leave(Shelf.SECRETS, "kit_network", bad)
            AppDisk.leave(Shelf.SETTINGS, "kit_grants", bad)
            AppDisk.leave(Shelf.SETTINGS, "kit_web_apps", bad)
            val none = restarted()
            assertEquals(bad, emptyList<NetworkClient>(), none.networkClients().all.value)
            assertEquals(bad, emptyMap<String, KitGrant>(), none.kitGrants().all.value)
            assertEquals(bad, emptyMap<String, Any>(), none.kitWebApps().grants.value)
        }
    }

    @Test fun `apps' grants`() {
        val app = PackageInfo().apply {
            packageName = "app.one"
            signingInfo = Shadow.newInstanceOf(SigningInfo::class.java)
                .also { Shadows.shadowOf(it).setSignatures(arrayOf(Signature("0102"))) }
        }
        Shadows.shadowOf(context.packageManager).installPackage(app)
        val g = reach().kitGrants()
        assertTrue(g.set("app.one", linkedSetOf(Scope("camera"), Scope("media.read"))))
        Golden.check("stored/kit-grants", AppDisk.saved(Shelf.SETTINGS, "kit_grants"))
        assertEquals(setOf(Scope("camera"), Scope("media.read")), restarted().kitGrants().scopesOf("app.one"))
    }

    @Test fun `web apps' grants`() {
        val g = reach().kitWebApps()
        g.setScopes("https://a.test", linkedSetOf(Scope("camera"), Scope("media.read")))
        g.setScopes("https://b.test", setOf(Scope("camera")))
        g.setScopes("https://b.test", emptySet())
        Golden.same("""{"https://a.test":["camera","media.read"]}""", AppDisk.saved(Shelf.SETTINGS, "kit_web_apps"))
        assertEquals(setOf(Scope("camera"), Scope("media.read")), restarted().kitWebApps().scopesOf("https://a.test"))
    }

    // --- the pairs -----------------------------------------------------------

    @Test fun `looks`() {
        val whole = """{"style":"wayfarer","styleName":"Wayfarer \"M\"","color":"black","colorName":"Nero / lucido","lens":"clear","lensName":"Clear","size":"L"}"""
        AppDisk.leave(Shelf.PAIRS, "looks", """{"looks":{"A":$whole,"B":{"style":null,"x":1},"C":5},"lenses":{"A":"my lens"},"noRecord":{"E":5}}""")
        val l = restarted().looks()
        val a = FrameStyle("wayfarer", "Wayfarer \"M\"", "black", "Nero / lucido", "my lens", "my lens", "L")
        assertEquals(mapOf("A" to a, "B" to FrameStyle(null, null, null, null, null, null, null)), l.all.value)
        l.setLens("A", null)
        assertEquals(a.copy(lens = "clear", lensName = "Clear"), l.all.value["A"])
        assertNull(restarted().looks().lensChoice("A"))
    }

    @Test fun `last seen`() {
        val l = reach().lastSeen()
        l.record(
            GlassesState(
                GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:01"), "S1"), link = LinkState.READY, buildInfo = PeerBuildInfo("Meta/x/stella:14/i/1:user/release-keys", "S1"),
                deviceState = DeviceState(battery = GlassesBattery(81, true, "", "", 4.0, 31.0), hinge = Hinge.Closed, storage = Storage(9_000, 30_000), volume = Volume(3, 40, "")),
            ),
        )
        Golden.check("stored/last-seen", AppDisk.saved(Shelf.PAIRS, "pairs_seen")) { Golden.hide(it, "at", Golden.MILLIS) }
        l.rename("S2", "Occhiali \"blu\" / 2")
        val back = restarted().lastSeen().seen.value
        assertEquals(l.seen.value, back)
        assertEquals(PairSeen(81, at = back.getValue("S1").at, folded = true, inCase = true, freeMb = 9_000, volume = 40, temperatureC = 31.0, product = 257), back["S1"])
    }

    @Test fun `last seen - a damaged pair is dropped alone`() {
        AppDisk.leave(Shelf.PAIRS, "pairs_seen", """{"a":{"glasses":50,"temperatureC":20.5,"x":1},"b":"","c":{},"d":{"name":null,"at":null},"e":1}""")
        assertEquals(mapOf("a" to PairSeen(50, temperatureC = 20.5), "c" to PairSeen(), "d" to PairSeen()), restarted().lastSeen().seen.value)
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun `caption transcripts`() {
        val kept = file("captions_transcripts.json")
        val t = reach().captionTranscripts()
        val lines = listOf(CaptionLine("1", "Ciao / \"tutti\"", "it", true, 100), CaptionLine("2", "Hello", null, false, 200))
        (Private.get(reach().captions(), "_state") as MutableStateFlow<CaptionsState>).value = CaptionsState(lines = lines, session = 5)
        awaitTrue("the file") { kept.exists() }
        Golden.check("stored/captions", kept.readText())
        assertEquals(listOf(SavedCaptions(5, lines)), t.saved.value)
        val again = restarted().captionTranscripts()
        awaitTrue("the saved turns") { again.saved.value.isNotEmpty() }
        assertEquals(listOf(SavedCaptions(5, lines.map { it.copy(done = true) })), again.saved.value)

        kept.writeText("""[{"session":"3","lines":[{"id":1,"text":2,"time":"4","source":null}]}]""")
        val odd = restarted().captionTranscripts()
        awaitTrue("the odd turns") { odd.saved.value.isNotEmpty() }
        assertEquals(listOf(SavedCaptions(3, listOf(CaptionLine("1", "2", null, true, 4)))), odd.saved.value)
        for (bad in listOf("", "{}", "[5]", """[{"session":1}]""", """[{"session":1,"lines":[{"id":"1"}]}]""")) {
            kept.writeText(bad)
            assertEquals(bad, emptyList<SavedCaptions>(), Private.call(odd, "read"))
        }
    }

    @Test fun `meta login - what Meta answers, and an ended session`() {
        val m = reach().metaLogin()
        m.restoreLogin("FRLA", "d")
        val token = Token("t1")
        fun ask(answer: String): String? {
            m.source.holdToken(token)
            // A dropped token is exchanged for a new one; a build without Meta's app token fails there instead.
            FakeHttp.start { r -> FakeHttp.Reply(200, if ("graphql" in r.url && r.header("Authorization") == "OAuth t1") answer else """{"access_token":"t2"}""") }
            return runCatching { runBlocking { m.graphql("Name", "123", "{}") } }.getOrNull()
        }
        // The answer goes on as it came, errors too.
        for (as_is in listOf("""{"data":{"a":"b\/c"}}""", """{"error":{"code":1}}""", """{"error":"190"}""", """{"error":null}""", """{"error":{"code":null}}""", "<html>", "")) {
            assertEquals(as_is, ask(as_is))
            assertEquals(as_is, token, m.source.heldToken())
        }
        for (ended in listOf("""{"error":{"code":190}}""", """{"error":{"code":"190","message":"x"},"data":null}""")) {
            assertFalse(ended, ask(ended) == ended)
            assertFalse(ended, m.source.heldToken() == token)
        }
    }
}
