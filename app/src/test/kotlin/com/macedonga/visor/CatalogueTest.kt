package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.glasses.settings.encodeWrite
import com.macedonga.visor.domain.model.settings.Control
import com.macedonga.visor.domain.model.settings.DISPLAY_GROUPS
import com.macedonga.visor.domain.model.settings.DisplayWords
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.GROUPS
import com.macedonga.visor.domain.model.settings.SettingInfo
import com.macedonga.visor.domain.model.settings.SettingKind
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.model.settings.Topic
import com.macedonga.visor.domain.model.settings.asBool
import com.macedonga.visor.domain.model.settings.isProtectedSetting
import com.macedonga.visor.domain.model.settings.localeValue
import com.macedonga.visor.domain.model.settings.numberText
import com.macedonga.visor.domain.model.settings.same
import com.macedonga.visor.domain.model.settings.toLocale
import com.macedonga.visor.domain.model.settings.unitSuffix
import com.macedonga.visor.presentation.settings.components.boolWire
import dagger.hilt.android.EntryPointAccessors
import java.util.Locale
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val GEN2 = 266
private const val GEN3 = 262
private const val DISPLAY = 259

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogueTest {
    private val settings by lazy { EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<VisorApp>(), AppReach::class.java).theGlassesSettings() }
    private val catalogue get() = settings.catalogue
    private val specs get() = settings.specs

    // The one place each extension is called from: they may become members.
    private fun offers(spec: SettingSpec, product: Int?) = spec.offeredOn(product)
    private fun offers(option: Control.Option, product: Int?) = option.offeredOn(product)
    private fun reads(spec: SettingSpec, value: String) = spec.display(value, DisplayWords("On", "Off", "Not set"))
    private fun inForce(state: SettingsState, key: String, info: SettingInfo?) = state.valueOf(key, info)
    private fun differs(state: SettingsState, key: String, info: SettingInfo?) = state.changed(key, info)
    private fun shows(topic: Topic, product: Int?) = topic.shownOn(product)
    private fun percent(range: Control.Range, x: Double) = range.percent(x)
    private fun share(range: Control.Range) = range.share
    private fun shown(choice: Control.Choice, current: String, product: Int?, engineering: Boolean = false) = choice.shown(current, product, engineering).map { it.value }

    private fun spec(control: Control, invert: Boolean = false) = SettingSpec("k", "L", null, "Sound", control, invert, "low")
    private fun info(kind: SettingKind, field: Int? = 5, default: String? = "1") = SettingInfo("k", field, kind, default, "ns", true)

    // ---- What is in the two files ----

    @Test fun `every entry of both files is read`() {
        assertEquals(370, catalogue.size)
        assertEquals(mapOf(SettingKind.BOOL to 188, SettingKind.STR to 88, SettingKind.INT to 85, SettingKind.OTHER to 5, SettingKind.FLOAT to 4), catalogue.values.groupingBy { it.kind }.eachCount())
        assertEquals(370, specs.size)
        assertEquals(
            mapOf(
                "Toggle" to 187, "Choice" to 80, "Number" to 56, "Text" to 27, "ReadOnly" to 6, "Range" to 5, "Structured" to 4,
                "Bits" to 1, "Locale" to 1, "PhoneList" to 1, "Schedule" to 1, "App" to 1,
            ),
            specs.values.groupingBy { it.control.javaClass.simpleName }.eachCount(),
        )
        assertEquals(emptySet<String>(), specs.values.map { it.group }.toSet() - GROUPS.toSet())
        assertEquals(370, SettingsMap(catalogue, specs).keys(SettingsState()).size)
    }

    /** Key, svc31 field, kind, default, namespace a write goes to, through RLDrive or not, writable. */
    @Test fun `settings keep their number, kind, default and whether they are written`() {
        val keys = listOf(
            "accessibility_display_daltonizer", "action_button_assistant_custom_prompt", "assistant_enabled", "audio_balance", "capture_mode",
            "companion_app_locale", "current_media_provider", "device_custom_name", "notification_volume", "resolution_and_framerate",
            "sg_disable_thermal_shutdown", "sg_do_not_disturb", "spatial_media_enabled", "tap_and_hold_mapping", "two_stage_eis", "wear_detection_enabled",
        )
        assertEquals(
            SETTINGS.trimIndent(),
            keys.joinToString("\n") { k -> catalogue.getValue(k).run { "$key $field $kind '$default' $driveNamespace ${if (viaDrive) "drive" else "svc31"} ${if (writable) "writable" else "kept"}" } },
        )
        assertEquals(5, catalogue.values.count { it.kind == SettingKind.OTHER })
        assertEquals(6, catalogue.values.count { !it.writable })
        assertTrue(("sg_disable_thermal_shutdown").isProtectedSetting())
        assertFalse(("assistant_enabled").isProtectedSetting())
    }

    @Test fun `controls are read with their options, bounds and fields`() {
        val daltonizer = specs.getValue("accessibility_display_daltonizer")
        assertEquals("Color correction", daltonizer.label)
        assertEquals("Choose a filter to adjust colors on the glasses display.", daltonizer.note)
        assertEquals("Accessibility", daltonizer.group)
        assertEquals("medium", daltonizer.confidence)
        assertFalse(daltonizer.invert)
        assertEquals(
            listOf("-1" to "Off", "0" to "Grayscale", "11" to "Red/green filter", "12" to "Green/red filter", "13" to "Blue/yellow filter"),
            (daltonizer.control as Control.Choice).options.map { it.value to it.label },
        )
        assertEquals(Control.Toggle, specs.getValue("accessibility_display_daltonizer_enabled").control)
        assertEquals(Control.Text(100, "prompt"), specs.getValue("action_button_assistant_custom_prompt").control)
        assertEquals(Control.Text(200, "uri"), specs.getValue("action_button_spotify_uri").control)
        assertEquals(Control.Range(-1.0, 1.0, 0.2, ""), specs.getValue("audio_balance").control)
        assertEquals(Control.Range(55.0, 127.0, 1.0, ""), specs.getValue("notification_volume").control)
        assertEquals(Control.Number("", null, null), specs.getValue("assignable_action_led_mapping").control)
        assertEquals(Control.Locale, specs.getValue("companion_app_locale").control)
        assertEquals(Control.PhoneList(","), specs.getValue("companion_phone_numbers").control)
        assertEquals(Control.Schedule, specs.getValue("continuous_ai_camera_calendar_and_profiles").control)
        assertEquals(Control.App("sms", listOf(Control.Option("", "None"))), specs.getValue("default_sms_app_package_name").control)
        assertEquals(Control.ReadOnly, specs.getValue("sg_disable_thermal_shutdown").control)
        val apps = (specs.getValue("assistant_comms_provider_settings").control as Control.Bits).fields
        assertEquals(Triple("Active app", 0, 8), apps[0].run { Triple(label, shift, width) })
        assertEquals(listOf("None", "Messenger", "WhatsApp", "Phone messages", "Instagram"), apps[0].options.map { it.label })
        assertEquals(Triple("Messenger: on", 8, 1), apps[1].run { Triple(label, shift, width) })
        val providers = specs.getValue("default_providers").control as Control.Structured
        assertEquals("protobuf-base64", providers.format)
        assertEquals("Providers", providers.schema.getValue("root").jsonPrimitive.content)
        // The first option of these is one the Meta app does not show.
        assertTrue((specs.getValue("assignable_action_button_long_press_mapping").control as Control.Choice).options.first().hidden)
    }

    @Test fun `a few settings and options are for some glasses only`() {
        val limited = specs.values.filter { it.products != null || it.notProducts.isNotEmpty() }
        assertEquals(LIMITED.trimIndent(), limited.sortedBy { it.key }.joinToString("\n") { "${it.key} only=${it.products?.sorted()} not=${it.notProducts.sorted()}" })
        for (s in limited) {
            assertTrue(offers(s, null))
            s.products?.let { only -> assertTrue(offers(s, only.first())); assertFalse(offers(s, 1)) }
            s.notProducts.firstOrNull()?.let { assertFalse(offers(s, it)) }
        }
        assertTrue(offers(specs.getValue("audio_balance"), 1))
    }

    @Test fun `topics name real settings, each once`() {
        val keys = Topic.entries.flatMap { it.keys }
        assertEquals(emptyList<String>(), keys.filter { it !in catalogue || it !in specs })
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(55, keys.size)
        assertEquals(Topic.CAMERA, Topic.of("eis_mode"))
        assertEquals(null, Topic.of("metadata"))
        assertEquals(Topic.entries.toSet(), Topic.CARDS.flatten().toSet())
        assertEquals(setOf("Display", "Neural band gestures"), DISPLAY_GROUPS)
    }

    @Test fun `what nothing acts on, or the glasses do not have, is never shown`() {
        val map = SettingsMap(catalogue, specs)
        val inert = specs.values.filter { it.inert }.map { it.key }.sorted()
        assertEquals(
            listOf(
                "audio_noise_reduction_enabled", "battery_saver_mode_enabled", "enable_calling_with_meta_ai", "location_chatbot_enabled",
                "location_global_enabled", "media_cloud_enabled", "passive_phone_unlock_enabled", "water_eject_enabled",
            ),
            inert,
        )
        // Not on any page, in any search or list, for any glasses or none known.
        for (product in listOf(null, GEN2, GEN3, DISPLAY)) {
            val shown = map.shown(SettingsState(), product)
            assertEquals(emptyList<String>(), inert.filter { it in shown })
        }
        assertEquals(emptyList<String>(), Topic.entries.flatMap { it.keys }.filter { it in inert })
        // A Gen 3's firmware reads "Playback while recording" only; the Display's switches are its own.
        val gen3 = map.shown(SettingsState(), GEN3)
        assertFalse("audio_playback_during_capture_enabled" in gen3)
        assertTrue("music_concurrency_enabled" in gen3)
        assertEquals(emptyList<String>(), listOf("smart_reply_enabled", "sg_headphone_mode_enabled", "sg_captouch_invert_swipe_direction_vertical").filter { it in gen3 })
        assertTrue("smart_reply_enabled" in map.shown(SettingsState(), DISPLAY))
        // Another model's groups are left out too.
        assertEquals(emptyList<String>(), gen3.filter { map.spec(it).group in DISPLAY_GROUPS })
        assertTrue(map.shows("wear_detection_enabled", GEN3))
    }

    @Test fun `defaults are the ones Meta's app and the glasses start with`() {
        // Meta's app's own table and the firmware's InternalSetting agree on each of these.
        val meta = mapOf(
            "assistant_enabled" to "true",
            "assistant_follow_up_enabled" to "false",
            "assignable_action_button_long_press_mapping" to "2",
            "assistant_store_voice_recordings" to "false",
            "assistant_store_voice_transcripts" to "false",
            "action_button_assistant_custom_prompt" to "",
            "user_setup_ica_toggle_enabled" to "false",
            "tts_speak_speed" to "100",
            "notification_volume" to "90",
            "eis_mode" to "2",
            "video_duration_ms" to "180000",
            "mute_announcements_default_duration" to "3600",
            "capture_mode" to "3",
        )
        assertEquals(meta, meta.mapValues { catalogue.getValue(it.key).default })
    }

    @Test fun `no two rows a pair can see share a name`() {
        val map = SettingsMap(catalogue, specs)
        for (product in listOf(GEN2, GEN3, DISPLAY)) {
            val labels = Topic.entries.flatMap { it.keys }.filter { map.shows(it, product) }.groupBy { specs.getValue(it).label.lowercase() }
            assertEquals("product $product", emptyMap<String, List<String>>(), labels.filterValues { it.size > 1 })
        }
    }

    @Test fun `every row on a topic page and every Visor switch says what it does`() {
        val keys = Topic.entries.flatMap { it.keys }
        assertEquals("no line", emptyList<String>(), keys.filter { specs.getValue(it).about.isNullOrBlank() })
        assertEquals("over two lines", emptyList<String>(), keys.filter { specs.getValue(it).about.orEmpty().length > 110 })
        val toggles = EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<VisorApp>(), AppReach::class.java).theVisorToggles().all
        assertEquals(emptyList<String>(), toggles.filter { it.note == null }.map { it.id })
    }

    @Test fun `the band is the Display's, and hearing is not`() {
        assertEquals(listOf(false, false, true), listOf(null, GEN2, DISPLAY).map { shows(Topic.BAND, it) })
        assertEquals(listOf(true, true, false), listOf(null, GEN2, DISPLAY).map { shows(Topic.HEARING, it) })
        assertTrue(shows(Topic.SOUND, DISPLAY))
        assertEquals(
            setOf(Feature.ALARMS, Feature.SPATIAL_AUDIO, Feature.FOLLOW_UPS, Feature.BATTERY_HISTORY, Feature.ADAPTIVE_CHARGING),
            Feature.entries.filter { it.offeredOn(DISPLAY) }.toSet(),
        )
    }

    @Test fun `a key nothing maps still has a name`() {
        val s = SettingsMap(catalogue, specs).spec("some_new_key")
        assertEquals("Some new key", s.label)
        assertEquals("Other", s.group)
        assertEquals(Control.ReadOnly, s.control)
        assertTrue("some_new_key" in SettingsMap(catalogue, specs).keys(SettingsState(stored = mapOf("some_new_key" to "1"))))
    }

    // ---- Values ----

    @Test fun `a value is written as its kind`() {
        fun bytes(kind: SettingKind, value: String) = info(kind).encodeWrite(value)?.toList()
        assertEquals(listOf<Byte>(0x28, 1), bytes(SettingKind.BOOL, "true"))
        assertEquals(listOf<Byte>(0x28, 1), bytes(SettingKind.BOOL, " 1 "))
        assertEquals(listOf<Byte>(0x28, 0), bytes(SettingKind.BOOL, "yes"))
        assertEquals(listOf<Byte>(0x28, 0xAC.toByte(), 2), bytes(SettingKind.INT, "300"))
        // Ten bytes of two's complement, as protobuf writes a negative int.
        assertEquals(11, bytes(SettingKind.INT, "-1")!!.size)
        assertEquals(-1L, Wire.parse(info(SettingKind.INT).encodeWrite("-1")!!).varint(5))
        assertEquals("it_IT", Wire.parse(info(SettingKind.STR).encodeWrite("it_IT")!!).bytes(5).decodeToString())
        assertEquals(0.4, Wire.parse(info(SettingKind.FLOAT).encodeWrite("0.4")!!).double(5), 0.0)
        assertNull(bytes(SettingKind.INT, "many"))
        assertNull(bytes(SettingKind.FLOAT, "loud"))
        assertNull(bytes(SettingKind.OTHER, "x"))
        assertNull(info(SettingKind.BOOL, field = null).encodeWrite("true"))
    }

    @Test fun `a write carries its sync id in the metadata, as Meta's app sends it`() {
        val written = Wire.parse(info(SettingKind.BOOL).encodeWrite("true", "s-1")!!)
        assertEquals(1L, written.varint(5))
        assertEquals("s-1", Wire.parse(written.bytes(250)).bytes(1).decodeToString())
    }

    @Test fun `nothing is written without glasses, and the thermal switch never`() {
        assertFalse(settings.write("assistant_enabled", "true"))
        assertFalse(settings.write("sg_disable_thermal_shutdown", "true"))
        assertFalse(settings.writeDrive("sg_disable_thermal_shutdown", "true", "individual_device_settings"))
        assertFalse(settings.write("no_such_key", "1"))
        assertEquals(emptyMap<String, String>(), settings.state.value.pending)
    }

    @Test fun `two texts are one value by kind`() {
        assertTrue(SettingKind.BOOL.same("1", "true"))
        assertTrue(SettingKind.BOOL.same("no", "false"))
        assertTrue(SettingKind.INT.same(" 7", "7"))
        assertFalse(SettingKind.INT.same("7", "8"))
        assertTrue(SettingKind.FLOAT.same("1", "1.0"))
        assertFalse(SettingKind.STR.same("1", "1.0"))
        assertFalse(SettingKind.STR.same(null, ""))
        assertEquals(listOf(true, true, false, false), listOf(" TRUE ", "1", "on", null).map(String?::asBool))
    }

    @Test fun `the value in force is the one being written, then the stored, then a default once read`() {
        val i = info(SettingKind.BOOL, default = "false")
        assertEquals(null, inForce(SettingsState(), "k", i))
        assertEquals("false", inForce(SettingsState(readAt = 1), "k", i))
        assertEquals("false", inForce(SettingsState(unserved = true), "k", i))
        val stored = SettingsState(stored = mapOf("k" to "true"))
        assertEquals("true", inForce(stored, "k", i))
        assertEquals("false", inForce(stored.copy(pending = mapOf("k" to "false")), "k", i))
        assertTrue(differs(stored, "k", i))
        assertFalse(differs(SettingsState(stored = mapOf("k" to "0")), "k", i))
        assertFalse(differs(SettingsState(readAt = 1), "k", i))
        assertTrue(differs(stored, "k", null))
    }

    @Test fun `a value reads in words`() {
        assertEquals("On", reads(spec(Control.Toggle), "1"))
        assertEquals("Off", reads(spec(Control.Toggle, invert = true), "1"))
        val choice = spec(Control.Choice(listOf(Control.Option("1", "High resolution", detail = "3K at 30fps"), Control.Option("2", "Low", detail = "A line much too long for a row"))))
        assertEquals("3K at 30fps", reads(choice, " 1 "))
        assertEquals("Low", reads(choice, "2"))
        assertEquals("3", reads(choice, "3"))
        assertEquals("Not set", reads(choice, ""))
        assertEquals("55%", reads(spec(Control.Range(0.0, 100.0, 1.0, "%")), "55.0"))
        assertEquals("1.5 s", reads(spec(Control.Number("s", null, null)), "1.50"))
        assertEquals("12", reads(spec(Control.Number("count", null, null)), "12"))
        assertEquals("many", reads(spec(Control.Number("s", null, null)), "many"))
        assertEquals("English (United Kingdom)", reads(spec(Control.Locale), "en_GB"))
        assertEquals("None", reads(spec(Control.App("sms", listOf(Control.Option("", "None")))), ""))
        assertEquals("com.example", reads(spec(Control.App("sms", emptyList())), "com.example"))
        assertEquals("+1, +2", reads(spec(Control.PhoneList(",")), "+1, ,+2,"))
        assertEquals("Not set", reads(spec(Control.PhoneList(",")), ","))
        assertEquals("Not set", reads(spec(Control.Text(5, "prompt")), " "))
    }

    @Test fun `numbers, units and locales`() {
        assertEquals(listOf("3", "0.2", "-1.25", "0.33"), listOf(3.0, 0.2, -1.25, 1 / 3.0).map(Double::numberText))
        assertEquals(listOf("", "%", "", " ms"), listOf("", "%", "count", "ms").map(String::unitSuffix))
        assertEquals(Locale.UK, (" en_GB ").toLocale())
        assertEquals(listOf("en_GB", "it"), listOf(Locale.UK, Locale.ITALIAN).map(Locale::localeValue))
    }

    @Test fun `a range without a unit is a share of its span`() {
        val volume = Control.Range(55.0, 127.0, 1.0, "")
        assertTrue(share(volume))
        assertEquals(listOf("0%", "50%", "100%"), listOf(55.0, 91.0, 127.0).map { percent(volume, it) })
        assertFalse(share(Control.Range(-1.0, 1.0, 0.2, "")))
        assertFalse(share(Control.Range(0.0, 10.0, 1.0, "ms")))
    }

    @Test fun `a row offers the options for these glasses and the one in force`() {
        val c = Control.Choice(
            listOf(
                Control.Option("a", "A"), Control.Option("b", "B", hidden = true), Control.Option("c", "C", products = setOf(DISPLAY)),
                Control.Option("d", "D", notProducts = setOf(GEN2)),
            ),
        )
        assertEquals(listOf("a"), shown(c, "a", GEN2))
        assertEquals(listOf("a", "b"), shown(c, "b", GEN2))
        assertEquals(listOf("a", "c", "d"), shown(c, "a", null))
        assertEquals(listOf("a", "c", "d"), shown(c, "a", DISPLAY))
        assertEquals(listOf("a", "b", "c", "d"), shown(c, "a", GEN2, engineering = true))
        assertFalse(offers(c.options[3], GEN2))
    }

    @Test fun `a switch goes out as its setting's kind`() {
        assertEquals(listOf("1", "0"), listOf(true, false).map { info(SettingKind.INT).boolWire(it) })
        assertEquals("true", info(SettingKind.BOOL).boolWire(true))
        assertEquals("false", null.boolWire(false))
    }

    private companion object {
        const val SETTINGS = """
            accessibility_display_daltonizer null INT '-1' individual_device_settings drive writable
            action_button_assistant_custom_prompt 110 STR '' individual_device_settings svc31 writable
            assistant_enabled 2 BOOL 'true' individual_device_settings svc31 writable
            audio_balance 225 FLOAT '0.0' individual_device_settings svc31 writable
            capture_mode 105 INT '3' individual_device_settings svc31 writable
            companion_app_locale null STR '' individual_device_settings drive writable
            current_media_provider 96 STR '' individual_device_settings svc31 writable
            device_custom_name 199 STR 'null' individual_device_settings svc31 writable
            notification_volume 5 INT '90' individual_device_settings svc31 writable
            resolution_and_framerate 109 INT '0' individual_device_settings svc31 writable
            sg_disable_thermal_shutdown null BOOL 'false' local_device_settings drive kept
            sg_do_not_disturb null BOOL 'false' local_device_settings drive writable
            spatial_media_enabled 158 INT '0' individual_device_settings svc31 writable
            tap_and_hold_mapping 29 INT '2' individual_device_settings svc31 writable
            two_stage_eis 226 BOOL 'false' individual_device_settings svc31 writable
            wear_detection_enabled 38 BOOL 'true' individual_device_settings svc31 writable
        """
        const val LIMITED = """
            audio_playback_during_capture_enabled only=[259, 263, 264] not=[]
            captouch_enabled only=[262, 263, 264] not=[]
            capture_aspect_ratio only=null not=[258, 259]
            capture_auto_review only=[259] not=[]
            eis_mode only=[259, 262, 263, 264, 265, 266] not=[]
            landscape_mode_enabled only=null not=[258, 259]
            music_concurrency_enabled only=[262, 263, 264, 265, 266] not=[]
            sg_captouch_invert_swipe_direction_horizontal only=[259, 270, 271] not=[]
            sg_captouch_invert_swipe_direction_vertical only=[259, 270, 271] not=[]
            sg_headphone_mode_enabled only=[259, 270, 271] not=[]
            smart_reply_enabled only=[259, 270, 271] not=[]
        """
    }
}
