package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.assistant.HearingAppState
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.asAnswer
import com.macedonga.visor.domain.model.glasses.BundleState
import com.macedonga.visor.domain.model.glasses.CameraState
import com.macedonga.visor.domain.model.glasses.CaseBattery
import com.macedonga.visor.domain.model.glasses.ConnectFailure
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.Diagnosis
import com.macedonga.visor.domain.model.glasses.Fingerprint
import com.macedonga.visor.domain.model.glasses.PeerBuildInfo
import com.macedonga.visor.domain.model.glasses.GlassesBattery
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesStatus
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.hasCamera
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.glasses.isDisplayProduct
import com.macedonga.visor.domain.model.glasses.parseBuild
import com.macedonga.visor.domain.model.glasses.productId
import com.macedonga.visor.domain.model.glasses.playsFindMySound
import com.macedonga.visor.domain.model.glasses.productName
import com.macedonga.visor.domain.model.glasses.restingStatus
import com.macedonga.visor.domain.model.glasses.shownBattery
import com.macedonga.visor.domain.model.glasses.stateAfter
import com.macedonga.visor.domain.model.glasses.status
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.GalleryCopy
import com.macedonga.visor.domain.model.media.GalleryItem
import com.macedonga.visor.domain.model.media.PhoneItem
import com.macedonga.visor.domain.model.media.PhoneShot
import com.macedonga.visor.domain.model.media.exposureWords
import com.macedonga.visor.domain.model.media.moments
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.GLASSES_LANGUAGES
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.model.settings.PARTNER_LANGUAGES
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import com.macedonga.visor.domain.model.settings.languageOfVoice
import com.macedonga.visor.domain.model.settings.ownName
import com.macedonga.visor.domain.model.setup.ProvisionStep
import com.macedonga.visor.presentation.assistant.awaiting
import com.macedonga.visor.presentation.gallery.durationWords
import com.macedonga.visor.presentation.language.unavailableLanguageSettings
import com.macedonga.visor.presentation.language.voiceLanguageName
import com.macedonga.visor.util.DerivedState
import com.macedonga.visor.util.allows
import com.macedonga.visor.util.contentUri
import com.macedonga.visor.util.isLocalAddress
import com.macedonga.visor.util.temperatureWords
import com.macedonga.visor.util.webOrigin
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
    private fun battery(percent: Long, charging: Boolean = false) = GlassesBattery(percent, charging, "", "", 4.0, 30.0)
    private fun ready(device: DeviceState? = null) = GlassesState(target = target, link = LinkState.READY, deviceState = device)

    @Test fun `the mood follows the link, then what the glasses do`() {
        assertEquals(GlassesStatus.ABSENT, GlassesState(link = LinkState.READY).status(live = true))
        assertEquals(
            listOf(GlassesStatus.FAR, GlassesStatus.SEARCHING, GlassesStatus.SEARCHING, GlassesStatus.SEARCHING, GlassesStatus.CONNECTED, GlassesStatus.FAR),
            LinkState.entries.map { GlassesState(target = target, link = it).status(live = false) },
        )
        assertEquals(GlassesStatus.RECORDING, ready().status(live = true))
        assertEquals(GlassesStatus.RECORDING, (ready(DeviceState(streamingActive = true))).status(live = false))
        assertEquals(GlassesStatus.RECORDING, (ready(DeviceState(camera = CameraState.CaptureVideoStarted, battery = battery(5, charging = true)))).status(live = false))
        assertEquals(GlassesStatus.CHARGING, (ready(DeviceState(battery = battery(5, charging = true)))).status(live = false))
        assertEquals(listOf(GlassesStatus.LOW_BATTERY, GlassesStatus.CONNECTED), listOf(10L, 11L).map { (ready(DeviceState(battery = battery(it)))).status(live = false) })
    }

    @Test fun `a status line shows the live battery, or a remembered one while that is close to true`() {
        fun shown(mood: GlassesStatus, live: GlassesBattery? = null, liveCase: Int? = null) =
            mood.shownBattery(live, liveCase, LastBattery(60, 80, 1)).run { Triple(here, glasses, case) }
        assertEquals(Triple(true, 50, 70), shown(GlassesStatus.CONNECTED, battery(50), 70))
        assertEquals(Triple(true, 50, 80), shown(GlassesStatus.CHARGING, battery(50)))
        assertEquals(Triple(false, 60, 80), shown(GlassesStatus.CONNECTED))
        for (mood in listOf(GlassesStatus.ASLEEP, GlassesStatus.IN_CASE)) assertEquals(Triple(false, 60, 80), shown(mood, battery(50), 70))
        for (mood in listOf(GlassesStatus.FAR, GlassesStatus.ABSENT, GlassesStatus.SEARCHING)) assertEquals(Triple(false, null, null), shown(mood, battery(50), 70))
    }

    @Test fun `a quiet pair is in its case, asleep or far`() {
        assertEquals(
            listOf(GlassesStatus.IN_CASE, GlassesStatus.ASLEEP, GlassesStatus.ASLEEP, GlassesStatus.FAR),
            listOf(
                LastPosture(folded = true, inCase = true).restingStatus(nearby = true), LastPosture(folded = true, inCase = false).restingStatus(nearby = false),
                LastPosture(folded = false, inCase = false).restingStatus(nearby = true), LastPosture(folded = false, inCase = false).restingStatus(nearby = false),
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
        val verdicts = listOf(true, false).flatMap { trust -> listOf(true, false).flatMap { canary -> listOf(true, false).map { Diagnosis.of(trust, canary, it) } } }
        assertEquals(
            listOf(
                Diagnosis.HEALTHY, Diagnosis.HEALTHY, Diagnosis.UNKNOWN, Diagnosis.UNKNOWN,
                Diagnosis.EVICTED, Diagnosis.EVICTED, Diagnosis.EVICTED, Diagnosis.LINK_DOWN,
            ),
            verdicts,
        )
        assertEquals(listOf("verified", "evicted", "unverified", "unverified"), Diagnosis.entries.map { BundleState.UNVERIFIED.stateAfter(it).value })
    }

    @Test fun `the firmware reads as Meta names its releases, the build id beside it`() {
        val fingerprint = "meta/florian/zebra:14/UKQ1.250303.001/7929670053001290:user/release-keys"
        fun firmware(release: String, build: String = fingerprint) = PeerBuildInfo(build, "S", wearablesRelease = release).firmware()
        // As a Gen 3 sends it, and a release with its own build numbers.
        assertEquals(listOf("v126.0", "v129.0.0.218.272", "v21.0", "v4.5"), listOf("126.0.0.0.0", "129.0.0.218.272", "21", "v4.5.0").map { firmware(it) })
        // No usable release: the build id, else the fingerprint as it came.
        assertEquals(listOf("7929670053001290", "7929670053001290", "Meta/a/b"), listOf(firmware(""), firmware("126.x"), firmware("", "Meta/a/b")))
        assertEquals("7929670053001290", PeerBuildInfo(fingerprint, "S").buildId())
    }

    @Test fun `a build names the model`() {
        val f = ("Meta/greathammerhead/GreatHammerhead:14/UP1A/12345:userdebug/release-keys").parseBuild()!!
        assertEquals(Fingerprint("greathammerhead", "greathammerhead", "12345", "userdebug"), f)
        assertEquals("ota.greathammerhead.userdebug", f.otaType)
        assertEquals(Fingerprint("a", "b", "", ""), ("Meta/a/b").parseBuild())
        assertEquals("user", ("Meta/a/b:14/x/9").parseBuild()!!.type)
        assertEquals(listOf(null, null), listOf(null, "Meta/a").map { it.parseBuild() })
        assertEquals(listOf(266, 259, null), listOf("M/x/greathammerhead:14", "M/x/greatwhite:14", "M/x/unheard:14").map { it.productId() })
        assertTrue(("M/x/greatwhite:14").isDisplayBuild())
        assertEquals(setOf(259, 270, 271), (200..2100).filter { it.isDisplayProduct() }.toSet())
        assertEquals(listOf(268), (200..2100).filter { !it.hasCamera() })
        assertEquals(listOf("Ray-Ban Meta (Gen 2)", "Meta Ray-Ban Display", null), listOf(266, 270, 258).map { it.productName() })
        // Only the cellular model serves the find-my sound; Meta's app asks no other.
        assertEquals(listOf(true, false, false), listOf(2049, 262, null).map { it.playsFindMySound() })
    }

    // ---- Settings ----

    @Test fun `the languages by their own names, and the voices that belong to them`() {
        assertEquals("Italiano (Italia)", Locale.ITALY.ownName())
        assertEquals("Русский (Россия)", Locale.forLanguageTag("ru-RU").ownName())
        assertEquals("it_IT" to false, ("it_IT.1").languageOfVoice()!!.run { locale to partner })
        assertEquals("ru_RU" to true, ("3p_ru_RU.0").languageOfVoice()!!.run { locale to partner })
        assertEquals(listOf(null, null), listOf(null, "ru_RU.0").map { it.languageOfVoice() })
        assertEquals("Deutsch (Deutschland)", ("de_DE.0").languageOfVoice()!!.nativeName())
        assertEquals(listOf(true, false, false), listOf("3p_it_IT.0", "it_IT.0", null).map { it.isPhoneVoice() })
        assertEquals("Suomi (Suomi)", ("3p_fi_FI.0").voiceLanguageName())
        assertEquals(setOf("tts_speak_speed"), ("3p_it_IT.0").unavailableLanguageSettings())
        assertEquals(16 to 38, GLASSES_LANGUAGES.size to PARTNER_LANGUAGES.size)
        assertTrue(GLASSES_LANGUAGES.all { l -> l.voices.any { it.id == l.defaultVoice } && l.defaultVoice.languageOfVoice() === l })
    }

    @Test fun `a feature's value matches however the glasses write it`() {
        assertEquals(listOf(true, true, false), listOf(McValue.Bool(true), McValue.Text("TRUE"), McValue.Bool(false)).map { it.matches(McValue.Bool(true)) })
        assertEquals(listOf(true, true, true, false), listOf(McValue.Int64(1), McValue.Real(1.0), McValue.Text("1"), McValue.Int64(2)).map { it.matches(McValue.Int64(1)) })
        assertEquals(listOf(true, false), listOf(McValue.Text("a"), McValue.Text("b")).map { it.matches(McValue.Text("a")) })
    }

    @Test fun `the hearing app runs one mode at a time`() {
        fun run(mode: HearingMode, feature: Feature) = HearingState(run = HearingAppState.ON, mode = mode).runFor(feature)
        val other = Feature.entries.first { it != Feature.CONVERSATION_FOCUS }
        assertEquals(
            listOf(HearingMode.UNSET, HearingMode.FOCUS),
            HearingMode.entries.filter { run(it, Feature.CONVERSATION_FOCUS) == HearingAppState.ON },
        )
        assertEquals(listOf(HearingMode.CORRECTION, HearingMode.CORRECTION_NARROW), HearingMode.entries.filter { run(it, other) == HearingAppState.ON })
        assertEquals(HearingAppState.OFF, run(HearingMode.FOCUS, other))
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
        assertFalse(turn.copy(problem = TurnProblem.Failed("p")).awaiting(now = 1_000))
        val day = LocalDate.of(2026, 3, 4)
        assertEquals(day, turn.copy(at = day.atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()).date)
    }

    // ---- The rest ----

    @Test fun `when imports run has a title each`() =
        assertEquals(listOf(R.string.import_charging, R.string.import_always, R.string.import_off), AutoImport.entries.map { it.title })

    @Test fun `shots within two hours are one moment`() {
        val hour = 3_600_000L
        val shots = listOf(20 * hour, 19 * hour, 17 * hour, 17 * hour - 2 * hour - 1, 0).map { PhoneShot("$it", false, it) }
        assertEquals(listOf(3, 1, 1), shots.moments().map { it.size })
        assertEquals(listOf(3, 1), shots.moments(max = 2).map { it.size })
        assertEquals(0, emptyList<PhoneShot>().moments().size)
    }

    @Test fun `home network addresses and web origins`() {
        val local = listOf(
            "http://10.0.0.2", "http://192.168.1.5:8080/v1", "http://172.16.0.1", "http://172.31.0.1", "http://169.254.1.1", "http://nas",
            "http://server.local", "http://x.home.arpa", "http://[fd00::1]:80",
        )
        val not = listOf("http://localhost", "http://127.0.0.1", "http://172.32.0.1", "http://8.8.8.8", "https://example.com", "http://[2001:db8::1]", "words")
        assertEquals(local, (local + not).filter { it.isLocalAddress() })
        assertEquals(
            listOf("https://a.com", "https://a.com:8443", "http://a.com", "http://a.com:443", null, null),
            listOf("HTTPS://A.com:443/x?y", "https://a.com:8443", "http://a.com:80/", "http://a.com:443", "ftp://a.com", "a.com").map { it.webOrigin() },
        )
    }

    @Test fun `temperatures and exposures read in the region's way`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("99°F", 37.0.temperatureWords())
            assertEquals("98.6°F", 37.0.temperatureWords(1))
            assertEquals(listOf("1/60 s", "0.5 s", "1/4 s"), listOf(16_666_667L, 500_000_000L, 250_000_000L).map { it.exposureWords("s") })
            Locale.setDefault(Locale.ITALY)
            assertEquals("36,6°C", 36.6.temperatureWords(1))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun `several flows as one derived value`() = runBlocking {
        val a = MutableStateFlow(1)
        val b = MutableStateFlow(1)
        val sum = DerivedState(a, b) { a.value + b.value }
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
        fun shape(phone: PhoneItem?) = GalleryItem("k", CaptureType.PHOTO, 0, phone?.let { GalleryCopy.OnPhone(it) } ?: GalleryCopy.OnGlasses(Capture("k", 0, emptyList(), 0)), null).aspect
        assertEquals(listOf(1.5f, 0.75f, 0.75f), listOf(item(3, 2), item(3, 0), null).map { shape(it) })
        assertEquals(listOf("0:12", "4:05", "1:02:03", "0:00"), listOf(12_999L, 245_000L, 3_723_000L, -5L).map { it.durationWords() })
    }
}
