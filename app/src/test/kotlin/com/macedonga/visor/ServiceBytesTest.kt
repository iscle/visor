package com.macedonga.visor

import android.Manifest.permission.*
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Looper
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.account.DefaultLinkPromptRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.SVC_TAR
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.glasses.connection.BW_40MHZ
import com.macedonga.visor.data.glasses.connection.BW_UNSPECIFIED
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.DefaultWifiNetworkRepository
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SVC_CLOUD_CONFIG
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.connection.createSoftAp
import com.macedonga.visor.data.glasses.connection.joinGlasses
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.glasses.settings.RlDriveResponder
import com.macedonga.visor.data.glasses.settings.SVC_SETTINGS
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.internet.InternetSwitch
import com.macedonga.visor.data.kit.DefaultWebAppGrantRepository
import com.macedonga.visor.data.kit.GlassesMotion
import com.macedonga.visor.data.link.DefaultLinkKindRepository
import com.macedonga.visor.data.link.LeaseService
import com.macedonga.visor.data.link.WifiLink
import com.macedonga.visor.data.live.DefaultLiveFrameRepository
import com.macedonga.visor.data.live.DefaultLiveOutputRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.live.DefaultScreencastRepository
import com.macedonga.visor.data.live.LiveAppStart
import com.macedonga.visor.data.live.LiveControl
import com.macedonga.visor.data.live.LiveDevice
import com.macedonga.visor.data.live.LiveLadder
import com.macedonga.visor.data.live.LiveNotes
import com.macedonga.visor.data.live.LiveWifiSession
import com.macedonga.visor.data.live.StreamProto
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.maps.MapsStore
import com.macedonga.visor.data.maps.MapsSupport
import com.macedonga.visor.data.media.AirshipSend
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.AppInstall
import com.macedonga.visor.data.media.BluetoothImport
import com.macedonga.visor.data.media.BugReports
import com.macedonga.visor.data.media.CaptureList
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.media.MediaNotes
import com.macedonga.visor.data.media.NAMESPACE_MEDIA
import com.macedonga.visor.data.media.NAMESPACE_SHARING
import com.macedonga.visor.data.media.Offer
import com.macedonga.visor.data.media.PreviewFetcher
import com.macedonga.visor.data.media.Received
import com.macedonga.visor.data.media.WifiImport
import com.macedonga.visor.data.notifications.NotifyIcons
import com.macedonga.visor.data.notifications.RecentChats
import com.macedonga.visor.data.notifications.TextReplies
import com.macedonga.visor.data.notifications.iconBytes
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.phone.CompanionDevice
import com.macedonga.visor.data.phone.Mms
import com.macedonga.visor.data.phone.MotionActivityResponder
import com.macedonga.visor.data.phone.PhoneCallControl
import com.macedonga.visor.data.phone.PhoneCalls
import com.macedonga.visor.data.phone.PhoneMedia
import com.macedonga.visor.data.phone.PhoneMessages
import com.macedonga.visor.data.phone.PhoneSensors
import com.macedonga.visor.data.phone.PhoneSharing
import com.macedonga.visor.data.preferences.KeepOnGlasses
import com.macedonga.visor.data.preferences.PhoneSteady
import com.macedonga.visor.data.proto.kitwebapps.KitAdvertisement
import com.macedonga.visor.data.proto.meta.communicate.TriggerProviderLinking
import com.macedonga.visor.data.proto.phoneimu.SensorData
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.data.webapps.DefaultWebAppRepository
import com.macedonga.visor.data.webapps.WebBleScans
import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.Thresholds
import com.macedonga.visor.domain.model.glasses.WifiAnswer
import com.macedonga.visor.entry.EntryComponents
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.Routes
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSensor

/** What the services with nothing to fetch send, whole messages against recorded.txt. */
@OptIn(KitInternal::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ServiceBytesTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }
    private val requests = DefaultRequestLogRepository()
    private val none = Provider<DefaultGlassesRepository> { error("no glasses in this test") }
    private fun allow(vararg p: String) = shadowOf(app).grantPermissions(*p)
    private fun folder(): File = Files.createTempDirectory("test").toFile()
    private fun text(payload: ByteArray, field: Int) = String(Pb.read(payload).getValue(field).single() as ByteArray)
    private fun float(field: Int, value: Float) = byteArrayOf((field * 8 + 5).toByte()) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array()
    private val zone = TimeZone.getDefault()

    @Before
    fun place() { Locale.setDefault(Locale.US); TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome")) }

    @After
    fun home() { Locale.setDefault(Locale.US); TimeZone.setDefault(zone) }

    // --- the link ---

    @Test
    fun `the first messages on a link`() = lineTest { line ->
        connected(line, hello = true)
        line.pinNext("hello canary")
        line.pinNext("hello status", "2" to ::isUuidText)
        // Its nanoseconds take one to five bytes, so it is built again here from what it says.
        val clock = line.next()
        val f = Pb.read(clock.payload)
        val time = Pb.read(f.getValue(1).single() as ByteArray)
        val uuid = f.getValue(3).single() as ByteArray
        assertTrue(Math.abs((time.getValue(1).single() as Long) - System.currentTimeMillis() / 1000) < 60 && isUuidBytes(uuid))
        assertArrayEquals(Pb.bytes(1, Pb.int(1, time.getValue(1).single() as Long) + Pb.int(2, time.getValue(2).single() as Long)) + Pb.text(2, "Europe/Rome") + Pb.bytes(3, uuid), clock.payload)
        assertEquals(22 to 1, clock.service to clock.type)
    }

    @Test
    fun `internet and link leases`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val mhz = LastFrequency(OwnDisk().stores)
        val wifi = WifiLink(app, glasses, DefaultWifiNetworkRepository(glasses, testScopes(), snApp = SnApp()), mhz, { error("no") }, { error("no") }, { error("no") }, log, testScopes())
        app.getSystemService(WifiManager::class.java).let { @Suppress("DEPRECATION") it.isWifiEnabled = false }
        val service = LeaseService(log) { wifi }
        val id = Pb.bytes(1, byteArrayOf(1, 2))
        line.ask(service, LeaseService.SVC, 1, id); line.pinNext("lease internet")
        line.ask(service, LeaseService.SVC, 1, id + Pb.int(2, 3)) // a block gets no answer
        line.ask(service, LeaseService.SVC, 4, id); line.pinNext("lease link, no need")
        line.ask(service, LeaseService.SVC, 4, id + Pb.int(6, 1)); line.pinNext("lease link, bluetooth")
        line.ask(service, LeaseService.SVC, 4, id + Pb.int(7, 2)); line.pinNext("lease link, no wifi")
        for (need in listOf(Pb.int(7, 1), Pb.int(4, 999), Pb.int(5, 599))) { line.ask(service, LeaseService.SVC, 4, id + need); line.pinNext("lease link, bluetooth") }
        for (need in listOf(Pb.int(6, 2), Pb.int(4, 1000), Pb.int(5, 600))) { line.ask(service, LeaseService.SVC, 4, id + need); line.pinNext("lease link, no wifi") }
        line.ask(service, LeaseService.SVC, 4, id + Pb.int(6, 0)); line.pinNext("lease link, no need")
        @Suppress("DEPRECATION")
        app.getSystemService(WifiManager::class.java).isWifiEnabled = true
        val store = DefaultOwnedPairsRepository(folder(), KeystoreSealer(), Dispatchers.IO)
        val albums = DefaultAlbumRepository(app, OwnDisk().stores, testScopes()); val airship = AirshipReceiver(folder())
        val live = liveStream(glasses, store, { _, _ -> error("no other link") }, mhz, albums)
        val media = media(glasses, airship)
        val able = WifiLink(app, glasses, DefaultWifiNetworkRepository(glasses, testScopes(), snApp = SnApp()), mhz, { live }, { media }, { DefaultScreencastRepository(glasses, DefaultGlassesConfigRepository(app, glasses, airship, media, testScopes(), ioDispatcher = Dispatchers.IO), live, testScopes()) }, log, testScopes())
        val other = LeaseService(log) { able }
        line.ask(other, LeaseService.SVC, 4, id + Pb.int(7, 2))
        // The import asks for the glasses' list meanwhile.
        line.nextOn(1).pinned("lease link, wifi")
        // A block ends the Wi-Fi link lease, as the Meta app's does.
        line.ask(other, LeaseService.SVC, 1, id + Pb.int(2, 3)); line.pinNext("lease wifi blocked")
        line.ask(other, LeaseService.SVC, 3, id)
    }

    @Test
    fun `an account to link`() = lineTest { line ->
        val prompt = DefaultLinkPromptRepository(app, EntryComponents(app), log)
        fun ask(provider: Long) = TriggerProviderLinking.parseFrom(Pb.int(1, provider) + Pb.text(2, "r1") + Pb.int(4, 1))
        prompt.trigger(ask(6), 1, line.mux); line.pinNext("link prompt facebook")
        prompt.trigger(ask(2), 1, line.mux); line.pinNext("link prompt whatsapp")
    }

    @Test
    fun `the phone's internet state, and a ping`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val service = InternetSwitch(app, { glasses }, log)
        service.sharing = false
        line.pinNext("internet off")
        line.ask(service, InternetSwitch.SVC, 6)
        line.pinNext("internet asked, off"); line.next()
        line.ask(service.ping, InternetSwitch.PING_SVC, 1); line.pinNext("ping off")
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        // The DNS servers stay on the phone, as in the Meta app.
        val props = LinkProperties().apply { setDnsServers(listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("8.8.8.8"))) }
        shadowOf(cm).setLinkProperties(cm.activeNetwork, props)
        service.sharing = true
        line.pinNext("internet on")
        line.ask(service, InternetSwitch.SVC, 6)
        line.pinNext("internet asked, on"); line.next()
        line.ask(service.ping, InternetSwitch.PING_SVC, 1); line.pinNext("ping on")
    }

    @Test
    fun `the phone's internet state goes to a Display on connect, unasked`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val service = InternetSwitch(app, { glasses }, log)
        val watching = Job()
        service.start(CoroutineScope(coroutineContext + watching))
        line.pinNext("internet on connect")
        watching.cancel()
    }

    @Test
    fun `a setting the glasses' ack refuses is told, by the order of the writes`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val settings = DefaultGlassesSettingsRepository(glasses, RlDriveResponder(), testScopes())
        val notes = Collections.synchronizedList(ArrayList<String>())
        val listening = launch(start = CoroutineStart.UNDISPATCHED) { settings.notes.collect { notes += it } }
        assertTrue(settings.write("ai_lens_user_enabled", "true"))
        assertTrue(settings.write("passive_phone_unlock_enabled", "false"))
        // As the Meta app writes one setting: the value alone, no sync id.
        val sent = Pb.read(line.nextFor(SVC_SETTINGS).payload)
        assertEquals(listOf(200), sent.keys.toList())
        assertEquals(listOf<Any>(1L), sent.getValue(200))
        line.nextFor(SVC_SETTINGS)
        session.say(SVC_SETTINGS, 3, Pb.int(1, 2))
        session.say(SVC_SETTINGS, 3, Pb.int(1, 4))
        withTimeout(5_000) { while (notes.none { "did not take passive_phone_unlock_enabled: SOFT_DEFAULT_NEEDED" in it }) delay(10) }
        assertTrue(notes.none { "did not take ai_lens_user_enabled" in it })
        listening.cancel()
    }

    @Test
    fun `the glasses' saved networks`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val wifi = DefaultWifiNetworkRepository(glasses, testScopes(), snApp = SnApp())
        val open = async { wifi.save("Cafe", "", open = true) }
        line.nextFor(28).pinned("wifi start the app"); session.say(28, 2001, Pb.int(1, 1))
        line.nextFor(SVC_CLOUD_CONFIG).pinned("wifi save, open"); session.say(SVC_CLOUD_CONFIG, 2, Pb.int(1, 7))
        assertEquals(WifiAnswer.Refused(7), open.await())
        val closed = async { wifi.save("Home", "secret", open = false) }
        line.nextFor(SVC_CLOUD_CONFIG).pinned("wifi save, closed"); session.say(SVC_CLOUD_CONFIG, 2, Pb.int(1, 0))
        assertEquals(WifiAnswer.Ok, closed.await())
        val gone = async { wifi.remove("Home") }
        line.nextFor(SVC_CLOUD_CONFIG).pinned("wifi remove"); session.say(SVC_CLOUD_CONFIG, 4, ByteArray(0))
        assertEquals(WifiAnswer.Ok, gone.await())
        val wrong = async { wifi.save("Home", "secrets", open = false) }
        line.nextFor(SVC_CLOUD_CONFIG); session.say(SVC_CLOUD_CONFIG, 2, Pb.int(1, 6))
        assertEquals(WifiAnswer.WrongPassword, wrong.await())
        val list = async { wifi.saved() }
        line.nextFor(SVC_CLOUD_CONFIG).pinned("wifi list"); session.say(SVC_CLOUD_CONFIG, 6, Pb.bytes(2, Pb.text(1, "Cafe")) + Pb.bytes(2, Pb.text(1, " ")))
        assertEquals(listOf("Cafe"), list.await())
        for ((ssid, key) in listOf("Cafe" to "secret", "Home" to null)) {
            val asked = async { wifi.keyOf(ssid) }
            line.nextFor(SVC_CLOUD_CONFIG); session.say(SVC_CLOUD_CONFIG, 6, Pb.bytes(2, Pb.text(1, "Cafe") + Pb.text(11, "secret")) + Pb.bytes(2, Pb.text(1, "Home")))
            assertEquals(key, asked.await())
        }
        val refused = async { wifi.saved() }
        line.nextFor(SVC_CLOUD_CONFIG); session.say(SVC_CLOUD_CONFIG, 6, Pb.int(1, 3))
        assertNull(refused.await())
        // Glasses that do not know the single save get the list, once their fifteen seconds are over.
        val unanswered = async { wifi.save("Cafe", "", open = true) }
        line.nextFor(SVC_CLOUD_CONFIG)
        line.nextFor(28); session.say(28, 2001, Pb.int(1, 1))
        line.nextFor(SVC_CLOUD_CONFIG).pinned("wifi save as a list"); session.say(SVC_CLOUD_CONFIG, 2, Pb.int(1, 7))
        assertEquals(WifiAnswer.Refused(7), unanswered.await())
    }

    @Test
    fun `joining a network, and a network of the glasses' own`() = lineTest { line ->
        val (glasses, session) = connected(line)
        for ((i, net) in listOf("open" to "", "closed" to "secret").withIndex()) {
            val joined = async { glasses.joinGlasses("Net ${net.first}", net.second, bandwidth = if (i == 0) BW_UNSPECIFIED else BW_40MHZ, timeoutMs = 10_000) }
            line.nextFor(SVC_ATC).pinned("join ${net.first}")
            session.say(SVC_ATC, 0x1011, Pb.int(1, 1) + Pb.bytes(2, Pb.text(3, "fe80::1/64")) + Pb.bytes(2, Pb.text(3, "192.168.1.5/24")) + Pb.int(3, 20203))
            joined.await()!!.let { assertTrue(it.ok); assertEquals("192.168.1.5", it.address) }
        }
        line.mux.createSoftAp("Glasses", "secret", "IT")
        line.nextFor(SVC_ATC).pinned("soft ap", "7" to ::isUuidBytes)
    }

    // --- files ---

    @Test
    fun `airship takes a file and refuses another`() = lineTest { line ->
        val airship = AirshipReceiver(folder())
        val uuid = ByteArray(16) { it.toByte() }
        fun offer(namespace: String) = Pb.bytes(1, uuid) + Pb.int(2, 5) + Pb.text(3, namespace)
        line.ask(airship, SVC_AIRSHIP, 1, offer("parfait")); line.pinNext("airship refuse")
        line.ask(airship, SVC_AIRSHIP, 12, offer(NAMESPACE_MEDIA)); line.pinNext("airship accept")
        line.ask(airship, SVC_AIRSHIP, 4, "hello".toByteArray())
        line.ask(airship, SVC_AIRSHIP, 5); line.pinNext("airship check")
        line.ask(airship, SVC_AIRSHIP, 6, Pb.int(1, 5) + Pb.int(2, 0x062c0215)); line.pinNext("airship complete")
    }

    @Test
    fun `airship takes the glasses' own mobileconfig file, and drops it after`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val airship = AirshipReceiver(folder())
        DefaultGlassesConfigRepository(app, glasses, airship, media(glasses, airship), testScopes(), ioDispatcher = Dispatchers.IO)
        val reply = DataXConnection.mirror(0x8001)
        line.ask(airship, SVC_AIRSHIP, 1, Pb.bytes(1, ByteArray(16) { (it + 1).toByte() }) + Pb.int(2, 5) + Pb.text(3, "mobileconfig"))
        assertEquals("taken: a cursor, not a drop", 2, line.nextOn(reply).type)
        line.ask(airship, SVC_AIRSHIP, 4, "hello".toByteArray())
        line.ask(airship, SVC_AIRSHIP, 6, Pb.int(1, 5) + Pb.int(2, 0x062c0215))
        assertEquals("the drop that takes it off their queue", 7, line.nextOn(reply).type)
        val kept = File(app.filesDir, "mobileconfig").walkTopDown().first { it.name == "glasses_params_map.bin" }
        assertEquals("hello", kept.readText())
    }

    @Test
    fun `airship sends a file`() = lineTest { line ->
        val airship = AirshipReceiver(folder())
        val data = ByteArray(70_000) { (it * 7).toByte() }
        val sent = async { airship.send(line.mux, "appmanager", "a.apk", data, uuid = ByteArray(16) { 9 }) }
        val offer = line.next().also { it.pinned("airship offer") }
        line.ask(airship, SVC_AIRSHIP, 2, channel = offer.channel and 0x7FFF)
        var got = ByteArray(0)
        while (true) {
            val m = line.next()
            when (m.type) { 4 -> got += m.payload; 5 -> { assertEquals(65_536, got.size); m.pinned("airship sender's check") }; else -> { m.pinned("airship sender's end"); break } }
        }
        assertArrayEquals(data, got)
        line.ask(airship, SVC_AIRSHIP, 7, channel = offer.channel and 0x7FFF)
        assertEquals(AirshipSend.Sent, sent.await())
    }

    @Test
    fun `an app installed on the glasses`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val airship = AirshipReceiver(folder())
        val install = AppInstall(glasses, airship)
        suspend fun start(name: String) {
            line.next().pinned("app manager lease, $name"); session.say(56, 3, Pb.int(2, 1))
            line.next().pinned("app manager start, $name"); session.say(66, 2001, Pb.int(1, 1))
        }
        val query = async { install.query("a.b") }
        start("query")
        line.pinNext("app query", "1.1" to ::isUuidText)
        session.say(66, 2801, Pb.int(3, 12) + Pb.text(4, "1.2") + Pb.int(5, 1))
        assertEquals("installed=true versionCode=12 versionName=1.2 sideloaded=false system=false entitled=false", query.await())
        line.pinNext("app manager release")

        val apk = File(folder(), "x.apk").apply { writeBytes(ByteArray(10) { 5 }) }
        val run = async { install.install(apk, "a.b", 12) {} }
        start("install")
        line.pinNext("app install", "1.1" to ::isUuidText, "4" to { it.size == 16 })
        session.say(66, 2501, ByteArray(0))
        val offer = line.next()
        assertEquals("a.b.apk", text(offer.payload, 4))
        line.ask(airship, SVC_AIRSHIP, 7, channel = offer.channel and 0x7FFF)
        assertEquals("transfer failed: refused", run.await())
    }

    @Test
    fun `asking for a bug report`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val media = media(glasses, AirshipReceiver(folder()))
        for (mode in listOf(null, 2)) {
            media.requestBugReport(mode)
            val sent = line.nextFor(7006)
            val id = text(sent.payload, 4).also { assertTrue(isUuidText(it.toByteArray())) }
            // The same id again in the last entry.
            pin("bug report, mode $mode", String(sent.payload, Charsets.ISO_8859_1).replace(id, "1".repeat(36)).toByteArray(Charsets.ISO_8859_1))
        }
    }

    private fun liveStream(glasses: DefaultGlassesRepository, store: DefaultOwnedPairsRepository, hosts: SessionHostFactory, mhz: LastFrequency, albums: DefaultAlbumRepository): DefaultLiveRepository {
        val notes = LiveNotes(); val device = LiveDevice(glasses); val appStart = LiveAppStart(SnApp(), notes); val meter = LinkMeter()
        val wifi = LiveWifiSession(app, glasses, store, hosts, meter, mhz, device = device, appStart = appStart, notes = notes, scopes = testScopes(), ioDispatcher = Dispatchers.IO, aware = awareOff(glasses))
        val outputs = DefaultLiveOutputRepository(app, albums, testScopes(), ioDispatcher = Dispatchers.IO)
        return DefaultLiveRepository(app, glasses, DefaultLiveFrameRepository(), outputs, meter, wifi, LiveControl(wifi, device, StreamProto(), notes), LiveLadder(), device, appStart, notes, DefaultLiveSettingsRepository(OwnDisk().stores), testScopes(), ioDispatcher = Dispatchers.IO)
    }

    private fun media(glasses: DefaultGlassesRepository, airship: AirshipReceiver): DefaultMediaImportRepository {
        val stores = OwnDisk().stores; val mhz = LastFrequency(stores)
        val store = DefaultOwnedPairsRepository(folder(), KeystoreSealer(), Dispatchers.IO); val albums = DefaultAlbumRepository(app, stores, testScopes()); val hosts = SessionHostFactory { _, _ -> error("no other link") }
        val settings = DefaultGlassesSettingsRepository(glasses, RlDriveResponder(), testScopes())
        val seen = DefaultLastSeenRepository(app, glasses, settings, liveStream(glasses, store, hosts, mhz, albums), stores, testScopes())
        val notes = MediaNotes(app)
        return DefaultMediaImportRepository(
            app, albums, glasses, airship, settings, PhoneSteady(stores, settings, seen, glasses, testScopes()), KeepOnGlasses(stores),
            CaptureList(), PreviewFetcher(app, glasses, notes), WifiImport(app, glasses, airship, store, hosts, mhz, notes, testScopes(), awareOff(glasses)), BluetoothImport(glasses, notes),
            BugReports(app, glasses, notes), notes, testScopes(), ioDispatcher = Dispatchers.IO,
        )
    }

    // --- sharing, media, icons ---

    @Test
    fun `a photo shared from the glasses`() = lineTest { line ->
        val kind = DefaultLinkKindRepository()
        val messages = PhoneMessages(app, requests, log, TextReplies(), PhoneCalls(app, requests, log, testScopes()), PhoneCallControl(app, CompanionDevice(app), requests, log), RecentChats(), DefaultLinkPromptRepository(app, EntryComponents(app), log), none, testScopes())
        val service = PhoneSharing(app, none, AirshipReceiver(folder()), messages, kind, requests, log, testScopes(), mms = Mms())
        val uuid = Pb.bytes(1, ByteArray(16) { 3 })
        line.ask(service, PhoneSharing.SVC, 12); line.pinNext("sharing link, classic")
        kind.set(true)
        line.ask(service, PhoneSharing.SVC, 12); line.pinNext("sharing link, le")
        line.ask(service, PhoneSharing.SVC, 5, uuid + Pb.bytes(8, ByteArray(0))); line.pinNext("sharing offload")
        fun share(provider: Long, vararg to: String) = uuid + Pb.bytes(4, Pb.bytes(2, Pb.int(1, provider) + to.fold(ByteArray(0)) { o, n -> o + Pb.bytes(6, Pb.text(1, n)) }))
        line.ask(service, PhoneSharing.SVC, 5, share(1)); line.pinNext("sharing share, another provider")
        line.ask(service, PhoneSharing.SVC, 5, share(3, "+1")); line.pinNext("sharing share, not allowed")
        allow(SEND_SMS)
        line.ask(service, PhoneSharing.SVC, 5, share(3, "+1", "+2")); line.pinNext("sharing share, a group")
        line.ask(service, PhoneSharing.SVC, 5, share(3, "+1")); line.pinNext("sharing share, no picture")
        line.ask(service, PhoneSharing.SVC, 7, uuid); line.pinNext("sharing offer")

        val picture = File(folder(), "p.jpg").apply { outputStream().use { Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) } }
        service.take(Received(Offer(ByteArray(16) { 3 }, picture.length(), NAMESPACE_SHARING), picture, true))
        val sms = shadowOf(app.getSystemService(SmsManager::class.java))
        sms.clearLastSentMultimediaMessageParams()
        line.ask(service, PhoneSharing.SVC, 5, share(3, "+1"))
        while (sms.lastSentMultimediaMessageParams == null) delay(20)
        shadowOf(sms.lastSentMultimediaMessageParams.sentIntent).let { app.sendOrderedBroadcast(it.savedIntent, null, null, null, Activity.RESULT_OK, null, null) }
        val answer = async { line.next() }
        while (!answer.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); delay(20) }
        answer.await().pinned("sharing share, sent", "2.3" to isNow(1000))
    }

    @Test
    fun `a like, and one taken back`() =
        assertEquals(listOf(true, false, false, false), listOf(Pb.int(1, 1), Pb.int(1, 0), ByteArray(0), byteArrayOf(8)).map(PhoneMedia::likes))

    @Test
    fun `the music player`() = lineTest { line ->
        val service = PhoneMedia(app, CompanionDevice(app), EntryComponents(app), log, testScopes(), defaultDispatcher = Dispatchers.Default)
        suspend fun idle() { repeat(3) { shadowOf(Looper.getMainLooper()).idle(); yield() } }
        line.ask(service, PhoneMedia.SVC, 3); line.pinNext("media info, no access")
        line.ask(service, PhoneMedia.SVC, 12, Pb.bytes(1, Pb.int(1, 1))); line.pinNext("media playlists")
        line.ask(service, PhoneMedia.SVC, 12); line.pinNext("media playlists, no partner")
        line.ask(service, PhoneMedia.SVC, 5); idle()
        line.pinNext("media player, no access")

        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "${app.packageName}/x.Y")
        val controller = MediaSession(app, "player").controller
        val cover = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        shadowOf(controller).setPackageName("com.spotify.music")
        shadowOf(controller).setMetadata(
            MediaMetadata.Builder().putRating(MediaMetadata.METADATA_KEY_USER_RATING, Rating.newHeartRating(true))
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover).build(),
        )
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(controller)
        val fresh = PhoneMedia(app, CompanionDevice(app), EntryComponents(app), log, testScopes(), defaultDispatcher = Dispatchers.Default)
        line.ask(fresh, PhoneMedia.SVC, 5, channel = 0x8002); idle()
        // The first one hears of the player too, on its own channel.
        line.nextOn(2).pinned("media player, spotify")
        val jpeg = ByteArrayOutputStream().also { cover.compress(Bitmap.CompressFormat.JPEG, 40, it) }.toByteArray()
        var got = ByteArray(0)
        do {
            val m = line.nextOn(2); val piece = jpeg.copyOfRange(got.size, minOf(jpeg.size, got.size + 1024)); got += piece
            assertArrayEquals(Pb.bytes(1, piece), m.payload); assertEquals(if (got.size == jpeg.size) 102 else 101, m.type)
        } while (got.size < jpeg.size)
        line.ask(fresh, PhoneMedia.SVC, 3, channel = 0x8002); line.nextOnType(4).pinned("media info, spotify")
    }

    private suspend fun Line.nextOnType(type: Int): Dx { while (true) next().let { if (it.type == type) return it } }

    @Test
    fun `an app's icon`() = lineTest { line ->
        val icon = ColorDrawable(Color.RED)
        shadowOf(app.packageManager).apply { installPackage(PackageInfo().apply { packageName = "a.b" }); setApplicationIcon("a.b", icon) }
        val service = NotifyIcons(app, defaultDispatcher = Dispatchers.Default)
        line.ask(service, 46, 9, Pb.text(1, "no.such")); line.pinNext("icon unknown")
        line.ask(service, 46, 9, Pb.text(1, "a.b"))
        val jpeg = icon.iconBytes(78, Bitmap.CompressFormat.JPEG)
        line.next().let { assertEquals(10, it.type); assertArrayEquals(Pb.text(1, "a.b") + Pb.int(2, 1) + Pb.bytes(3, jpeg), it.payload) }
    }

    @Test
    fun `motion activity is never on`() = lineTest { line ->
        line.ask(MotionActivityResponder(), MotionActivityResponder.SVC, 1); line.pinNext("motion activity")
    }

    // --- sensors ---

    private val sensors get() = app.getSystemService(SensorManager::class.java)
    private fun start(vararg sensor: Long) = Pb.bytes(1, sensor.map { it.toByte() }.toByteArray()) + float(2, 10f)

    private fun reading(type: Int, at: Long, vararg values: Float) =
        shadowOf(sensors).sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(sensors.getDefaultSensor(type)!!).setTimestamp(at).setValues(values).build())

    @Test
    fun `a sensor the phone lacks, and one nobody knows`() = lineTest { line ->
        val service = PhoneSensors(app, log, testScopes())
        line.ask(service, PhoneSensors.SVC, 1, start(2)); line.pinNext("sensor lacking")
        line.ask(service, PhoneSensors.SVC, 1, start(9)); line.pinNext("sensor unknown")
        // Sensors not packed are read too.
        line.ask(service, PhoneSensors.SVC, 1, Pb.int(1, 9)); line.pinNext("sensor unknown")
    }

    @Test
    fun `readings of one sensor and of the orientation`() = lineTest { line ->
        val service = PhoneSensors(app, log, testScopes())
        for (type in listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_ROTATION_VECTOR)) shadowOf(sensors).addSensor(ShadowSensor.newInstance(type))
        line.ask(service, PhoneSensors.SVC, 1, start(0))
        reading(Sensor.TYPE_ACCELEROMETER, 1_000_000_000, 1f, -2f, 9.8f)
        line.pinNext("sensor accelerometer", "1.2" to isNow(1000))
        line.ask(service, PhoneSensors.SVC, 2, start(0))
        line.ask(service, PhoneSensors.SVC, 1, start(5))
        reading(Sensor.TYPE_ROTATION_VECTOR, 1_000_000_000, .5f, .5f, .5f, .5f)
        line.pinNext("sensor orientation", "1.2" to isNow(1000))
    }

    @Test
    fun `readings come no faster than asked for`() = lineTest { line ->
        val service = PhoneSensors(app, log, testScopes())
        shadowOf(sensors).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        line.ask(service, PhoneSensors.SVC, 1, start(0))
        // Ten a second were asked for, so the second one is too soon.
        for ((ms, x) in listOf(1_000L to 1f, 1_050L to 2f, 1_100L to 3f)) reading(Sensor.TYPE_ACCELEROMETER, ms * 1_000_000, x, 0f, 0f)
        val sent = ArrayList<Float>()
        while (sent.size < 2) sent += SensorData.parseFrom(line.next().payload).readingsList.map { it.x }
        assertEquals(listOf(1f, 3f), sent)
    }

    // --- timers and maps ---

    @Test
    fun `timers, alarms and reminders`() = lineTest { line ->
        val service = Timers(File(folder(), "timers.json"))
        suspend fun sync(name: String) = line.pinNext("timers sync $name", "2" to ::isUuidText)
        val timer = Pb.text(1, "t1") + Pb.int(2, 1) + Pb.text(6, "Pasta") + Pb.bytes(101, Pb.int(1, 60_000))
        line.ask(service, SVC_TAR, 10); line.pinNext("timers asked"); sync("none")
        line.ask(service, SVC_TAR, 1, Pb.bytes(1, timer)); line.pinNext("timers create"); sync("one")
        line.ask(service, SVC_TAR, 3, Pb.bytes(1, timer + Pb.text(6, "Rice"))); line.pinNext("timers update"); sync("changed")
        line.ask(service, SVC_TAR, 3, Pb.bytes(1, Pb.text(1, "zz"))); line.pinNext("timers update, unknown")
        line.ask(service, SVC_TAR, 7, Pb.bytes(1, Pb.int(2, 1))); line.pinNext("timers query")
        line.ask(service, SVC_TAR, 7, Pb.bytes(1, Pb.int(2, 2))); line.pinNext("timers query, none")
        line.ask(service, SVC_TAR, 5, Pb.bytes(1, Pb.text(1, "zz"))); line.pinNext("timers delete, unknown")
        line.ask(service, SVC_TAR, 5, Pb.bytes(1, Pb.text(1, "t1"))); line.pinNext("timers delete"); sync("gone")
        // With no id of its own it gets one.
        line.ask(service, SVC_TAR, 1, Pb.bytes(1, Pb.int(2, 2))); line.pinNext("timers create, no id", "2.1" to ::isUuidText)
    }

    @Test
    fun `the maps app's own services`() = lineTest { line ->
        for (type in 2..18 step 2) { line.ask(MapsSupport(), MapsSupport.SVC, type); line.pinNext("maps support $type") }
        val kept = MapsStore(app, OwnDisk().stores)
        for ((locale, name) in listOf(Locale.US to "us", Locale.ITALY to "italy")) {
            Locale.setDefault(locale)
            Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, if (locale == Locale.US) "12" else "24")
            line.ask(kept, MapsStore.SVC, 0); line.pinNext("maps store $name")
        }
        val changed = Pb.bytes(1, Pb.int(1, 1) + Pb.int(3, 2) + Pb.bytes(7, ByteArray(0)))
        line.ask(kept, MapsStore.SVC, 1, changed); line.pinNext("maps store set")
        line.ask(kept, MapsStore.SVC, 0); line.pinNext("maps store changed")
    }

    // --- hearing and motion ---

    @Test
    fun `hearing, from the phone`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val hearing = DefaultHearingRepository(glasses)
        hearing.start(FocusStyle.BOOSTED)
        // App data {1 key, 2 value} pairs: the session id is random.
        line.next().let { m ->
            val text = String(m.payload, Charsets.ISO_8859_1)
            val id = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").find(text)!!.value
            pin("hearing start", text.replace(id, "1".repeat(36)).toByteArray(Charsets.ISO_8859_1))
        }
        hearing.stop(); line.pinNext("hearing stop")
        hearing.tune(FocusStyle.STANDARD, -2); line.pinNext("hearing tune", "11" to ::isUuidText)
        // The request id is the run's random high half and a count, as the Meta app's.
        val requestId = "5" to { b: ByteArray -> b.size == 10 }
        hearing.tuneCorrection(CorrectionTone(3, -3, 9, noisy = true)); line.pinNext("hearing correction, noisy", requestId)
        hearing.tuneCorrection(CorrectionTone()); line.pinNext("hearing correction", requestId)
        hearing.resume(); line.pinNext("hearing resume", "1" to ::isUuidText)
        val tone = async { hearing.playTone(Ear.RIGHT, 2000, 35, on = true) }
        line.next().let { m ->
            val id = Pb.read(m.payload).getValue(5).single() as Long
            assertEquals(2, m.type)
            assertArrayEquals(Pb.int(1, 2) + Pb.int(2, 2000) + Pb.int(3, 35) + Pb.int(4, 1) + Pb.int(5, id), m.payload)
        }
        // Answered on the channel the glasses opened, and everything after goes there.
        line.ask(hearing, 31337, 17, Pb.int(3, 1), channel = 0x8005)
        assertTrue(tone.await())
        val fit = async { hearing.fit(Thresholds(10, 20, 30), Thresholds(15, 25, 999)) }
        line.pinNext("hearing fit", "3" to ::isUuidText)
        line.ask(hearing, 31337, 6, Pb.int(1, 1), channel = 0x8005)
        assertTrue(fit.await())
    }

    @Test
    fun `speech and motion from the glasses' daemon`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val motion = GlassesMotion(glasses, log, testScopes(), snApp = SnApp())
        suspend fun restart(name: String) {
            line.next().pinned("motion $name stop"); sayIntent(session)
            line.next().pinned("motion $name start"); sayIntent(session)
        }
        val said = async { motion.say(" Hello ") }
        restart("speech")
        line.pinNext("motion speech configure"); session.say(1027, 8, Pb.int(2, 1))
        line.pinNext("motion speech play"); session.say(1027, 41, Pb.int(2, 1))
        said.await()

        val samples = async { withTimeoutOrNull(20_000) { motion.samples(50).first() } }
        restart("stream")
        line.pinNext("motion reset")
        line.pinNext("motion configure"); session.say(1027, 8, Pb.int(2, 1))
        line.pinNext("motion record"); session.say(1027, 2, Pb.int(2, 1))
        line.pinNext("motion subscribe"); session.say(1027, 31, Pb.int(2, 1) + Pb.text(4, "accelerometer"))
        val triple = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putDouble(1.0).putDouble(2.0).putDouble(3.0).array()
        val batch = Pb.bytes(1, Pb.text(1, "accelerometer") + Pb.bytes(2, byteArrayOf(7)) + Pb.bytes(3, triple) + Pb.int(4, 3))
        val feeding = launch { while (true) { session.say(1027, 32, batch); delay(50) } }
        assertEquals(7_000_000L, samples.await()!!.time)
        feeding.cancel()
        line.pinNext("motion unsubscribe"); line.pinNext("motion stop recording"); line.pinNext("motion cleanup"); line.pinNext("motion stop daemon")
    }

    private fun sayIntent(session: PretendSession) = session.say(28, SnApp.MT_SNINTENT + 1, ByteArray(0))

    // --- web apps ---

    private fun webApps(glasses: DefaultGlassesRepository): Triple<DefaultWebAppRepository, DefaultGlassesSettingsRepository, DefaultWebAppGrantRepository> {
        val stores = OwnDisk().leave(Shelf.SETTINGS, "web_app_bluetooth", """["https://a.b"]""")
        val airship = AirshipReceiver(folder())
        val bluetooth = DefaultWebAppBluetoothRepository(stores, DefaultGlassesConfigRepository(app, glasses, airship, media(glasses, airship), testScopes(), ioDispatcher = Dispatchers.IO), log)
        val settings = DefaultGlassesSettingsRepository(glasses, RlDriveResponder(), testScopes())
        val kit = DefaultWebAppGrantRepository(stores, bluetooth, log, testScopes())
        return Triple(DefaultWebAppRepository(app, { glasses }, { settings }, WebBleScans(app, { kit }, log, testScopes()), log, testScopes()), settings, kit)
    }

    @Test
    fun `managing the glasses' web apps`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val (service, settings, _) = webApps(glasses)
        val entry = Pb.bytes(3, Pb.text(1, "k1") + Pb.bytes(2, Pb.bytes(1, Pb.text(1, "Clock") + Pb.bytes(2, Pb.text(1, "https://clock.example/icon.png") + Pb.int(2, 64))) + Pb.text(2, "https://clock.example")))
        assertTrue(settings.write("partner_app_settings", Base64.encodeToString(entry, Base64.NO_WRAP)))
        suspend fun manage(action: Long, name: String, rest: ByteArray = ByteArray(0)) {
            line.ask(service, DefaultWebAppRepository.SVC, 15, Pb.text(1, "r1") + Pb.int(2, action) + rest, channel = 0x8077)
            line.nextOn(0x77).pinned("web apps $name")
        }
        manage(3, "list"); manage(1, "create, not https", Pb.text(4, "http://a.b")); manage(1, "create, not read", Pb.text(4, "https://a.b"))
        manage(2, "delete, unknown", Pb.text(5, "zz")); manage(4, "update, unknown", Pb.text(5, "zz")); manage(5, "open"); manage(6, "status"); manage(9, "unknown")
        line.ask(service, DefaultWebAppRepository.SVC, 11, Pb.text(1, "r2") + Pb.text(2, "https://a.b"), channel = 0x8077); line.nextOn(0x77).pinned("web apps cookies")
    }

    private fun seen(rssi: Int, power: Int?, record: ByteArray?): ScanResult {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        val parsed = record?.let { ScanRecord::class.java.getMethod("parseFromBytes", ByteArray::class.java).invoke(null, it) as ScanRecord }
        return ScanResult(device, 0, 1, 0, 0, power ?: ScanResult.TX_POWER_NOT_PRESENT, rssi, 0, parsed, 0)
    }

    private val scanner get() = app.getSystemService(BluetoothManager::class.java).adapter.bluetoothLeScanner
    private fun callback() = shadowOf(scanner).scanCallbacks.single()

    @Test
    fun `devices a web app scans for`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val (service, _, _) = webApps(glasses)
        allow(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        line.ask(service, DefaultWebAppRepository.SVC, 17, Pb.text(1, "s1") + Pb.int(2, 1) + Pb.int(3, 1), channel = 0x8077)
        line.nextOn(0x77).pinned("web scan started")
        callback().onScanResult(1, seen(rssi = 4, power = null, record = null))
        line.nextOn(0x77).pinned("web scan bare", "10" to isNow(1000))
        line.ask(service, DefaultWebAppRepository.SVC, 19, channel = 0x8077)

        line.ask(service, DefaultWebAppRepository.SVC, 17, Pb.text(1, "s2") + Pb.int(2, 1), channel = 0x8078); line.nextOn(0x78)
        val full = bytes("0409486921") + bytes("03030d18") + bytes("05ffe000aabb") + bytes("04160f1864")
        callback().onScanResult(1, seen(rssi = 4, power = 7, record = full))
        line.nextOn(0x78).pinned("web scan full", "10" to isNow(1000))
    }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `a real signal strength, below zero`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val (service, _, _) = webApps(glasses)
        allow(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        line.ask(service, DefaultWebAppRepository.SVC, 17, Pb.text(1, "s1") + Pb.int(2, 1), channel = 0x8077); line.nextOn(0x77)
        callback().onScanResult(1, seen(rssi = -60, power = -7, record = null))
        val sent = Wire.parse(line.nextOn(0x77).payload)
        assertEquals(listOf(-60L, -7L), listOf(sent.varint(4), sent.varint(5)))
    }

    @Test
    fun `a web app speaking to the kit through a scan hears its answer`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val (service, _, kit) = webApps(glasses)
        val gate = object : Gate {
            override fun admit(uid: Int): Caller? = null
            override fun granted(caller: Caller): Set<Scope> = emptySet()
            override fun grants(): Map<String, Set<Scope>> = emptyMap()
            override fun setGranted(app: String, scopes: Set<Scope>) = false
            override fun greeted(caller: Caller, hello: Hello) = Unit
        }
        kit.start(Dispatcher("1", gate, Routes()) {})
        fun scan(id: Int, json: String): ByteArray {
            val frame = "VDK1".toByteArray() + 0 + ByteBuffer.allocate(4).putInt(id).array() + json.toByteArray()
            return Pb.text(1, "s1") + Pb.bytes(4, Pb.bytes(4, Pb.int(1, 0xFFFF) + Pb.bytes(2, Pb.bytes(1, frame))))
        }
        line.ask(service, DefaultWebAppRepository.SVC, 17, scan(1, """{"origin":"https://a.b","session":"x","open":true}"""), channel = 0x8077)
        line.nextOn(0x77).pinned("kit web app opened")
        line.ask(service, DefaultWebAppRepository.SVC, 17, scan(2, """{"origin":"https://a.b","session":"x","rpc":{"jsonrpc":"2.0","id":1,"method":"no.such"}}"""), channel = 0x8078)
        line.nextOn(0x78)
        val sent = KitAdvertisement.parseFrom(line.nextOn(0x77).payload)
        assertEquals(listOf(-40, 1), listOf(sent.rssi, sent.unknown11))
        val frame = sent.manufacturerData.data.toByteArray()
        assertEquals("VDK1", frame.copyOf(4).decodeToString())
        assertTrue(""""id":1""" in frame.decodeToString())
    }
}
