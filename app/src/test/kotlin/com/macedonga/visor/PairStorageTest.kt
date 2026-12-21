package com.macedonga.visor

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.display.PackWork
import com.macedonga.visor.domain.model.glasses.BondAction
import com.macedonga.visor.domain.model.glasses.CaseBattery
import com.macedonga.visor.domain.model.glasses.Hinge
import com.macedonga.visor.domain.model.glasses.PeerBuildInfo
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.FrameStyleFailure
import com.macedonga.visor.domain.model.glasses.GlassesBattery
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LastBattery
import com.macedonga.visor.domain.model.glasses.LastPosture
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.LookState
import com.macedonga.visor.domain.model.glasses.PairSeen
import com.macedonga.visor.domain.model.glasses.Storage
import com.macedonga.visor.domain.model.glasses.Volume
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.HOLD_KEY
import com.macedonga.visor.domain.model.settings.Standing
import com.macedonga.visor.domain.model.settings.VOICE_KEY
import com.macedonga.visor.json.holdToken
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.AssociationInfoBuilder
import org.robolectric.shadows.ShadowWifiP2pManager
import org.robolectric.util.ReflectionHelpers

/**
 * What is kept for one pair of glasses: it stays with its pair, changing pairs swaps it, and what was set before any
 * pair was known goes to the first one only. Pairs change the way they do in the app, by connecting another one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PairStorageTest {
    private val web = FakeWeb().install()
    private lateinit var s: StoreReach
    private lateinit var glasses: FakeGlasses

    @Before fun open() {
        FakeKeystore.install()
        s = graph()
        glasses = FakeGlasses(s)
    }

    @After fun close() {
        web.remove()
    }

    /** Puts [serial] on: set up here, connected, and the app's pair now and after a restart. */
    private fun wear(serial: String) {
        runBlocking { if (s.identities().load(serial) == null) s.identities().save(FakeGlasses.bundle(serial)) }
        glasses.connect(serial)
    }

    /** Logged in to Meta with a session already open: a build without Meta's app token could not open one. */
    private fun logIn() {
        s.metaLogin().restoreLogin("FRL.test", null)
        s.metaLogin().source.holdToken(Token("test"))
    }

    private fun restart(build: String = FakeGlasses.GEN2) {
        val boot = glasses.boot
        s = restart(s)
        glasses = FakeGlasses(s, build).also { it.boot = boot }
    }

    // --- Features ------------------------------------------------------------

    private data class Sound(val style: FocusStyle, val volume: Int, val onWear: Boolean, val tested: Boolean)

    private val untouched = Sound(FocusStyle.STANDARD, 1, onWear = false, tested = false)

    private fun sound() = s.features().run { Sound(focus.value.first, focus.value.second, focusOnWear.value, tested.value) }

    private fun setSound(to: Sound) = s.features().run {
        tuneFocus(to.style, to.volume)
        setFocusOnWear(to.onWear)
        if (to.tested) hearingTested()
        assertEquals(to, sound())
    }

    @Test fun `conversation focus and the hearing test belong to a pair, the first one takes what was there`() {
        val first = Sound(FocusStyle.BOOSTED, 2, onWear = true, tested = true)
        val second = Sound(FocusStyle.BOOSTED, -2, onWear = false, tested = false)
        assertEquals(untouched, sound())
        setSound(first)
        restart()
        assertNull(s.connection().pairSerial.value)
        assertEquals(first, sound())
        wear("S1")
        restart()
        assertEquals("S1", s.connection().pairSerial.value)
        assertEquals(first, sound())
        wear("S2")
        until("S2's own") { sound() == untouched }
        setSound(second)
        wear("S1")
        until("S1's again") { sound() == first }
        wear("S2")
        until("S2's again") { sound() == second }
        restart()
        assertEquals(second, sound())
        wear("S3")
        until("a third pair's own") { sound() == untouched }
    }

    @Test fun `the voice is never louder than the glasses go`() {
        s.features().tuneFocus(FocusStyle.STANDARD, 9)
        restart()
        assertEquals(FocusStyle.STANDARD to 2, s.features().focus.value)
        s.features().tuneFocus(FocusStyle.STANDARD, -9)
        restart()
        assertEquals(FocusStyle.STANDARD to -2, s.features().focus.value)
    }

    @Test fun `tap and hold goes back to what it did on that pair`() {
        wear("S1")
        assertTrue(s.settings().write(HOLD_KEY, "4"))
        assertTrue(s.features().setHoldStartsFocus(true))
        assertEquals("7", s.settings().value(HOLD_KEY))
        wear("S2")
        // Nothing was noted here: back to the assistant.
        assertTrue(s.settings().write(HOLD_KEY, "7"))
        assertTrue(s.features().setHoldStartsFocus(false))
        assertEquals("2", s.settings().value(HOLD_KEY))
        restart()
        wear("S1")
        assertTrue(s.features().setHoldStartsFocus(false))
        assertEquals("4", s.settings().value(HOLD_KEY))
    }

    private fun standing() = s.features().state.value.standings[Feature.ALARMS]

    /** Turns alarms on, which the glasses take or not. */
    private fun turnAlarmsOn(taken: Boolean) {
        glasses.params[ALARMS] = false
        glasses.wanted = mapOf(ALARMS to true)
        glasses.ignored = if (taken) emptySet() else setOf(ALARMS)
        s.features().check()
        s.features().state.await { it.configRead && !it.busy }
        assertTrue(s.features().set(Feature.ALARMS, true))
    }

    @Test fun `a feature the glasses refused stays refused on that pair`() {
        wear("S1")
        turnAlarmsOn(taken = false)
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.REFUSED }
        restart()
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.REFUSED }
        wear("S2")
        glasses.params[ALARMS] = false
        s.features().check()
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.OFF }
        wear("S1")
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.REFUSED }
        // Off again, it is an ordinary switch.
        s.features().set(Feature.ALARMS, false)
        s.features().state.await { it.standings[Feature.ALARMS] != Standing.REFUSED }
        restart()
        s.features().state.await { it.configRead }
        assertNotEquals(Standing.REFUSED, standing())
    }

    @Test fun `a feature whose switch the glasses' firmware lacks is absent, and turning it on writes nothing`() {
        wear("S1")
        // Adaptive charging's switch came with a later firmware than these glasses run, as on a Gen 3 on v126.
        glasses.params[HIBERNATE] = false
        glasses.params[ALARMS] = false
        assertFalse(ONC in glasses.params)
        s.features().check()
        s.features().state.await { it.configRead && !it.busy }
        assertEquals(Standing.ABSENT, s.features().state.value.standings[Feature.ADAPTIVE_CHARGING])
        assertFalse(s.features().set(Feature.ADAPTIVE_CHARGING, true))
        assertEquals(Standing.ABSENT, s.features().state.value.standings[Feature.ADAPTIVE_CHARGING])
        assertFalse(s.features().state.value.wanted[Feature.ADAPTIVE_CHARGING] == true)
        // A refusal noted before Visor knew better gives way once the glasses' own list is read.
        turnAlarmsOn(taken = false)
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.REFUSED }
        restart()
        // The same pair, now reporting a list without it.
        glasses.params[HIBERNATE] = false
        wear("S1")
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.REFUSED }
        s.features().check()
        s.features().state.await { it.configRead && !it.busy && it.standings[Feature.ALARMS] == Standing.ABSENT }
    }

    @Test fun `a feature waits for the glasses' restart, across the app's own`() {
        wear("S1")
        turnAlarmsOn(taken = true)
        s.features().state.await { Feature.ALARMS in it.restart }
        restart()
        s.features().state.await { Feature.ALARMS in it.restart }
        wear("S2")
        s.features().state.await { it.restart.isEmpty() }
        wear("S1")
        s.features().state.await { Feature.ALARMS in it.restart }
        restart()
        // A report of another start than the one noted: they were restarted, and it is in use.
        glasses.params[ALARMS] = true
        glasses.boot = "boot-2"
        wear("S1")
        s.features().state.await { it.configRead && it.restart.isEmpty() }
        s.features().state.await { it.standings[Feature.ALARMS] == Standing.ON }
        restart()
        s.features().state.await { it.configRead }
        assertEquals(emptySet<Feature>(), s.features().state.value.restart)
    }

    // --- languages and captions ------------------------------------------------

    @Test fun `languages seen on a pair are that pair's`() {
        assertEquals(setOf("en_US"), s.languages().installed.value)
        wear("S1")
        assertTrue(s.settings().write(VOICE_KEY, "it_IT.1"))
        s.languages().installed.await { it == setOf("en_US", "it_IT") }
        assertTrue(s.settings().write(VOICE_KEY, "de_DE.0"))
        s.languages().installed.await { it == setOf("en_US", "it_IT", "de_DE") }
        restart()
        assertEquals(setOf("en_US", "it_IT", "de_DE"), s.languages().installed.value)
        wear("S2")
        s.languages().installed.await { it == setOf("en_US") }
        assertTrue(s.settings().write(VOICE_KEY, "fr_FR.0"))
        s.languages().installed.await { it == setOf("en_US", "fr_FR") }
        wear("S1")
        s.languages().installed.await { it == setOf("en_US", "it_IT", "de_DE") }
        restart()
        assertEquals(setOf("en_US", "it_IT", "de_DE"), s.languages().installed.value)
    }

    /** Meta's own answers, as far as a pack needs them. */
    private fun metaHasPacks() {
        val pack = "pack".toByteArray()
        val sum = MessageDigest.getInstance("SHA-256").digest(pack).joinToString("") { "%02x".format(it) }
        web.page("graph.meta.com") {
            FakeWeb.Page(
                """{"data":{"xar_constellation_feature_updates":{"constellation_updates_response_info":[{"resource_updates_info":[
                {"feature":{"feature_name":"f"},"feature_resource_updates_info":[{"resource_name":"r","resource_version":"1",
                "file_uri":"https://packs.test/r.zip","file_size":4,"file_checksum":"$sum","app_id":"1","resource_type":"x"}]}]}]}}}""",
            )
        }
        web.page("packs.test") { FakeWeb.Page(200, pack) }
        logIn()
    }

    private fun wifiOn() {
        shadowOf(visor).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.ACCESS_FINE_LOCATION)
        @Suppress("DEPRECATION")
        visor.getSystemService(WifiManager::class.java).isWifiEnabled = true
    }

    private fun installPack(feature: String) {
        val said = CopyOnWriteArrayList<String>()
        val listening = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) { s.live().notes.collect(said::add) }
        s.captionPacks().install(feature)
        // Idle again after the work: the pack is kept by then.
        s.captionPacks().work.await { it is PackWork.Working }
        val end = s.captionPacks().work.await { it !is PackWork.Working }
        listening.cancel()
        assertEquals("$said ${s.log().lines.value.takeLast(4)}", PackWork.Idle, end)
        assertTrue(feature in s.captionPacks().installed.value)
    }

    @Config(shadows = [FakeP2p::class])
    @Test fun `caption packs are a pair's, and the Wi-Fi group comes back on its last channel`() {
        wifiOn()
        metaHasPacks()
        assertEquals(emptySet<String>(), s.captionPacks().installed.value)
        wear("S1")
        installPack("captions")
        // The first group lets the phone choose the channel.
        assertEquals(listOf(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ), FakeP2p.asked.map { it.groupOwnerBand })
        restart()
        assertEquals(setOf("captions"), s.captionPacks().installed.value)
        logIn()
        wear("S2")
        s.captionPacks().installed.await { it.isEmpty() }
        installPack("translation")
        assertEquals(FakeP2p.MHZ, FakeP2p.asked.last().groupOwnerBand)
        wear("S1")
        s.captionPacks().installed.await { it == setOf("captions") }
        restart()
        assertEquals(setOf("captions"), s.captionPacks().installed.value)
    }

    // --- the wake phrase ---------------------------------------------------------

    @Test fun `the wake phrase belongs to a pair, the first one takes what was there`() {
        val w = { s.wakePhrases() }
        assertNull(w().enrolled(null)); assertNull(w().enrolled("S1"))
        w().keep(null, "hey you")
        w().mark(null, "a", true)
        assertEquals("hey you" to setOf("a"), w().enrolled(null) to w().openSessions(null))
        restart()
        // S2 asks first, so it is the first pair.
        assertEquals("hey you" to setOf("a"), w().enrolled("S2") to w().openSessions("S2"))
        assertNull(w().enrolled("S1"))
        assertNull(w().enrolled(null))
        w().keep("S1", "hello")
        w().mark("S1", "b", true); w().mark("S1", "c", true); w().mark("S1", "b", false)
        restart()
        assertEquals("hey you" to setOf("a"), w().enrolled("S2") to w().openSessions("S2"))
        assertEquals("hello" to setOf("c"), w().enrolled("S1") to w().openSessions("S1"))
        assertEquals(emptySet<String>(), w().openSessions("S3"))
        w().mark("S2", "a", false)
        restart()
        assertEquals(emptySet<String>(), w().openSessions("S2"))
    }

    @Test fun `what is set with no pair known is dropped when the next one has its own`() {
        val w = { s.wakePhrases() }
        w().keep("S1", "mine")
        w().keep(null, "nobody's")
        assertEquals("mine", w().enrolled("S1"))
        assertNull(w().enrolled(null))
        restart()
        assertNull(w().enrolled("S2"))
    }

    @Test fun `wake sessions marked at once from many threads are all kept`() {
        val threads = 8
        val each = 25
        val pool = Executors.newFixedThreadPool(threads)
        val go = CountDownLatch(1)
        val phrases = s.wakePhrases()
        repeat(each) { phrases.mark("S1", "old$it", true) }
        val work = (0 until threads).map { t ->
            pool.submit {
                go.await()
                repeat(each) { phrases.mark("S1", "$t-$it", true) }
                if (t == 0) repeat(each) { phrases.mark("S1", "old$it", false) }
            }
        }
        go.countDown()
        work.forEach { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        val want = (0 until threads).flatMap { t -> (0 until each).map { "$t-$it" } }.toSet()
        assertEquals(want, phrases.openSessions("S1"))
        restart()
        assertEquals(want, s.wakePhrases().openSessions("S1"))
    }

    // --- how each pair was last seen -----------------------------------------------

    private fun heard(serial: String, percent: Long, device: DeviceState = DeviceState()) = GlassesState(
        target = GlassesTarget(GlassesLink.Bluetooth(FakeGlasses.address(serial)), serial), link = LinkState.READY,
        buildInfo = PeerBuildInfo(FakeGlasses.GEN2, serial), deviceState = device.copy(battery = GlassesBattery(percent, charging = true, "", "", 4.0, 31.5)),
    )

    @Test fun `each pair as it was last heard from`() {
        assertEquals(emptyMap<String, PairSeen>(), s.lastSeen().seen.value)
        assertNull(s.lastSeen().battery.value)
        val before = System.currentTimeMillis()
        val case = CaseBattery(
            known = true, present = true, level = 80, scale = 100, percent = 80, charging = true, health = "",
            serial = null, firmware = null, platform = "", incompatibleCharger = false, liquidDetected = false,
        )
        s.lastSeen().record(heard("S1", 55, DeviceState(caseBattery = case, hinge = Hinge.Closed, storage = Storage(1234, 30_000), volume = Volume(3, 40, "MUSIC"))))
        s.lastSeen().record(heard("S2", 70))
        val one = s.lastSeen().seen.value["S1"]!!
        val want = PairSeen(
            glasses = 55, case = 80, caseCharging = true, at = one.at, folded = true, inCase = true, freeMb = 1234, volume = 40,
            temperatureC = 31.5, product = 266,
        )
        assertTrue(one.at in before..System.currentTimeMillis())
        assertEquals(want, one)
        // What S2 never said is not there, which is not zero.
        val two = s.lastSeen().seen.value["S2"]!!
        assertEquals(PairSeen(glasses = 70, at = two.at, inCase = true, temperatureC = 31.5, product = 266), two)
        restart()
        assertEquals(mapOf("S1" to one, "S2" to two), s.lastSeen().seen.value)
        // The battery, posture and model shown are the current pair's.
        wear("S1")
        s.lastSeen().battery.await { it == LastBattery(55, 80, one.at) }
        s.lastSeen().posture.await { it == LastPosture(true, true) }
        s.lastSeen().product.await { it == 266 }
        wear("S2")
        s.lastSeen().battery.await { it == LastBattery(70, null, two.at) }
        restart()
        s.lastSeen().battery.await { it == LastBattery(70, null, two.at) }
    }

    @Test fun `a pair's name is kept, and whether the glasses still have to take it`() {
        s.lastSeen().record(heard("S1", 55))
        s.lastSeen().rename("S1", "Mine")
        s.lastSeen().rename("S2", "Other")
        assertEquals("Mine" to true, s.lastSeen().seen.value["S1"]!!.run { name to nameToSend })
        restart()
        assertEquals("Mine" to true, s.lastSeen().seen.value["S1"]!!.run { name to nameToSend })
        assertEquals("Other" to true, s.lastSeen().seen.value["S2"]!!.run { name to nameToSend })
        assertEquals(55, s.lastSeen().seen.value["S1"]!!.glasses)
        s.lastSeen().forget("S1")
        assertEquals(setOf("S2"), s.lastSeen().seen.value.keys)
        restart()
        assertEquals(setOf("S2"), s.lastSeen().seen.value.keys)
    }

    @Test fun `a demo pair is gone after a restart`() {
        s.lastSeen().keep("DEMO", PairSeen(glasses = 5))
        assertEquals(setOf("DEMO"), s.lastSeen().seen.value.keys)
        restart()
        assertEquals(emptySet<String>(), s.lastSeen().seen.value.keys)
    }

    // --- looks ---------------------------------------------------------------------

    private fun metaKnows(lens: String) = web.page("graph.meta.com") { asked ->
        if ("S1" !in asked) FakeWeb.Page("""{"data":{}}""")
        else FakeWeb.Page(
            """{"data":{"xar_ar_ent_wearable_device_sku_query_by_serial_number":{"edges":[{"node":{
            "frame_style_new":{"frame_style":"WAYFARER","frame_style_display_name":"Wayfarer"},
            "frame_color_new":{"frame_color":"BLACK","frame_color_display_name":"Black"},
            "lens_color_new":{"lens_color":"$lens","lens_color_display_name":"$lens"},"device_size":"L"}}]}}}""",
        )
    }

    @Test fun `a pair's look is asked for once, and the lenses chosen go over it`() {
        metaKnows("GRAPHITE")
        logIn()
        assertNull(s.looks().lensChoice("S1"))
        s.looks().want("S1")
        val look = s.looks().all.await { "S1" in it }.getValue("S1")
        assertEquals(listOf("WAYFARER", "Wayfarer", "BLACK", "Black", "GRAPHITE", "GRAPHITE", "L"), look.run { listOf(style, styleName, color, colorName, lens, lensName, size) })
        s.looks().setLens("S1", "CLEAR")
        s.looks().setLens("S2", "BLUE")
        assertEquals("CLEAR", s.looks().all.value.getValue("S1").lens)
        web.offline()
        restart()
        assertEquals("CLEAR" to "BLUE", s.looks().lensChoice("S1") to s.looks().lensChoice("S2"))
        assertEquals(look.copy(lens = "CLEAR", lensName = visor.getString(R.string.glasses_lens_clear)), s.looks().all.value.getValue("S1"))
        wear("S1")
        s.looks().look.await { (it as? LookState.Known)?.look?.lens == "CLEAR" }
        // Back to Meta's own.
        s.looks().setLens("S1", null)
        assertNull(s.looks().lensChoice("S1"))
        assertEquals(look, s.looks().all.value.getValue("S1"))
        restart()
        assertEquals(mapOf("S1" to look), s.looks().all.value)
        assertEquals(null to "BLUE", s.looks().lensChoice("S1") to s.looks().lensChoice("S2"))
    }

    @Test fun `a pair Meta has no record of is not asked for again the same day`() {
        metaKnows("CLEAR")
        logIn()
        wear("S9")
        s.looks().look.await { it == LookState.Failed(FrameStyleFailure.NO_RECORD) }
        val asked = web.askedFor("graphql")
        assertTrue(asked > 0)
        restart()
        // The same answer, and not one from Meta: offline it would be a failure.
        web.offline()
        wear("S9")
        s.looks().look.await { it is LookState.Failed }
        assertEquals(LookState.Failed(FrameStyleFailure.NO_RECORD), s.looks().look.value)
        assertEquals(asked, web.askedFor("graphql"))
    }

    // --- the classic bond ------------------------------------------------------------

    @Test fun `a pair bonded anew can go back to the address it had`() {
        val sdk = Build.VERSION.SDK_INT
        try {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
            val adapter = visor.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setEnabled(true)
            shadowOf(adapter.getRemoteDevice(FakeGlasses.CLASSIC)).setBondState(BluetoothDevice.BOND_BONDED)
            shadowOf(visor).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            shadowOf(visor.getSystemService(CompanionDeviceManager::class.java)).run {
                addAssociation(
                    AssociationInfoBuilder.newBuilder().setId(1).setUserId(0).setPackageName(visor.packageName)
                        .setDeviceMacAddress(FakeGlasses.address("S1")).setDisplayName("g").build(),
                )
                markAssociationBondRemovable(1)
            }
            glasses = FakeGlasses(s, FakeGlasses.DISPLAY)
            wear("S1")
            assertFalse(s.classicBond().undoable.value)
            s.classicBond().start(BondAction.REBOND)
            s.classicBond().undoable.await { it }
            restart(FakeGlasses.DISPLAY)
            glasses.connect("S1", FakeGlasses.CLASSIC)
            s.classicBond().undoable.await { it }
            // Another pair has nothing to go back to, and neither has this one on its old address.
            wear("S2")
            s.classicBond().undoable.await { !it }
            glasses.connect("S1", FakeGlasses.CLASSIC)
            s.classicBond().undoable.await { it }
            wear("S1")
            s.classicBond().undoable.await { !it }
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        }
    }

    private companion object {
        const val ALARMS = "assistant_on_sn.sg_alarms_enabled"
        const val ONC = "power_state_hn.onc_enabled"
        const val HIBERNATE = "power_state_hn.hibernate_enabled"
    }
}

/** Wi-Fi Direct that makes every group asked for, on [MHZ], and keeps what was asked. */
@Implements(WifiP2pManager::class)
class FakeP2p : ShadowWifiP2pManager() {
    /** A channel that can be closed: Robolectric's own has nothing behind it. */
    @Implementation
    override fun initialize(context: Context, looper: Looper, listener: WifiP2pManager.ChannelListener?): WifiP2pManager.Channel =
        super.initialize(context, looper, listener).also { channel ->
            for (name in listOf("mAsyncChannel", "mCloseGuard")) {
                val inner = WifiP2pManager.Channel::class.java.getDeclaredField(name)
                ReflectionHelpers.setField(channel, name, ReflectionHelpers.newInstance(inner.type))
            }
        }

    @Implementation
    fun requestP2pState(channel: WifiP2pManager.Channel, listener: WifiP2pManager.P2pStateListener) =
        listener.onP2pStateAvailable(WifiP2pManager.WIFI_P2P_STATE_ENABLED)

    @Implementation
    override fun removeGroup(channel: WifiP2pManager.Channel, listener: WifiP2pManager.ActionListener?) {
        group = null
        listener?.onSuccess()
    }

    @Implementation
    override fun createGroup(channel: WifiP2pManager.Channel, config: WifiP2pConfig, listener: WifiP2pManager.ActionListener?) {
        asked += config
        group = WifiP2pGroup().also {
            ReflectionHelpers.callInstanceMethod<Unit>(it, "setIsGroupOwner", ReflectionHelpers.ClassParameter.from(Boolean::class.java, true))
            ReflectionHelpers.callInstanceMethod<Unit>(it, "setFrequency", ReflectionHelpers.ClassParameter.from(Int::class.java, MHZ))
        }
        listener?.onSuccess()
    }

    @Implementation
    override fun requestGroupInfo(channel: WifiP2pManager.Channel, listener: WifiP2pManager.GroupInfoListener) = listener.onGroupInfoAvailable(group)

    companion object {
        const val MHZ = 2437
        val asked = CopyOnWriteArrayList<WifiP2pConfig>()
        @Volatile private var group: WifiP2pGroup? = null
    }
}
