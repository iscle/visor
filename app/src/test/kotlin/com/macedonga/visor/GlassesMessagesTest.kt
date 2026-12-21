package com.macedonga.visor

import com.macedonga.visor.data.glasses.connection.GlassesInput
import com.macedonga.visor.data.glasses.connection.Nexus
import com.macedonga.visor.data.glasses.connection.decodeDeviceStatePush
import com.macedonga.visor.data.glasses.connection.decodeInputs
import com.macedonga.visor.data.glasses.connection.decodePeerDeviceInfo
import com.macedonga.visor.data.glasses.connection.parseSoftApInfo
import com.macedonga.visor.data.glasses.settings.toSyncReply
import com.macedonga.visor.domain.model.glasses.BandOrientation
import com.macedonga.visor.domain.model.glasses.CameraState
import com.macedonga.visor.domain.model.glasses.CaseBattery
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.GlassesBattery
import com.macedonga.visor.domain.model.glasses.Hinge
import com.macedonga.visor.domain.model.glasses.Led
import com.macedonga.visor.domain.model.glasses.Mount
import com.macedonga.visor.domain.model.glasses.Storage
import com.macedonga.visor.domain.model.glasses.Thermal
import com.macedonga.visor.domain.model.glasses.Volume
import org.junit.Assert.*
import org.junit.Test

/** What the glasses say of themselves, from the bytes they send. */
class GlassesMessagesTest {
    private fun ints(vararg fields: Pair<Int, Long>) = fields.fold(ByteArray(0)) { out, (n, v) -> out + Pb.int(n, v) }

    private val full = Pb.bytes(1, ints(1 to 1, 2 to 2, 3 to 81, 4 to 31_500, 5 to 4_200)) +
        Pb.bytes(2, ints(1 to 2, 2 to 1, 3 to 3) + Pb.text(4, "C1") + Pb.text(5, "1.2") + ints(6 to 1, 8 to 1, 9 to 253, 10 to 1)) +
        ints(3 to 2, 4 to 1, 5 to 2, 6 to 2) + Pb.bytes(8, ints(1 to 1, 3 to 1)) + ints(9 to 1) + Pb.bytes(10, ints(2 to 1)) +
        Pb.bytes(13, ints(1 to 3, 2 to 41, 3 to 1, 4 to 7)) + ints(17 to 1) + Pb.bytes(21, ints(1 to 100, 2 to 32_000)) +
        Pb.bytes(23, ints(1 to 64, 2 to 1)) + Pb.bytes(25, ints(1 to 5, 2 to 1, 3 to 33)) + ints(29 to 3) +
        Pb.bytes(30, ints(1 to 2)) + Pb.bytes(31, ints(1 to 3)) + Pb.bytes(34, ints(1 to 99)) + ints(45 to 1)

    private val state = DeviceState(
        battery = GlassesBattery(81, true, "CHARGING_FULL", "NORMAL", 4.2, 31.5),
        caseBattery = CaseBattery(true, true, 3, 4, null, true, "WARNING", "C1", "1.2", "COCOS", incompatibleCharger = true, liquidDetected = true),
        camera = CameraState.Other("VIDEO_STARTED"), hinge = Hinge.Closed, led = Led(true, false, true, false), mount = Mount.Don,
        deepSleepPending = false, inDeepSleep = true, thermal = Thermal("MODERATE", 41, true, "UNKNOWN_7"), streamingActive = true,
        storage = Storage(100, 32_000), volume = Volume(5, 33, "MEDIA"), assistantAttention = "LISTENING",
        bandBattery = 64, bandCharging = true, bandFit = "TIGHT", bandOrientation = BandOrientation.Other("UNKNOWN_99"),
    )

    @Test
    fun `the device state, plain, and wrapped as the Display sends it`() {
        val camera = full.decodeDeviceStatePush(display = false, base = null).camera
        val expected = state.copy(camera = camera, hinge = Hinge.Closed)
        assertEquals(CameraState.CaptureVideoStarted, camera)
        assertEquals(expected, full.decodeDeviceStatePush(display = false, base = null))
        assertEquals(expected, (Pb.bytes(1, full) + Pb.int(2, 1)).decodeDeviceStatePush(display = true, base = null))
        assertEquals(expected, (Pb.bytes(1, full) + Pb.bytes(2, Pb.int(1, 1))).decodeDeviceStatePush(display = true, base = null))
        assertEquals("only the lock: nothing changes", expected, Pb.int(2, 1).decodeDeviceStatePush(display = true, base = expected))
        assertEquals("a push of one field keeps the rest", expected.copy(mount = Mount.Doff), Pb.int(9, 2).decodeDeviceStatePush(display = false, base = expected))
        assertEquals("a field set to 0 counts", Mount.None, Pb.int(9, 0).decodeDeviceStatePush(display = false, base = expected).mount)
        assertEquals("an empty battery is there, at 0", GlassesBattery(0, false, "NO_DATA", "UNKNOWN", 0.0, 0.0), (Pb.bytes(1, ByteArray(0))).decodeDeviceStatePush(display = false, base = null).battery)
        val cold = (Pb.bytes(1, ints(4 to -2_500)) + Pb.bytes(2, ints(3 to -1, 7 to 100))).decodeDeviceStatePush(display = false, base = null)
        assertEquals(-2.5, cold.battery!!.temperatureC, 0.0); assertEquals(false to -1, cold.caseBattery!!.run { known to level })
        assertEquals(40, (Pb.bytes(2, ints(3 to 40, 7 to 100) + Pb.text(5, "0.0.0"))).decodeDeviceStatePush(display = false, base = null).caseBattery!!.percent)
    }

    @Test
    fun `touches and presses`() {
        val all = listOf(GlassesInput("captouch", "DOUBLE_TAP"), GlassesInput("capture_button", "SHORT_PRESS_DOWN"), GlassesInput("action_button", "LONG_PRESS_UP"))
        assertEquals(all, full.decodeInputs(2008, display = false)); assertEquals(all, Pb.bytes(1, full).decodeInputs(2008, display = true))
        assertEquals("the snapshot repeats old ones", 0, full.decodeInputs(2005, display = false).size)
        assertEquals(0, (ints(4 to 0, 5 to 77)).decodeInputs(2008, display = false).size)
    }

    @Test
    fun `the glasses' build info`() {
        val uuid = "00112233-4455-4677-8899-aabbccddeeff"
        val info = (Pb.text(1, "Meta/x") + Pb.text(2, "S1") + Pb.int(3, 1) + Pb.text(4, uuid) + Pb.text(6, "AA:BB") + Pb.text(8, "M") + Pb.text(9, "129.0")).decodePeerDeviceInfo()
        assertEquals(listOf("Meta/x", "S1", uuid, "AA:BB", "M", "129.0"), info.run { listOf(build, serial, deviceUuid, classicAddress, codeName, wearablesRelease) })
        assertEquals("not a uuid", "", Pb.text(4, "x").decodePeerDeviceInfo().deviceUuid)
    }

    @Test
    fun `the glasses' own network, with what they leave out`() {
        val said = (Pb.int(1, 1) + Pb.bytes(2, Pb.text(3, "10.0.0.1/24")) + Pb.bytes(3, Pb.text(1, "N") + Pb.text(2, "p")) + Pb.int(4, 99)).parseSoftApInfo("ask", "asked")
        assertEquals(listOf<Any?>(1, "10.0.0.1", 99, "N", "p", true), said.run { listOf(status, address, port, ssid, password, ok) })
        assertEquals(listOf<Any?>(3, null, 20203, "ask", "asked", false), Pb.int(1, 3).parseSoftApInfo("ask", "asked").run { listOf(status, address, port, ssid, password, ok) })
    }

    @Test
    fun `whether calls are connected`() {
        assertEquals(Nexus.DISCONNECTED, Nexus.telephony(Nexus.Message(Nexus.CONNECTION_STATUS_TELEPHONY, Pb.int(1, 3))))
        assertNull(Nexus.telephony(Nexus.Message(Nexus.CONNECTION_STATUS_TELEPHONY, byteArrayOf(8))))
        assertNull(Nexus.telephony(Nexus.Message(1, Pb.int(1, 3)))); assertNull(Nexus.telephony(Nexus.Status(0)))
    }

    @Test
    fun `an object of the settings store keeps what nobody knows`() {
        val raw = Pb.bytes(6, Pb.text(1, "u") + Pb.text(2, "kv") + Pb.bytes(3, byteArrayOf(-1, 65)) + Pb.int(8, 1)) + Pb.int(9, 1) + Pb.text(99, "x")
        val sync = Pb.bytes(16, Pb.text(12, "kv") + Pb.bytes(11, Pb.text(1, "w") + Pb.int(2, 7)) + Pb.bytes(13, raw) + Pb.bytes(13, Pb.bytes(6, ByteArray(0)))) + Pb.int(17, 1) + Pb.text(20, "inner")
        val reply = (Pb.int(1, 1) + Pb.bytes(2, sync)).toSyncReply()
        val o = reply.objects.single()
        assertArrayEquals(raw, o.raw); assertArrayEquals(byteArrayOf(-1, 65), o.bytes)
        assertEquals(listOf<Any>("u", "kv", "\uFFFDA", true), listOf(o.uri, o.type, o.data, o.deleted))
        assertEquals(listOf<Any>("inner", 1L, mapOf("kv" to mapOf("w" to 7L))), listOf(reply.namespace, reply.round, reply.versions))
    }
}
