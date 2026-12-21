package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.MT_END_WIFI_SESSION
import com.macedonga.visor.data.glasses.connection.MT_LEAVE_ACCESS_POINT
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.WifiUnavailable
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.BluetoothImport
import com.macedonga.visor.data.media.BugReports
import com.macedonga.visor.data.media.CaptureList
import com.macedonga.visor.data.media.ImportProgress
import com.macedonga.visor.data.media.MediaNotes
import com.macedonga.visor.data.media.NAMESPACE_BUGREPORT
import com.macedonga.visor.data.media.NAMESPACE_MEDIA
import com.macedonga.visor.data.media.Offer
import com.macedonga.visor.data.media.PreviewFetcher
import com.macedonga.visor.data.media.Received
import com.macedonga.visor.data.media.Redelivery
import com.macedonga.visor.data.media.SVC_MEDIA
import com.macedonga.visor.data.media.WifiImport
import com.macedonga.visor.data.proto.meta.wearable.bugreporter.RequestBugReportResponse
import com.macedonga.visor.data.proto.meta.wearable.bugreporter.requestBugReportResponse
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.Asset
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.Transfer
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The parts the media import is made of: the list, progress, status lines, previews, bug reports and the two ways in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MediaImportTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private fun folder(): File = Files.createTempDirectory("test").toFile()

    /** A photo: thumbnail and still (kind 2), the motion and frame logs (3, 4). */
    private fun photo(handle: String, at: Long = 0) = Capture(
        handle, 0,
        listOf(
            Asset("$handle-thumb", 2, 10),
            Asset("$handle-still", 2, 1000),
            Asset("$handle-imu", 3, 50),
            Asset("$handle-frames", 4, 50),
        ),
        at,
    )

    private fun received(id: ByteArray, bytes: ByteArray, namespace: String = NAMESPACE_MEDIA, verified: Boolean = true): Received {
        val file = File(folder(), "in").apply { writeBytes(bytes) }
        return Received(Offer(id, bytes.size.toLong(), namespace), file, verified)
    }

    // ---- The capture list ----

    @Test fun `the list keeps one entry per handle, newest first`() {
        val list = CaptureList()
        list.put(photo("a", at = 1)); list.put(photo("b", at = 3)); list.put(photo("a", at = 2))
        assertEquals(listOf("b" to 3L, "a" to 2L), list.all.value.map { it.handle to it.timestampNs })
    }

    @Test fun `the list empties only for another pair`() {
        val list = CaptureList()
        assertTrue(list.listFor("S1"))
        list.put(photo("a"))
        assertFalse(list.listFor("S1"))
        assertEquals(1, list.all.value.size)
        assertTrue(list.listFor("S2"))
        assertTrue(list.all.value.isEmpty())
    }

    @Test fun `a removed capture comes back once, and delivered marks one asset`() {
        val list = CaptureList()
        list.put(photo("a")); list.put(photo("b"))
        assertEquals("a", list.remove("a")?.handle)
        assertNull(list.remove("a"))
        list.markDelivered("b", "b-still")
        val b = list.all.value.single()
        assertEquals(listOf("b-still"), b.assets.filter { it.delivered }.map { it.id })
        assertFalse(b.isNew)
        assertEquals("b", list.owning("b-imu")?.handle)
        assertNull(list.owning("nothing"))
    }

    @Test fun `assets are described for the log`() {
        val list = CaptureList()
        list.put(photo("abcdefghij"))
        assertTrue(list.describe("abcdefghij-still").startsWith(" (photo of abcdefgh, listed as "))
        assertTrue(list.describe("abcdefghij-thumb").startsWith(" (preview of "))
        assertTrue(list.describe("abcdefghij-imu").startsWith(" (motion log of "))
        assertTrue(list.describe("abcdefghij-frames").startsWith(" (frame log of "))
        assertEquals(" (12345678, not in the capture list)", list.describe("123456789"))
    }

    // ---- Progress ----

    @Test fun `progress is null until a file moves, and never goes back`() {
        val progress = ImportProgress()
        val list = listOf(photo("a"))
        // Wanted: still 1000, imu 50, frames 50.
        assertEquals(mapOf("a" to null), progress.of(setOf("a"), emptyList(), list))
        assertEquals(0.5f, progress.of(setOf("a"), listOf(Transfer("a-still", 550, 1000, 0)), list).getValue("a")!!, 0.001f)
        // The still restarts: the fraction holds.
        assertEquals(0.5f, progress.of(setOf("a"), listOf(Transfer("a-still", 10, 1000, 0)), list).getValue("a")!!, 0.001f)
        // The still has arrived and left the transfers; the logs move.
        assertEquals(1f, progress.of(setOf("a"), listOf(Transfer("a-imu", 50, 50, 0), Transfer("a-frames", 50, 50, 0)), list).getValue("a")!!, 0.001f)
        assertEquals(mapOf("b" to null), progress.of(setOf("b"), emptyList(), list))
        // Gone from flight and back: it starts again.
        assertEquals(mapOf("a" to null), progress.of(setOf("a"), emptyList(), list))
    }

    // ---- Status lines ----

    @Test fun `a said line counts as progress, a note does not`() = linkTest {
        val notes = MediaNotes(app)
        val heard = async(start = CoroutineStart.UNDISPATCHED) { notes.lines.take(2).toList() }
        notes.say("one")
        val after = notes.lastProgress
        assertTrue(after > 0)
        Thread.sleep(5)
        notes.note("two")
        assertEquals(after, notes.lastProgress)
        assertEquals(listOf("one", "two"), heard.await())
        assertTrue(notes.grants().matches(Regex("Android \\d+, Wi-Fi (on|off): NEARBY_WIFI_DEVICES (yes|NO), ACCESS_LOCAL_NETWORK (yes|NO), ACCESS_FINE_LOCATION (yes|NO), BLUETOOTH_CONNECT (yes|NO)")))
    }

    // ---- Previews ----

    @Test fun `each missing preview is asked for once a session`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val previews = PreviewFetcher(app, glasses, MediaNotes(app))
        val list = listOf(photo("a"), photo("b"))
        previews.fetch(list)
        assertEquals("a:a-thumb", String(line.nextFor(SVC_MEDIA).payload))
        assertEquals("b:b-thumb", String(line.nextFor(SVC_MEDIA).payload))
        previews.fetch(list)
        previews.newSession()
        previews.fetch(list.take(1))
        assertEquals("a:a-thumb", String(line.nextFor(SVC_MEDIA).payload))
    }

    @Test fun `a kept preview is on the phone until forgotten, and is found again at start`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val previews = PreviewFetcher(app, glasses, MediaNotes(app))
        val jpeg = received(ByteArray(16) { 7 }, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))
        previews.keep(jpeg)
        val id = jpeg.offer.uuid
        val kept = previews.files.value.getValue(id)
        assertArrayEquals(jpeg.file.readBytes(), kept.readBytes())
        assertEquals(kept, PreviewFetcher(app, glasses, MediaNotes(app)).files.value[id])
        // Not asked for: this phone has it.
        previews.fetch(listOf(Capture("c", 0, listOf(Asset(id, 2, 3), Asset("c-still", 2, 100)), 0)))
        previews.forget(id)
        assertFalse(kept.exists())
        assertNull(previews.files.value[id])
    }

    // ---- Bug reports ----

    @Test fun `the glasses' answer to a bug report is said`() = linkTest {
        val notes = MediaNotes(app)
        val reports = BugReports(app, unstarted(), notes)
        val heard = async(start = CoroutineStart.UNDISPATCHED) { notes.lines.take(3).toList() }
        reports.onMessage(ServiceData(BugReports.SVC, 2, requestBugReportResponse { status = RequestBugReportResponse.Status.SUCCESS }.toByteArray()))
        reports.onMessage(ServiceData(BugReports.SVC, 2, requestBugReportResponse { status = RequestBugReportResponse.Status.FAILURE; errorMessage = "busy" }.toByteArray()))
        reports.onMessage(ServiceData(BugReports.SVC, 9, byteArrayOf(1, 2)))
        val lines = heard.await()
        assertEquals("The glasses are making a bug report", lines[0])
        assertTrue(lines[1], lines[1].startsWith("The glasses refused the bug report: busy"))
        assertTrue(lines[2], lines[2].startsWith("Bug reporter: type 9, 2 bytes "))
    }

    @Test fun `a bug report zip is read, and gone from the spool whatever happens`() {
        val reports = BugReports(app, unstarted(), MediaNotes(app))
        var read: ByteArray? = null
        reports.reader = { read = it.readBytes() }
        val zip = received(ByteArray(16) { 9 }, byteArrayOf(0x50, 0x4B, 3, 4), NAMESPACE_BUGREPORT)
        reports.keep(zip)
        assertArrayEquals(byteArrayOf(0x50, 0x4B, 3, 4), read)
        assertFalse(zip.file.exists())
        reports.reader = { error("unreadable") }
        val broken = received(ByteArray(16) { 8 }, byteArrayOf(1), NAMESPACE_BUGREPORT)
        reports.keep(broken)
        assertFalse(broken.file.exists())
    }

    // ---- Wi-Fi and Bluetooth ----

    @Test fun `Wi-Fi is not tried without glasses or their key`() = lineTest { line ->
        val notes = MediaNotes(app)
        val store = DefaultOwnedPairsRepository(folder(), KeystoreSealer(), Dispatchers.IO)
        fun wifi(glasses: DefaultGlassesRepository) =
            WifiImport(app, glasses, AirshipReceiver(folder()), store, { _, _ -> error("no session") }, LastFrequency(OwnDisk().stores), notes, testScopes(), awareOff(glasses))
        FakeKeystore.install()
        val none = wifi(unstarted())
        assertEquals("no glasses connected", failsWith<WifiUnavailable> { none.fetch(listOf(photo("a"))) }.message)
        val (glasses, _) = connected(line)
        val keyless = wifi(glasses)
        assertEquals("these glasses have no key on this phone", failsWith<WifiUnavailable> { keyless.fetch(listOf(photo("a"))) }.message)
        assertFalse(keyless.onWifi)
    }

    private val overWifi = GlassesTarget(GlassesLink.Wifi("192.168.49.20", 20203), "S1")
    private val key = IdentityBundle(ByteArray(8) { 7 }, "AA:BB:CC:DD:EE:FF", "S1", "2026-01-01T00:00:00Z", "change-owner", "owned")

    @Test fun `a Wi-Fi session that ends tells the glasses to leave the group`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val airship = AirshipReceiver(folder())
        val session = PretendSession(line)
        val wifi = WifiImport(app, glasses, airship, DefaultOwnedPairsRepository(folder(), KeystoreSealer(), Dispatchers.IO), { _, _ -> session }, LastFrequency(OwnDisk().stores), MediaNotes(app), testScopes(), awareOff(glasses))
        val got = async { wifi.receive(overWifi, key, emptyList()) }
        session.say(LinkStateChanged(LinkState.READY))
        delay(300)
        // Their queue is empty: done.
        line.ask(airship, SVC_AIRSHIP, 10)
        assertTrue(withTimeout(5_000) { got.await() })
        assertEquals(MT_LEAVE_ACCESS_POINT, withTimeout(5_000) { line.nextFor(SVC_ATC) }.type)
    }

    @Test fun `the glasses' EndWifiSession ends the Wi-Fi session at once`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val session = PretendSession(line)
        val wifi = WifiImport(app, glasses, AirshipReceiver(folder()), DefaultOwnedPairsRepository(folder(), KeystoreSealer(), Dispatchers.IO), { _, _ -> session }, LastFrequency(OwnDisk().stores), MediaNotes(app), testScopes(), awareOff(glasses))
        val got = async { wifi.receive(overWifi, key, listOf(photo("a"))) }
        session.say(LinkStateChanged(LinkState.READY))
        session.say(SVC_ATC, MT_END_WIFI_SESSION, ByteArray(0))
        withTimeout(5_000) { got.await() }
        assertNull("they ended it: no leave", withTimeoutOrNull(500) { line.nextFor(SVC_ATC) })
    }

    @Test fun `what did not come is asked for again, the whole capture when none of it did, three times at most`() = lineTest { line ->
        val again = Redelivery()
        val c = photo("a")
        val all = c.wanted.map { it.id }.toSet()
        again.next(c, all)!!(line.mux)
        val whole = line.nextFor(SVC_MEDIA)
        assertEquals(0x80, whole.type)
        assertEquals("a", String(whole.payload))
        again.next(c, setOf("a-imu", "elsewhere"))!!(line.mux)
        val one = line.nextFor(SVC_MEDIA)
        assertEquals(0x83, one.type)
        assertEquals("a:a-imu", String(one.payload))
        assertNotNull(again.next(c, all))
        assertNull("three tries a capture", again.next(c, all))
        assertNull("nothing of it owed", Redelivery().next(c, setOf("elsewhere")))
    }

    @Test fun `over Bluetooth each capture is asked for on link 1, until none is in flight`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val bluetooth = BluetoothImport(glasses, MediaNotes(app))
        val inFlight = MutableStateFlow(setOf("a", "b"))
        val fetched = async { bluetooth.fetch(listOf(photo("a"), photo("b")), inFlight) }
        assertEquals("a:1", String(line.nextFor(SVC_MEDIA).payload))
        assertEquals("b:1", String(line.nextFor(SVC_MEDIA).payload))
        bluetooth.active.first { it }
        inFlight.value = setOf("b", "c")
        inFlight.value = setOf("c")
        assertTrue(fetched.await())
        bluetooth.end()
        assertFalse(bluetooth.active.value)
    }

    private fun unstarted(): DefaultGlassesRepository {
        FakeKeystore.install()
        return DefaultGlassesRepository(
            DefaultOwnedPairsRepository(folder(), KeystoreSealer(), Dispatchers.IO),
            { _, _ -> error("no session") },
            ioDispatcher = Dispatchers.IO,
        )
    }
}
