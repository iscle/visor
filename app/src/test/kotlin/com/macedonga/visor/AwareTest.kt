package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.glasses.connection.AwareFailure
import com.macedonga.visor.data.glasses.connection.AwareHandshake
import com.macedonga.visor.data.glasses.connection.AwarePath
import com.macedonga.visor.data.glasses.connection.AwarePlan
import com.macedonga.visor.data.glasses.connection.AwareRadio
import com.macedonga.visor.data.glasses.connection.AwareResult
import com.macedonga.visor.data.glasses.connection.AwareServiceInfo
import com.macedonga.visor.data.glasses.connection.AwareTimeouts
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.MT_DESTROY_WIFI_AWARE
import com.macedonga.visor.data.glasses.connection.MT_PUBLISH_WIFI_AWARE
import com.macedonga.visor.data.glasses.connection.MT_WIFI_AWARE_INFO
import com.macedonga.visor.data.glasses.connection.MT_WIFI_AWARE_PAIRING_STATUS
import com.macedonga.visor.data.glasses.connection.MT_WIFI_AWARE_PIN
import com.macedonga.visor.data.glasses.connection.MT_WIFI_AWARE_REQUEST_PIN
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.link.AwareLink
import com.macedonga.visor.data.link.NoAwareRadio
import com.macedonga.visor.data.live.LiveAppStart
import com.macedonga.visor.data.live.LiveDevice
import com.macedonga.visor.data.live.LiveNotes
import com.macedonga.visor.data.live.LiveWifiSession
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.MediaNotes
import com.macedonga.visor.data.media.WifiImport
import com.macedonga.visor.data.preferences.WifiAwareChoice
import com.macedonga.visor.data.proto.oculus.atc.PublishWifiAwareNetwork
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.LiveWifi
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An AwareLink that is off, as it is until the person turns it on. */
fun awareOff(glasses: DefaultGlassesRepository) =
    AwareLink(glasses, WifiAwareChoice(OwnDisk().stores), { error("Wi-Fi Aware is off: no radio") })

/** Wi-Fi Aware: the svc10 messages it takes, the fallback to Wi-Fi Direct, and the switch that turns it on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AwareTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val plan = AwarePlan(AwarePlan.SERVICE_NAME, AwarePlan.PORT, "Visor", "Pixel 9", "Google")
    private val fast = AwareTimeouts(pinMs = 2_000, publishMs = 2_000, discoverMs = 2_000, pairMs = 2_000, networkMs = 2_000)
    private val path = AwarePath("fe80::1%aware_data0", 20203, null)
    private val key = IdentityBundle(ByteArray(8) { 7 }, "AA:BB:CC:DD:EE:FF", "S1", "2026-01-01T00:00:00Z", "change-owner", "owned")

    /** A radio that does as it is told, and says what it was asked. */
    private class FakeRadio(
        val why: String? = null,
        val found: ByteArray? = ByteArray(0),
        val pairs: Boolean = true,
        val path: AwarePath? = null,
        val hold: Boolean = false,
    ) : AwareRadio {
        val did = mutableListOf<String>()
        var closed = 0

        override fun unsupported() = why
        override suspend fun attach() = true.also { did += "attach" }
        override suspend fun discover(serviceName: String): ByteArray? {
            did += "discover $serviceName"
            if (hold) awaitCancellation()
            return found
        }
        override suspend fun pair(pin: String) = pairs.also { did += "pair $pin" }
        override suspend fun connect(plan: AwarePlan, passphrase: String?) = path.also { did += "connect $passphrase" }
        override fun close() { closed++ }
    }

    private fun on(glasses: DefaultGlassesRepository, radio: AwareRadio) =
        AwareLink(glasses, WifiAwareChoice(OwnDisk().stores).also { it.set(true) }, { radio }, fast)

    // The PIN asked for and answered, then the publish read and answered with [status]: what the glasses saw.
    private suspend fun Line.pinThenPublish(session: PretendSession, pin: String = "123456", status: Int = 1): PublishWifiAwareNetwork {
        val ask = nextFor(SVC_ATC)
        assertEquals(MT_WIFI_AWARE_REQUEST_PIN, ask.type)
        assertEquals("the PIN request is empty", 0, ask.payload.size)
        session.say(SVC_ATC, MT_WIFI_AWARE_PIN, Pb.int(1, 1) + Pb.text(2, pin))
        val publish = nextFor(SVC_ATC)
        assertEquals(MT_PUBLISH_WIFI_AWARE, publish.type)
        session.say(SVC_ATC, MT_WIFI_AWARE_INFO, Pb.int(1, status.toLong()))
        return PublishWifiAwareNetwork.parseFrom(publish.payload)
    }

    @Test fun `the PIN comes before the publish, which carries the plan and v4 session uuids`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val radio = FakeRadio(found = AwareServiceInfo("Visor", "Google", "Pixel 9").encode(), path = path)
        val heard = mutableListOf<String>()
        val run = async { AwareHandshake(glasses, radio, { synchronized(heard) { heard += it } }, fast).run(plan) }
        val ask = line.nextFor(SVC_ATC)
        assertEquals(MT_WIFI_AWARE_REQUEST_PIN, ask.type)
        session.say(SVC_ATC, MT_WIFI_AWARE_PIN, Pb.int(1, 1) + Pb.text(2, "123456"))
        val sent = line.nextFor(SVC_ATC)
        assertEquals(MT_PUBLISH_WIFI_AWARE, sent.type)
        val publish = PublishWifiAwareNetwork.parseFrom(sent.payload)
        for (uuid in listOf(publish.connectionSessionUuid, publish.transportSessionUuid)) assertTrue(isUuidBytes(uuid.toByteArray()))
        assertEquals(UUID.fromString(publish.connectionSessionId), publish.connectionSessionUuid.toByteArray().let { b -> ByteBuffer.wrap(b).let { UUID(it.long, it.long) } })
        // Field by field against the numbers the glasses read, the session ids stilled.
        val stilled = listOf("7", "8", "13", "14").fold(sent.payload) { out, field -> still(out, field) { it.size == 16 || it.size == 36 } }
        val expected = Pb.text(1, "Visor") + Pb.text(2, "Pixel 9") + Pb.text(3, "Google") + Pb.text(4, "_visor._tcp") + Pb.int(5, 20203) + Pb.int(6, 6) +
            Pb.bytes(7, ByteArray(36) { 0x11 }) + Pb.bytes(8, ByteArray(36) { 0x11 }) + Pb.int(12, 1) +
            Pb.bytes(13, ByteArray(16) { 0x11 }) + Pb.bytes(14, ByteArray(16) { 0x11 })
        assertEquals(expected.toHexString(), stilled.toHexString())
        session.say(SVC_ATC, MT_WIFI_AWARE_PAIRING_STATUS, Pb.int(1, 1))
        session.say(SVC_ATC, MT_WIFI_AWARE_INFO, Pb.int(1, 1))
        val up = withTimeout(5_000) { run.await() } as AwareResult.Up
        assertEquals(path, up.path)
        // Six digits are not a passphrase: the data path is asked for on the pairing alone.
        assertEquals(listOf("attach", "discover _visor._tcp", "pair 123456", "connect null"), radio.did)
        assertEquals("up, the radio is the caller's", 0, radio.closed)
        assertNull("nothing to stop", withTimeoutOrNull(300) { line.nextFor(SVC_ATC) })
        assertTrue(synchronized(heard) { heard.any { "with our names" in it } })
        up.release()
        assertEquals(1, radio.closed)
    }

    @Test fun `a whole secret in the PIN answer is the data path's passphrase`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val radio = FakeRadio(path = path)
        val run = async { AwareHandshake(glasses, radio, {}, fast).run(plan) }
        line.pinThenPublish(session, pin = "12345678")
        withTimeout(5_000) { run.await() } as AwareResult.Up
        assertEquals("connect 12345678", radio.did.last())
    }

    @Test fun `a phone without Aware pairing sends the glasses nothing`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val radio = FakeRadio(why = "no Wi-Fi Aware pairing")
        val result = AwareHandshake(glasses, radio, {}, fast).run(plan) as AwareResult.Failed
        assertEquals(AwareFailure.Unsupported("no Wi-Fi Aware pairing"), result.failure)
        assertTrue(radio.did.isEmpty())
        assertNull(withTimeoutOrNull(300) { line.nextFor(SVC_ATC) })
        assertEquals("Android before 14 is never asked", AwareFailure.Unsupported("it needs Android 14"),
            (AwareHandshake(glasses, NoAwareRadio("it needs Android 14"), {}, fast).run(plan) as AwareResult.Failed).failure)
    }

    @Test fun `a refused publish, a failed pairing and a missing data path each tell the glasses to stop`() = lineTest { line ->
        val (glasses, session) = connected(line)
        for ((radio, status, failure) in listOf(
            Triple(FakeRadio(), 3, AwareFailure.Refused("publish", 3)),
            Triple(FakeRadio(pairs = false), 1, AwareFailure.PairingFailed),
            Triple(FakeRadio(path = null), 1, AwareFailure.NoNetwork),
            Triple(FakeRadio(found = null), 1, AwareFailure.NoPeer),
        )) {
            val run = async { AwareHandshake(glasses, radio, {}, fast).run(plan) }
            line.pinThenPublish(session, status = status)
            assertEquals(failure, (withTimeout(5_000) { run.await() } as AwareResult.Failed).failure)
            val stop = withTimeout(5_000) { line.nextFor(SVC_ATC) }
            assertEquals(MT_DESTROY_WIFI_AWARE, stop.type)
            assertEquals(0, stop.payload.size)
            assertEquals(1, radio.closed)
        }
    }

    @Test fun `no PIN, or a DataX error for it, stops before anything is published`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val silent = FakeRadio()
        val unanswered = async { AwareHandshake(glasses, silent, {}, fast).run(plan) }
        assertEquals(MT_WIFI_AWARE_REQUEST_PIN, line.nextFor(SVC_ATC).type)
        assertEquals(AwareFailure.NoAnswer("PIN request"), (withTimeout(5_000) { unanswered.await() } as AwareResult.Failed).failure)
        val refused = async { AwareHandshake(glasses, FakeRadio(), {}, fast).run(plan) }
        val ask = line.nextFor(SVC_ATC)
        session.say(DataXError(SVC_ATC, ask.channel, 0x1007))
        assertEquals(AwareFailure.Refused("PIN request", 0x1007), (withTimeout(5_000) { refused.await() } as AwareResult.Failed).failure)
        assertNull("nothing published, nothing to stop", withTimeoutOrNull(300) { line.nextFor(SVC_ATC) })
        assertEquals(1, silent.closed)
    }

    @Test fun `cancelled after the publish, the glasses are still told to stop`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val radio = FakeRadio(hold = true)
        val run = async { AwareHandshake(glasses, radio, {}, fast.copy(discoverMs = 60_000)).run(plan) }
        line.pinThenPublish(session)
        while (radio.did.size < 2) delay(10)
        run.cancel()
        assertEquals(MT_DESTROY_WIFI_AWARE, withTimeout(5_000) { line.nextFor(SVC_ATC) }.type)
        assertEquals(1, radio.closed)
    }

    @Test fun `the service info is the glasses' TLV, 0x04 and a little-endian length, labels split at dots`() {
        fun label(text: String) = byteArrayOf(text.length.toByte()) + text.toByteArray()
        val body = label("pairingName=Visor") + label("vendorName=Google") + label("modelName=Pixel 9")
        assertArrayEquals(byteArrayOf(4, body.size.toByte(), 0) + body, AwareServiceInfo("Visor", "Google", "Pixel 9").encode())
        val dotted = label("pairingName=Visor") + label("vendorName=Acme") + label("modelName=X1") + label("5")
        assertArrayEquals(byteArrayOf(4, dotted.size.toByte(), 0) + dotted, AwareServiceInfo("Visor", "Acme", "X1.5").encode())
        val long = AwareServiceInfo("V".repeat(200), "v", "m").encode()
        assertEquals(long.size - 3, (long[1].toInt() and 0xFF) or (long[2].toInt() and 0xFF shl 8))
    }

    private fun unstartedGlasses(): DefaultGlassesRepository {
        FakeKeystore.install()
        return DefaultGlassesRepository(
            DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO),
            { _, _ -> error("no session") },
            ioDispatcher = Dispatchers.IO,
        )
    }

    @Test fun `Wi-Fi Aware is off until it is turned on`() {
        val choice = WifiAwareChoice(OwnDisk().stores)
        assertFalse(choice.on.value)
        assertFalse(AwareLink(unstartedGlasses(), choice, { error("not while off") }).on)
        choice.set(true)
        assertTrue(choice.on.value)
    }

    // ---- imports and the Live view ----

    @Test fun `media over Aware ask for the captures, and the session ends with a stop instead of a leave`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val wifi = PretendSession(line)
        val airship = AirshipReceiver(Files.createTempDirectory("test").toFile())
        val radio = FakeRadio(path = path)
        val import = WifiImport(app, glasses, airship, DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO),
            { target, _ -> wifi.also { assertEquals(GlassesLink.Wifi(path.host, path.port, null), target.link) } }, LastFrequency(OwnDisk().stores), MediaNotes(app), testScopes(), on(glasses, radio))
        val got = async { import.overAware(GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:FF"), "S1"), key, emptyList()) }
        line.pinThenPublish(session)
        wifi.say(LinkStateChanged(LinkState.READY))
        delay(300)
        line.ask(airship, SVC_AIRSHIP, 10)
        assertEquals(true, withTimeout(5_000) { got.await() })
        val stop = withTimeout(5_000) { line.nextFor(SVC_ATC) }
        assertEquals(MT_DESTROY_WIFI_AWARE, stop.type)
        assertFalse(import.onWifi)
        assertEquals(1, radio.closed)
    }

    @Test fun `media fall back to Wi-Fi Direct when Aware is refused or missing`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val store = DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO)
        val target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:FF"), "S1")
        fun import(radio: AwareRadio) = WifiImport(app, glasses, AirshipReceiver(Files.createTempDirectory("test").toFile()), store,
            { _, _ -> error("no session without a data path") }, LastFrequency(OwnDisk().stores), MediaNotes(app), testScopes(), on(glasses, radio))
        val missing = import(FakeRadio(why = "no Wi-Fi Aware"))
        assertNull(missing.overAware(target, key, emptyList()))
        assertNull(withTimeoutOrNull(300) { line.nextFor(SVC_ATC) })
        val refusing = FakeRadio()
        val refused = import(refusing)
        val tried = async { refused.overAware(target, key, emptyList()) }
        line.pinThenPublish(session, status = 4)
        assertNull(withTimeout(5_000) { tried.await() })
        assertEquals(MT_DESTROY_WIFI_AWARE, withTimeout(5_000) { line.nextFor(SVC_ATC) }.type)
        assertFalse(refused.onWifi)
        assertEquals(1, refusing.closed)
    }

    @Test fun `a Live over Aware ends with a stop, and one it could not have goes to Wi-Fi Direct`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val wifi = PretendSession(line)
        val notes = LiveNotes()
        fun live(radio: AwareRadio) = LiveWifiSession(
            app, glasses, DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO),
            { _, _ -> wifi }, LinkMeter(), LastFrequency(OwnDisk().stores),
            device = LiveDevice(glasses), appStart = LiveAppStart(SnApp(), notes), notes = notes, scopes = testScopes(), ioDispatcher = Dispatchers.IO,
            aware = on(glasses, radio),
        )
        val target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:FF"), "S1")
        assertFalse(live(FakeRadio(why = "no Wi-Fi Aware")).bringUpAware(target, key, 2, report = null))
        assertNull(withTimeoutOrNull(300) { line.nextFor(SVC_ATC) })

        val radio = FakeRadio(path = path)
        val overAware = live(radio)
        val up = async { overAware.bringUpAware(target, key, 2, report = null) }
        line.pinThenPublish(session)
        wifi.say(LinkStateChanged(LinkState.READY))
        assertTrue(withTimeout(5_000) { up.await() })
        assertTrue("a restart keeps it", overAware.matches(LiveWifi.DIRECT, 2, ""))
        overAware.tearDown()
        val stop = withTimeout(5_000) { line.nextFor(SVC_ATC) }
        assertEquals(MT_DESTROY_WIFI_AWARE, stop.type)
        assertEquals(1, radio.closed)
    }
}
