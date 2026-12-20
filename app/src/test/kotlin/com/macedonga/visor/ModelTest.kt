package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRun
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.asAnswer
import com.macedonga.visor.domain.model.assistant.date
import com.macedonga.visor.domain.model.assistant.onlyActed
import com.macedonga.visor.domain.model.glasses.Battery
import com.macedonga.visor.domain.model.glasses.BundleState
import com.macedonga.visor.domain.model.glasses.CAMERA_VIDEO_STARTED
import com.macedonga.visor.domain.model.glasses.CaseBattery
import com.macedonga.visor.domain.model.glasses.ConnectFailure
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.Diagnosis
import com.macedonga.visor.domain.model.glasses.Fingerprint
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.Mood
import com.macedonga.visor.domain.model.glasses.diagnose
import com.macedonga.visor.domain.model.glasses.hasCamera
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.glasses.isDisplayProduct
import com.macedonga.visor.domain.model.glasses.levelPercent
import com.macedonga.visor.domain.model.glasses.moodOf
import com.macedonga.visor.domain.model.glasses.parseBuild
import com.macedonga.visor.domain.model.glasses.productId
import com.macedonga.visor.domain.model.glasses.productName
import com.macedonga.visor.domain.model.glasses.restingMood
import com.macedonga.visor.domain.model.glasses.shownBattery
import com.macedonga.visor.domain.model.glasses.stateAfter
import com.macedonga.visor.domain.model.glasses.words
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.PhoneItem
import com.macedonga.visor.domain.model.media.PhoneShot
import com.macedonga.visor.domain.model.media.exposureWords
import com.macedonga.visor.domain.model.media.moments
import com.macedonga.visor.domain.model.media.title
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.GLASSES_LANGUAGES
import com.macedonga.visor.domain.model.settings.PARTNER_LANGUAGES
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import com.macedonga.visor.domain.model.settings.languageOfVoice
import com.macedonga.visor.domain.model.settings.matches
import com.macedonga.visor.domain.model.settings.ownName
import com.macedonga.visor.domain.model.settings.runFor
import com.macedonga.visor.domain.model.setup.ProvisionStep
import com.macedonga.visor.domain.model.setup.words
import com.macedonga.visor.domain.util.objects
import com.macedonga.visor.domain.util.strings
import com.macedonga.visor.presentation.assistant.awaiting
import com.macedonga.visor.presentation.common.copy
import com.macedonga.visor.presentation.gallery.GalleryItem
import com.macedonga.visor.presentation.gallery.aspect
import com.macedonga.visor.presentation.gallery.duration
import com.macedonga.visor.presentation.language.unavailableLanguageSettings
import com.macedonga.visor.presentation.language.voiceLanguageName
import com.macedonga.visor.presentation.settings.components.percent
import com.macedonga.visor.presentation.settings.components.shown
import com.macedonga.visor.util.allows
import com.macedonga.visor.util.contentUri
import com.macedonga.visor.util.isLocalAddress
import com.macedonga.visor.util.temperatureWords
import com.macedonga.visor.util.uiState
import com.macedonga.visor.util.webOriginOf
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The models' small functions: the words, the moods and the ids the app reads the glasses by. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelTest {
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }

    // ---- Glasses ----

    private val target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:00:00:01"), "SER1")
    private fun battery(percent: Long, charging: Boolean = false) = Battery(percent, charging, "", "", 4.0, 30.0)
    private fun ready(device: DeviceState? = null) = GlassesState(target = target, link = LinkState.READY, device = device)

    @Test fun `the mood follows the link, then what the glasses do`() {
        assertEquals(Mood.ABSENT, moodOf(GlassesState(link = LinkState.READY), live = true))
        assertEquals(
            listOf(Mood.FAR, Mood.SEARCHING, Mood.SEARCHING, Mood.SEARCHING, Mood.CONNECTED, Mood.FAR),
            LinkState.entries.map { moodOf(GlassesState(target = target, link = it), live = false) },
        )
        assertEquals(Mood.RECORDING, moodOf(ready(), live = true))
        assertEquals(Mood.RECORDING, moodOf(ready(DeviceState(streamingActive = true)), live = false))
        assertEquals(Mood.RECORDING, moodOf(ready(DeviceState(camera = CAMERA_VIDEO_STARTED, battery = battery(5, charging = true))), live = false))
        assertEquals(Mood.CHARGING, moodOf(ready(DeviceState(battery = battery(5, charging = true))), live = false))
        assertEquals(listOf(Mood.LOW_BATTERY, Mood.CONNECTED), listOf(10L, 11L).map { moodOf(ready(DeviceState(battery = battery(it))), live = false) })
    }

    @Test fun `a status line shows the live battery, or a remembered one while that is close to true`() {
        fun shown(mood: Mood, live: Battery? = null, liveCase: Int? = null) =
            shownBattery(mood, live, liveCase, LastBattery(60, 80, 1)).run { Triple(here, glasses, case) }
        assertEquals(Triple(true, 50, 70), shown(Mood.CONNECTED, battery(50), 70))
        assertEquals(Triple(true, 50, 80), shown(Mood.CHARGING, battery(50)))
        assertEquals(Triple(false, 60, 80), shown(Mood.CONNECTED))
        for (mood in listOf(Mood.ASLEEP, Mood.IN_CASE)) assertEquals(Triple(false, 60, 80), shown(mood, battery(50), 70))
        for (mood in listOf(Mood.FAR, Mood.ABSENT, Mood.SEARCHING)) assertEquals(Triple(false, null, null), shown(mood, battery(50), 70))
    }

    @Test fun `a quiet pair is in its case, asleep or far`() {
        assertEquals(
            listOf(Mood.IN_CASE, Mood.ASLEEP, Mood.ASLEEP, Mood.FAR),
            listOf(
                restingMood(LastPosture(folded = true, inCase = true), nearby = true), restingMood(LastPosture(folded = true, inCase = false), nearby = false),
                restingMood(LastPosture(folded = false, inCase = false), nearby = true), restingMood(LastPosture(folded = false, inCase = false), nearby = false),
            ),
        )
    }

    @Test fun `the case's charge comes from its percent, else its level`() {
        fun case(known: Boolean = true, level: Int = 2, scale: Long = 3, percent: Int? = null) = CaseBattery(known, false, level, scale, percent, false, "", null, null, "", false, false).levelPercent()
        assertEquals(listOf(66, 40, null, null), listOf(case(), case(percent = 40), case(known = false, percent = 40), case(scale = 0, percent = 40)))
    }

    @Test fun `the event log's words`() {
        assertEquals(
            listOf("not connected", "reaching the glasses", "setting up the encrypted link", "proving this phone's key", "ready", "lost them, trying again"),
            LinkState.entries.map { it.words() },
        )
        assertEquals("the glasses are not paired with this phone", ConnectFailure.NOT_PAIRED.words())
        assertEquals(ConnectFailure.entries.size, ConnectFailure.entries.map { it.words() }.toSet().size)
        assertEquals("the glasses answered but no longer accept this phone's key", Diagnosis.EVICTED.words())
        assertEquals(4, Diagnosis.entries.map { it.words() }.toSet().size)
        assertEquals("waiting for a press of the glasses' button", ProvisionStep.PRESS_BUTTON.words())
        assertEquals(ProvisionStep.entries.size, ProvisionStep.entries.map { it.words() }.toSet().size)
    }

    @Test fun `only an answer says the key is refused`() {
        val verdicts = listOf(true, false).flatMap { trust -> listOf(true, false).flatMap { canary -> listOf(true, false).map { diagnose(trust, canary, it) } } }
        assertEquals(
            listOf(
                Diagnosis.HEALTHY, Diagnosis.HEALTHY, Diagnosis.UNKNOWN, Diagnosis.UNKNOWN,
                Diagnosis.EVICTED, Diagnosis.EVICTED, Diagnosis.EVICTED, Diagnosis.LINK_DOWN,
            ),
            verdicts,
        )
        assertEquals(listOf("verified", "evicted", "unverified", "unverified"), Diagnosis.entries.map { stateAfter(BundleState.UNVERIFIED, it) })
    }

    @Test fun `a build names the model`() {
        val f = parseBuild("Meta/greathammerhead/GreatHammerhead:14/UP1A/12345:userdebug/release-keys")!!
        assertEquals(Fingerprint("greathammerhead", "greathammerhead", "12345", "userdebug"), f)
        assertEquals("ota.greathammerhead.userdebug", f.otaType)
        assertEquals(Fingerprint("a", "b", "", ""), parseBuild("Meta/a/b"))
        assertEquals("user", parseBuild("Meta/a/b:14/x/9")!!.type)
        assertEquals(listOf(null, null), listOf(null, "Meta/a").map { parseBuild(it) })
        assertEquals(listOf(266, 259, null), listOf("M/x/greathammerhead:14", "M/x/greatwhite:14", "M/x/unheard:14").map { productId(it) })
        assertTrue(isDisplayBuild("M/x/greatwhite:14"))
        assertEquals(setOf(259, 270, 271), (200..2100).filter { isDisplayProduct(it) }.toSet())
        assertEquals(listOf(268), (200..2100).filter { !hasCamera(it) })
        assertEquals(listOf("Ray-Ban Meta (Gen 2)", "Meta Ray-Ban Display", null), listOf(266, 270, 258).map { productName(it) })
    }

    // ---- Settings ----

    @Test fun `the languages by their own names, and the voices that belong to them`() {
        assertEquals("Italiano (Italia)", Locale.ITALY.ownName())
        assertEquals("Русский (Россия)", Locale.forLanguageTag("ru-RU").ownName())
        assertEquals("it_IT" to false, languageOfVoice("it_IT.1")!!.run { locale to partner })
        assertEquals("ru_RU" to true, languageOfVoice("3p_ru_RU.0")!!.run { locale to partner })
        assertEquals(listOf(null, null), listOf(null, "ru_RU.0").map { languageOfVoice(it) })
        assertEquals("Deutsch (Deutschland)", languageOfVoice("de_DE.0")!!.nativeName())
        assertEquals(listOf(true, false, false), listOf("3p_it_IT.0", "it_IT.0", null).map { isPhoneVoice(it) })
        assertEquals("Suomi (Suomi)", voiceLanguageName("3p_fi_FI.0"))
        assertEquals(setOf("tts_speak_speed"), unavailableLanguageSettings("3p_it_IT.0"))
        assertEquals(16 to 38, GLASSES_LANGUAGES.size to PARTNER_LANGUAGES.size)
        assertTrue(GLASSES_LANGUAGES.all { l -> l.voices.any { it.id == l.defaultVoice } && languageOfVoice(l.defaultVoice) === l })
    }

    @Test fun `a feature's value matches however the glasses write it`() {
        assertEquals(listOf(true, true, false), listOf(true, "TRUE", false).map { matches(it, true) })
        assertEquals(listOf(true, true, true, false), listOf(1L, 1.0, "1", 2).map { matches(it, 1) })
        assertEquals(listOf(true, false), listOf("a", "b").map { matches(it, "a") })
    }

    @Test fun `the hearing app runs one mode at a time`() {
        fun run(mode: HearingMode, feature: Feature) = HearingState(run = HearingRun.ON, mode = mode).runFor(feature)
        val other = Feature.entries.first { it != Feature.CONVERSATION_FOCUS }
        assertEquals(
            listOf(HearingMode.UNSET, HearingMode.FOCUS),
            HearingMode.entries.filter { run(it, Feature.CONVERSATION_FOCUS) == HearingRun.ON },
        )
        assertEquals(listOf(HearingMode.CORRECTION, HearingMode.CORRECTION_NARROW), HearingMode.entries.filter { run(it, other) == HearingRun.ON })
        assertEquals(HearingRun.OFF, run(HearingMode.FOCUS, other))
    }

    // ---- Assistant ----

    @Test fun `a turn that only acted is told by its actions' names`() {
        val acted = listOf(ToolAction("Music", "Pause", true), ToolAction("Maps", "Directions", false))
        assertEquals("Pause, Directions", acted.asAnswer())
        val turn = TurnRecord("1", at = 0, question = "q", answer = "Pause, Directions", actions = acted)
        assertEquals(listOf(true, false, false), listOf(turn, turn.copy(answer = "Done"), turn.copy(answer = "", actions = emptyList())).map { it.onlyActed })
    }

    @Test fun `a turn waits two minutes for its answer, or as long as it is asked again`() {
        val turn = TurnRecord("1", at = 1_000, question = "q")
        assertEquals(listOf(true, false), listOf(120_999L, 121_000L).map { turn.awaiting(now = it) })
        assertTrue(turn.awaiting(setOf("1"), now = 999_999))
        assertFalse(turn.copy(answer = "a").awaiting(setOf("1"), now = 1_000))
        assertFalse(turn.copy(problem = "p").awaiting(now = 1_000))
        val day = LocalDate.of(2026, 3, 4)
        assertEquals(day, turn.copy(at = day.atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()).date)
    }

    // ---- The rest ----

    @Test fun `when imports run has a title each`() =
        assertEquals(listOf(R.string.import_charging, R.string.import_always, R.string.import_off), AutoImport.entries.map { it.title })

    @Test fun `shots within two hours are one moment`() {
        val hour = 3_600_000L
        val shots = listOf(20 * hour, 19 * hour, 17 * hour, 17 * hour - 2 * hour - 1, 0).map { PhoneShot("$it", false, it) }
        assertEquals(listOf(3, 1, 1), moments(shots).map { it.size })
        assertEquals(listOf(3, 1), moments(shots, max = 2).map { it.size })
        assertEquals(0, moments(emptyList()).size)
    }

    @Test fun `a json array as a list`() {
        assertEquals(listOf("a", "1"), JSONArray("""["a",1]""").strings())
        assertEquals(listOf(1, 2), JSONArray("""[{"n":1},{"n":2}]""").objects().map { it.getInt("n") })
        assertTrue(runCatching { JSONArray("""[{"n":1},2]""").objects() }.isFailure)
    }

    @Test fun `home network addresses and web origins`() {
        val local = listOf(
            "http://10.0.0.2", "http://192.168.1.5:8080/v1", "http://172.16.0.1", "http://172.31.0.1", "http://169.254.1.1", "http://nas",
            "http://server.local", "http://x.home.arpa", "http://[fd00::1]:80",
        )
        val not = listOf("http://localhost", "http://127.0.0.1", "http://172.32.0.1", "http://8.8.8.8", "https://example.com", "http://[2001:db8::1]", "words")
        assertEquals(local, (local + not).filter { isLocalAddress(it) })
        assertEquals(
            listOf("https://a.com", "https://a.com:8443", "http://a.com", "http://a.com:443", null, null),
            listOf("HTTPS://A.com:443/x?y", "https://a.com:8443", "http://a.com:80/", "http://a.com:443", "ftp://a.com", "a.com").map { webOriginOf(it) },
        )
    }

    @Test fun `temperatures and exposures read in the region's way`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("99°F", temperatureWords(37.0))
            assertEquals("98.6°F", temperatureWords(37.0, 1))
            assertEquals(listOf("1/60 s", "0.5 s", "1/4 s"), listOf(16_666_667L, 500_000_000L, 250_000_000L).map { exposureWords(it, "s") })
            Locale.setDefault(Locale.ITALY)
            assertEquals("36,6°C", temperatureWords(36.6, 1))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun `several flows as one state`() = runBlocking {
        val a = MutableStateFlow(1)
        val b = MutableStateFlow(1)
        val sum = uiState(a, b) { a.value + b.value }
        assertEquals(2, sum.value)
        a.value = 2
        // Read at once, with nobody collecting.
        assertEquals(3, sum.value)
        assertEquals(3, sum.first())
        assertEquals(listOf(3), sum.replayCache)
    }

    @Test fun `what is allowed, and where a photo is`() {
        assertFalse(app.allows("android.permission.READ_CONTACTS"))
        shadowOf(app).grantPermissions("android.permission.READ_CONTACTS")
        assertTrue(app.allows("android.permission.READ_CONTACTS"))
        assertEquals("content://media/1", PhoneShot("content://media/1", false, 0).contentUri.toString())
        assertEquals("content://media/2", item(0, 0).contentUri.toString())
    }

    private fun item(width: Int, height: Int) = PhoneItem("content://media/2", false, 0, 0, width, height, 0, false, "n")

    @Test fun `a gallery item's shape and length`() {
        fun shape(phone: PhoneItem?) = GalleryItem("k", CaptureType.PHOTO, 0, phone, null, null).aspect
        assertEquals(listOf(1.5f, 0.75f, 0.75f), listOf(item(3, 2), item(3, 0), null).map { shape(it) })
        assertEquals(listOf("0:12", "4:05", "1:02:03", "0:00"), listOf(12_999L, 245_000L, 3_723_000L, -5L).map { duration(it) })
    }
}
