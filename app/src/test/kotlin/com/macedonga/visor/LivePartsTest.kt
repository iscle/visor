package com.macedonga.visor

import android.app.Application
import android.net.wifi.WifiManager
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.live.DefaultLiveFrameRepository
import com.macedonga.visor.data.live.GlassesApp
import com.macedonga.visor.data.live.LiveAppStart
import com.macedonga.visor.data.live.LiveControl
import com.macedonga.visor.data.live.LiveDevice
import com.macedonga.visor.data.live.LiveNotes
import com.macedonga.visor.data.live.LiveWifiReport
import com.macedonga.visor.data.live.LiveWifiSession
import com.macedonga.visor.data.live.StreamProto
import com.macedonga.visor.data.proto.meta.media.stream.proto.SystemHealthEvent
import com.macedonga.visor.data.proto.meta.media.stream.proto.configureAudioStreamResponse
import com.macedonga.visor.data.proto.meta.media.stream.proto.controlStreamStopped
import com.macedonga.visor.data.proto.meta.media.stream.proto.error
import com.macedonga.visor.data.proto.meta.media.stream.proto.supportedConfiguration
import com.macedonga.visor.data.proto.meta.media.stream.proto.systemHealthEvent
import com.macedonga.visor.data.proto.oculus.snappmanager.companionDeviceStartAppResponse
import com.macedonga.visor.domain.model.media.LADDER
import com.macedonga.visor.domain.model.media.LivePhase
import com.macedonga.visor.domain.model.media.LiveProblem
import com.macedonga.visor.domain.model.media.LiveWifi
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Live's parts on their own: the control channel, the app start, the Wi-Fi session with none up, and the device state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class LivePartsTest {
    private val app by lazy { ApplicationProvider.getApplicationContext<Application>() }

    private class Parts(val notes: LiveNotes, val device: LiveDevice, val appStart: LiveAppStart, val wifi: LiveWifiSession, val control: LiveControl, val heard: MutableList<String>)

    private fun CoroutineScope.parts(glasses: DefaultGlassesRepository): Parts {
        val notes = LiveNotes()
        val heard = mutableListOf<String>()
        launch(start = CoroutineStart.UNDISPATCHED) { notes.notes.collect { synchronized(heard) { heard += it } } }
        val device = LiveDevice(glasses)
        val appStart = LiveAppStart(SnApp(), notes)
        val store = DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO)
        val wifi = LiveWifiSession(
            app, glasses, store, { _, _ -> throw IllegalStateException("no Wi-Fi in this test") }, LinkMeter(), LastFrequency(OwnDisk().stores),
            device = device, appStart = appStart, notes = notes, scopes = testScopes(), ioDispatcher = Dispatchers.IO,
        )
        return Parts(notes, device, appStart, wifi, LiveControl(wifi, device, StreamProto(), notes), heard)
    }

    private class Report : LiveWifiReport {
        val said = mutableListOf<String>()
        override fun fail(problem: LiveProblem) { said += "fail $problem" }
        override fun failUnlessRestarting(problem: LiveProblem) { said += "fail unless restarting $problem" }
        override fun phase(phase: LivePhase) { said += "phase $phase" }
    }

    // The notes' collector runs on the test's thread: let it catch up first.
    private suspend fun Parts.saw(text: String): Boolean {
        yield()
        return synchronized(heard) { heard.any { text in it } }
    }

    @Test fun `an answer finds its request by nonce, on Bluetooth while Wi-Fi is down`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val p = parts(glasses)
        assertFalse(p.wifi.up)

        val asked = async { p.control.configure(LADDER[2]) }
        val sent = line.nextFor(SVC_MEDIA_STREAMING_CONTROL)
        assertEquals(DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_REQUEST, sent.type)
        assertNotNull(p.control.lastConfig)
        assertEquals(LADDER[2].bitrate, p.control.lastConfig!!.bitrate)
        // One for no one first: it is only noted.
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_RESPONSE, configureAudioStreamResponse { nonce = 99 }.toByteArray()))
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.CONFIGURE_VIDEO_STREAM_RESPONSE, configureAudioStreamResponse { nonce = 1; error = error { code = 0 } }.toByteArray()))
        val answer = asked.await()
        assertEquals("ok", p.control.words(answer))
        assertTrue(p.saw("for nonce 99"))

        val start = async { p.control.start() }
        assertEquals(DefaultLiveFrameRepository.CONTROL_STREAM_REQUEST, line.nextFor(SVC_MEDIA_STREAMING_CONTROL).type)
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.CONTROL_STREAM_RESPONSE, configureAudioStreamResponse { nonce = 2; error = error { code = 3; reason = "busy" } }.toByteArray()))
        assertTrue(p.control.words(start.await()).endsWith("(busy)"))
        assertEquals("no answer in 5 s", p.control.words(null))
    }

    @Test fun `what the glasses tell of their own reaches its owner`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val p = parts(glasses)
        val stopped = async(start = CoroutineStart.UNDISPATCHED) { p.control.stopped.first() }
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.CONTROL_STREAM_STOPPED, controlStreamStopped { reasonValue = 5 }.toByteArray()))
        assertEquals(5L, stopped.await())

        p.device.begin()
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.SYSTEM_HEALTH_EVENT, systemHealthEvent { type = SystemHealthEvent.Type.Battery; level = 42 }.toByteArray()))
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.SYSTEM_HEALTH_EVENT, systemHealthEvent { type = SystemHealthEvent.Type.Thermal; statusValue = 2 }.toByteArray()))
        assertEquals(42, p.device.health.value.battery)
        assertEquals("SEVERE", p.device.health.value.thermal)
        // svc28 has said nothing here, so the stream's own reading of heat is the pilot's.
        assertNull(p.device.device.value)
        assertEquals("SEVERE", p.device.thermal)
        p.device.begin()
        assertNull(p.device.health.value.battery)

        assertNull(p.control.supported)
        p.control.onControl(message(1, SVC_MEDIA_STREAMING_CONTROL, DefaultLiveFrameRepository.SUPPORTED_CONFIGURATION_UPDATE_REQUEST, supportedConfiguration { videoQualityValue = 1 }.toByteArray()))
        assertEquals(1, p.control.supported)
        p.control.forgetSupported()
        assertNull(p.control.supported)
    }

    @Test fun `the app start waits for its answer, from whichever session`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val p = parts(glasses)
        // No start waiting: an answer, even a broken one, is not read.
        p.appStart.onAnswer(byteArrayOf(0x7f))
        val started = launch { p.appStart.start(GlassesApp.MMAI_LIVE, p.wifi::send) }
        val sent = line.nextFor(SVC_STATUS)
        assertEquals(SnApp.MT_START_APP, sent.type)
        p.appStart.onAnswer(companionDeviceStartAppResponse { errorCodeValue = 0 }.toByteArray())
        started.join()
        assertTrue(p.saw("App manager: "))
        assertFalse(p.saw("No answer from the app manager"))
    }

    @Test fun `with no session up, nothing is kept and Wi-Fi off fails only a Live`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val p = parts(glasses)
        assertFalse(p.wifi.matches(LiveWifi.DIRECT, 0, ""))
        assertFalse(p.wifi.matches(LiveWifi.GLASSES, 0, ""))
        // Nothing asked the glasses to host a network: their answer is dropped.
        p.wifi.onSoftApInfo(byteArrayOf(0x7f))
        assertEquals("Last bytes on the Wi-Fi link never, last message never, last keepalive answer never, last frame never", p.wifi.quietWords(1_000, 0))

        @Suppress("DEPRECATION")
        app.getSystemService(WifiManager::class.java).isWifiEnabled = false
        val report = Report()
        assertFalse(p.wifi.bringUpDirect(0, report))
        assertEquals(listOf("fail ${LiveProblem.WIFI_OFF}"), report.said)
        assertFalse(p.wifi.bringUpDirect(0, null))
        assertFalse(p.wifi.bringUpGlassesNetwork(report))
        assertEquals(listOf("fail ${LiveProblem.WIFI_OFF}", "fail ${LiveProblem.WIFI_OFF}"), report.said)
        assertTrue(p.saw("Turn on Wi-Fi first"))
        @Suppress("DEPRECATION")
        app.getSystemService(WifiManager::class.java).isWifiEnabled = true

        // Torn down with none up: Bluetooth was never paused, so nothing is said of coming back.
        p.wifi.tearDown()
        assertFalse(p.saw("Back on Bluetooth"))
        assertFalse(p.wifi.lost.value)
        assertNull(p.wifi.session.value)
    }

}
