package com.macedonga.visor

import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.connection.encodePeerAppInfo
import com.macedonga.visor.data.glasses.firmware.Ota
import com.macedonga.visor.data.glasses.protocol.Band
import com.macedonga.visor.data.glasses.protocol.BtPeer
import com.macedonga.visor.data.glasses.protocol.CamControl
import com.macedonga.visor.data.glasses.protocol.Dat
import com.macedonga.visor.data.glasses.protocol.EnableEncryption
import com.macedonga.visor.data.glasses.protocol.EndLinkSetup
import com.macedonga.visor.data.glasses.protocol.LinkSwitch
import com.macedonga.visor.data.glasses.protocol.LinkUuid
import com.macedonga.visor.data.glasses.protocol.NotifyLease
import com.macedonga.visor.data.glasses.protocol.RequestEncryption
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.glasses.protocol.toBytes
import com.macedonga.visor.data.glasses.protocol.uuidText
import com.macedonga.visor.domain.util.ProtocolFormatException
import com.macedonga.visor.domain.util.Wire
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** What data/glasses/protocol writes, against recorded.txt, and that its readers take it back. */
class ProtocolBytesTest {
    private val identity = "08011206112233445566".hexToByteArray()
    private val hint = "30010203a1a2a3a4a5a6a7a8".hexToByteArray()
    private val uuid = UUID.fromString("00112233-4455-4677-8899-aabbccddeeff")
    private fun run(n: Int, from: Int = 0) = ByteArray(n) { (from + it).toByte() }
    private fun le(n: Int, put: ByteBuffer.() -> Unit) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply(put).array()

    // --- Messages ---

    @Test
    fun `uuid bytes are most significant first, and read back`() {
        assertEquals("00112233445546778899aabbccddeeff", uuid.toBytes().toHexString())
        assertEquals("ffeeddccbbaa49988877665544332211", UUID.fromString("ffeeddcc-bbaa-4998-8877-665544332211").toBytes().toHexString())
        assertEquals("$uuid", uuidText(uuid.toBytes()))
        assertEquals("another length reads as hex", "0001", uuidText(run(2)))
        assertEquals("", uuidText(ByteArray(0)))
    }

    @Test
    fun `the handshake messages`() {
        val least = RequestEncryption(run(64), run(16, 64), supportedParameters = 31)
        val full = RequestEncryption(run(64), run(16, 64), ellipticCurve = 1, supportedParameters = 300, keyHint = listOf(hint, run(8)), quirks = 1, airshieldVersion = 17)
        pin("RequestEncryption least", least.encode())
        pin("RequestEncryption full", full.encode())
        val back = RequestEncryption.decode(full.encode())
        assertEquals(listOf(1, 300, 1, 17, true), listOf(back.ellipticCurve, back.supportedParameters, back.quirks, back.airshieldVersion, back.hasSupportedParameters))
        assertEquals(listOf(hint.toHexString(), run(8).toHexString()), back.keyHint.map { it.toHexString() })
        assertArrayEquals(full.encode(), back.encode())

        val enable = EnableEncryption(run(64), run(32), run(16), parameters = 31)
        val all = EnableEncryption(run(64), run(32), run(16), 0xFFFFFFFFL, 300, quirks = 1, phasedLinkSetupSupported = 2, supportedLinkSetupServices = Long.MIN_VALUE, linkSwitchVersionSupported = 3)
        pin("EnableEncryption least", enable.encode())
        pin("EnableEncryption full", all.encode())
        assertArrayEquals(enable.encode(), EnableEncryption.decode(enable.encode()).encode())
        assertArrayEquals(all.encode(), EnableEncryption.decode(all.encode()).encode())
        // An int with the high bit set goes out sign extended in fieldVarintNonZero.
        pin("EnableEncryption negative quirks", EnableEncryption(run(1), run(1), run(1), 0, 0, quirks = -1).encode())
    }

    @Test
    fun `the end of link setup, and only with v4 uuids`() {
        val stream = uuid.toBytes(); val link = run(16).also { it[6] = 0x4f; it[8] = 0xbf.toByte() }
        pin("EndLinkSetup ready", EndLinkSetup.encode(EndLinkSetup.READY, stream, link))
        pin("EndLinkSetup main", EndLinkSetup.encode(EndLinkSetup.MAIN, stream, link))
        assertArrayEquals(link, EndLinkSetup.linkUuid(EndLinkSetup.encode(1, stream, link)))
        assertNull(EndLinkSetup.linkUuid(Wire.message { bytes(3, run(15)) }))
        for (bad in listOf(stream.copyOf().also { it[6] = 0x50 }, stream.copyOf().also { it[8] = 0x40 }, run(15), ByteArray(0))) {
            assertThrows(IllegalArgumentException::class.java) { EndLinkSetup.encode(1, bad, link) }
            assertThrows(IllegalArgumentException::class.java) { EndLinkSetup.encode(1, stream, bad) }
        }
        repeat(20) { assertTrue(isUuidBytes(LinkUuid.random())) }
        pin("LinkSwitch", LinkSwitch.encode(stream))
        assertArrayEquals(stream, LinkSwitch.target(LinkSwitch.encode(stream)))
    }

    // --- Band, CamControl, BtPeer ---

    @Test
    fun `the band's requests`() {
        pin("Band battery", Band.batteryRequest(1))
        pin("Band device info", Band.deviceInfoRequest(128))
        for (protocol in listOf(null, 1, 2)) for (on in listOf(true, false)) {
            pin("Band gestures on=$on protocol=$protocol", Band.gestureStreams(5, on, protocol))
            pin("Band streams gestures=$on motion=${!on} protocol=$protocol", Band.streams(5, on, !on, protocol))
            assertArrayEquals(Band.gestureStreams(5, on, protocol), Band.streams(5, on, null, protocol))
        }
        pin("Band gesture ack", Band.gestureAck(7, 300))
        pin("Band vibrate", Band.vibrate(8, 250, 255))
        pin("Band ota info", Band.otaDeviceInfo(9))
        pin("Band config read", Band.configRequest(10))
        pin("Band config left", Band.configRequest(10, true))
        pin("Band config right", Band.configRequest(10, false))
    }

    @Test
    fun `the band's answers`() {
        val battery = Pb.bytes(1, Pb.int(1, 81) + Pb.int(2, 1))
        val full = Band.response(Pb.int(1, 300) + Pb.int(2, 4) + Pb.bytes(3, battery) + Pb.bytes(4, Pb.int(15, 2)) + Pb.bytes(6, Pb.int(10, 1)) + Pb.bytes(18, Pb.int(1, 5)))
        assertEquals(listOf(300, 4, 81, true, true, 2, 5), listOf(full.seq, full.code, full.battery?.percent, full.battery?.charging, full.leftHanded, full.protocol, full.haptics))
        val bare = Band.response(Pb.int(1, 1))
        assertEquals(listOf(null, null, null, null), listOf(bare.battery, bare.leftHanded, bare.protocol, bare.haptics))
        assertEquals(81, Band.streamBattery(Pb.bytes(2, battery))?.percent)
        assertNull(Band.streamBattery(Pb.bytes(3, battery)))
        Band.gesture(62, Pb.int(1, 9) + Pb.int(3, 1) + Pb.int(4, 2) + Pb.int(5, 3)).run { assertEquals(listOf(62, 9, 1, 2, 3), listOf(type, seq, finger, action, derived)) }
        val ota = Band.otaInfo(Pb.int(1, 9) + Pb.bytes(8, Pb.bytes(2, Pb.int(3, 1) + Pb.int(4, 2) + Pb.bytes(5, Pb.int(2, 70)) + Pb.bytes(5, Pb.int(1, 1) + Pb.int(2, 71)) + Pb.bytes(5, Pb.int(1, 2) + Pb.int(2, 72)) + Pb.int(6, 4) + Pb.int(7, 6))))!!
        assertEquals(listOf<Any>(70L, 71L, 72L, 4L, 1, 2, 6), listOf(ota.firmware, ota.latest, ota.ml, ota.kek, ota.device, ota.state, ota.unavailable))
        assertNull(Band.otaInfo(Pb.int(1, 9)))
        fun motion(type: Int, channels: ByteArray) = Band.motion(type, Pb.int(1, 3) + Pb.int(2, 4) + Pb.bytes(3, channels))
        val shorts = le(6) { putShort(1000); putShort(-1000); putShort(0) }
        assertArrayEquals(floatArrayOf(1.2217305f, -1.2217305f, 0f), motion(Band.IMU_GYRO, shorts).values, 1e-6f)
        assertArrayEquals(floatArrayOf(2.3928226f, -2.3928226f, 0f), motion(Band.IMU_ACCEL, shorts).values, 1e-6f)
        assertArrayEquals(floatArrayOf(1000f, -1000f, 0f), motion(Band.IMU_MAG, shorts).values, 0f)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, -4f), motion(Band.IMU_QUAT, le(16) { putFloat(1f); putFloat(2f); putFloat(3f); putFloat(-4f) }).values, 0f)
    }

    @Test
    fun `a band rule for the Display's awareness manager`() {
        pin("CamControl default", CamControl.bandRule(hint))
        pin("CamControl off body, relay, ar", CamControl.bandRule(hint, CamControl.SCOPE_RELAY, onBody = false, glassesFamily = CamControl.FAMILY_AR_GLASSES))
        assertArrayEquals(hint, NotifyLease.decode(Pb.bytes(1, hint) + Pb.int(2, 1)).also { assertTrue(it.relay) }.keyHint)
    }

    @Test
    fun `the band and Display's pairing messages`() {
        assertEquals(0, BtPeer.getPairingInfo().size)
        pin("BtPeer enable pairing, forced", BtPeer.enablePairingMode(identity, true, identity))
        pin("BtPeer enable pairing, no addresses", BtPeer.enablePairingMode(ByteArray(0), false, ByteArray(0)))
        pin("BtPeer pair", BtPeer.pair(identity, identity.reversedArray(), hint))
        pin("BtPeer connect", BtPeer.connect(identity, hint))
        pin("BtPeer disconnect", BtPeer.disconnect(identity, hint))
        pin("BtPeer preferred link", BtPeer.setPreferredLink(BtPeer.LINK_DIRECT, identity, hint))
        pin("BtPeer topology full", BtPeer.topologyEvent(identity, hint, uuid, BtPeer.TOPOLOGY_START, BtPeer.TOPOLOGY_CONNECT))
        pin("BtPeer topology no address", BtPeer.topologyEvent(ByteArray(0), hint, uuid, BtPeer.TOPOLOGY_END, BtPeer.TOPOLOGY_PAIR_AND_CONNECT))
        pin("BtPeer topology no hint", BtPeer.topologyEvent(identity, ByteArray(0), uuid, BtPeer.TOPOLOGY_END, BtPeer.TOPOLOGY_PAIR_AND_CONNECT))
    }

    @Test
    fun `pairing answers, their enums packed or not`() {
        val info = BtPeer.pairingInfo(
            Pb.bytes(1, identity) + Pb.int(2, 1) + Pb.bytes(2, byteArrayOf(2, 0x96.toByte(), 1)) + Pb.bytes(3, Pb.bytes(1, identity) + Pb.int(2, 1)) +
                Pb.bytes(4, byteArrayOf(3)) + Pb.bytes(5, Pb.int(1, 2) + Pb.bytes(2, identity)) + Pb.bytes(7, hint),
        )
        assertEquals(listOf(1, 2, 150), info.methods)
        assertEquals(listOf(3), info.capabilities)
        assertTrue(info.peers.single().connected); assertEquals(2, info.links.single().link)
        assertArrayEquals(hint, info.rpa)
        assertTrue("the type does not count", info.lists(Pb.int(1, 0) + Pb.bytes(2, "112233445566".hexToByteArray())))
        assertFalse(info.lists(ByteArray(0)))
        assertEquals("112233445566", BtPeer.address(identity).toHexString())
        assertEquals(3, BtPeer.connectionEvent(Pb.int(1, 3) + Pb.bytes(2, identity)).event)
        assertArrayEquals(identity, BtPeer.pairingEvent(Pb.int(1, 0) + Pb.bytes(2, identity)).identity)
        assertArrayEquals(hint, BtPeer.pairingModeReady(Pb.bytes(1, identity) + Pb.bytes(2, hint)).advertising)
    }

    // --- Dat ---

    @Test
    fun `the toolkit's requests`() {
        pin("Dat session start, dam", Dat.sessionStart("app", "session", "Name \u00e9", "1.0.1"))
        pin("Dat session start, no dam", Dat.sessionStart("app", "session", "", "1.0.1", usesDam = false))
        pin("Dat session stop", Dat.sessionStop("session"))
        pin("Dat capability query", Dat.requests("id", Dat.DISPLAY, Dat.capabilityQuery(), null, 1_700_000_000_123).single())
        pin("Dat no body", Dat.requests("id", Dat.DISPLAY, null, null, 0).single())
        pin("Dat add capability", Dat.addCapability(Dat.SPEECH))
        pin("Dat remove capability", Dat.removeCapability(Dat.IMU))
        pin("Dat display content", Dat.displayContent(run(5)))
        pin("Dat display clear", Dat.displayClear())
        pin("Dat video view", Dat.videoView("https://example.com/v.mp4"))
        pin("Dat video stop", Dat.videoStop())
        pin("Dat input start, back is the app's", Dat.inputStart(listOf(Dat.NAV_TOUCHPAD, Dat.NAV_BAND, 300), true))
        pin("Dat input start, none", Dat.inputStart(emptyList(), false))
        pin("Dat speech start", Dat.speechStart())
        pin("Dat speech stop", Dat.speechStop())
        for (hz in listOf(5, 60)) pin("Dat motion start $hz", Dat.motionStart(hz))
        assertThrows(IllegalArgumentException::class.java) { Dat.motionStart(7) }
        pin("Dat motion stop", Dat.motionStop())
    }

    @Test
    fun `a payload over 15000 bytes goes in pieces, the request with the last`() {
        pin("Dat payload", Dat.requests("id", Dat.DISPLAY, null, run(5), 1).single())
        pin("Dat empty payload", Dat.requests("id", Dat.DISPLAY, null, ByteArray(0), 1).single())
        val payload = ByteArray(30_001) { (it * 7).toByte() }
        assertEquals(1, Dat.requests("id", 1, null, payload.copyOf(15_000), 1).size)
        val (a, b, last) = Dat.requests("id", Dat.DISPLAY, null, payload, 1).also { assertEquals(3, it.size) }
        fun Map<Int, List<Any>>.raw(n: Int) = getValue(n).single() as ByteArray
        fun fragment(m: ByteArray) = Pb.read(m).also { assertEquals(setOf(3), it.keys) }.raw(3).let { Pb.read(it).raw(1) }
        assertArrayEquals(payload, fragment(a) + fragment(b) + Pb.read(Pb.read(last).raw(2)).raw(4))
        assertEquals(listOf(15_000, 15_000), listOf(fragment(a).size, fragment(b).size))
        pin("Dat last piece", last)
    }

    @Test
    fun `the toolkit's answers`() {
        val started = Dat.sessionStarted(Pb.int(1, 1) + Pb.text(2, "s") + Pb.text(3, "v") + Pb.int(4, 9) + Pb.int(5, 4) + Pb.int(6, 2))
        assertEquals(listOf<Any>(1, "s", "v", 4, 2), listOf(started.status, started.sessionId, started.dwaVersion, started.dwaLaunch, started.compatibility))
        val full = Dat.response(Pb.text(2, "r") + Pb.int(3, 1) + Pb.int(5, 2) + Pb.bytes(6, Pb.int(1, 5) + Pb.text(2, "no")) + Pb.bytes(7, Pb.int(1, 1)) + Pb.bytes(11, Pb.text(1, "why")) + Pb.bytes(12, run(2)))
        assertEquals(listOf<Any?>("r", 1, 2, "5: no", true, "why", "0001"), listOf(full.requestId, full.capability, full.status, full.error, full.active, full.denied, full.payload?.toHexString()))
        val bare = Dat.response(Pb.int(5, 1))
        assertEquals(listOf(null, null, null, null), listOf(bare.error, bare.active, bare.denied, bare.payload))
        val event = Dat.event(Pb.int(2, 5) + Pb.bytes(5, Pb.text(1, "hot")) + Pb.bytes(6, run(1)) + Pb.bytes(7, ByteArray(0)))
        assertEquals(listOf<Any?>(5, "hot", 1, true), listOf(event.capability, event.shutdown, event.payload?.size, event.heartbeat))
        assertEquals(1 to 2, Dat.videoEvent(Pb.bytes(2, Pb.int(1, 1) + Pb.int(2, 2)))); assertNull(Dat.videoEvent(ByteArray(0)))
        assertEquals("b1", Dat.displayClick(Pb.bytes(1, Pb.bytes(1, Pb.text(1, "b1"))))); assertNull(Dat.displayClick(Pb.bytes(1, Pb.bytes(2, ByteArray(0)))))
        assertTrue(Dat.displayBack(Pb.bytes(1, Pb.bytes(2, ByteArray(0))))); assertFalse(Dat.displayBack(Pb.bytes(1, Pb.bytes(1, ByteArray(0)))))
        assertEquals("it", Dat.speechLocale(Pb.bytes(1, Pb.int(1, 1) + Pb.text(2, "it")))); assertNull(Dat.speechLocale(null))
    }

    private fun float(field: Int, v: Float) = byteArrayOf((field * 8 + 5).toByte()) + le(4) { putFloat(v) }

    @Test
    fun `motion samples, every sensor there or not`() {
        fun vector(a: Float) = float(1, a) + float(2, a + 1) + float(3, a + 2)
        val full = Pb.int(1, 77) + Pb.bytes(2, vector(1f)) + Pb.bytes(3, vector(4f)) + Pb.bytes(4, vector(7f)) + Pb.bytes(5, vector(.1f) + float(4, .5f)) + Pb.int(6, 2)
        val (a, b) = Dat.motionSamples(Pb.bytes(1, Pb.bytes(1, full) + Pb.bytes(1, Pb.int(1, 78) + Pb.bytes(2, ByteArray(0)))))
        assertEquals(listOf(1f, 2f, 3f), a.accelerometer!!.run { listOf(x, y, z) })
        assertEquals(listOf(4f, 5f, 6f), a.gyroscope!!.run { listOf(x, y, z) })
        assertEquals(listOf(7f, 8f, 9f), a.magnetometer!!.run { listOf(x, y, z) })
        assertEquals(listOf(.1f, 1.1f, 2.1f, .5f), a.orientation!!.run { listOf(x, y, z, w) })
        assertTrue(a.band); assertEquals(77, a.timeNs)
        assertEquals("an empty vector is there, at 0", listOf(0f, 0f, 0f), b.accelerometer!!.run { listOf(x, y, z) })
        assertNull(b.gyroscope); assertNull(b.magnetometer); assertNull(b.orientation); assertFalse(b.band)
        assertEquals(0, Dat.motionSamples(ByteArray(0)).size)
    }

    @Test
    fun `input and speech events`() {
        val drag = Pb.int(1, 5) + Pb.int(2, 9) + Pb.bytes(8, Pb.int(1, 2) + float(2, 1f) + float(3, 2f) + float(4, 3f) + float(5, 4f))
        val (nav, moved) = Dat.navigation(Pb.bytes(1, Pb.bytes(1, Pb.int(1, 1) + Pb.bytes(3, Pb.int(1, 4))) + Pb.bytes(1, drag)))
        assertEquals(listOf(Dat.NAV, 4, 0), listOf(nav.kind, nav.direction, nav.dragAction))
        assertEquals(listOf<Any>(Dat.DRAG, 0, 2, 1f, 2f, 3f, 4f), moved.run { listOf(kind, direction, dragAction, x, y, dx, dy) })
        fun speech(e: ByteArray) = Dat.speech(Pb.bytes(1, e))!!
        speech(Pb.bytes(1, Pb.text(1, "hi") + Pb.int(2, 1) + float(3, .5f))).run { assertEquals(listOf<Any?>("hi", true, .5f, null, false), listOf(text, final, confidence, error, done)) }
        speech(Pb.bytes(2, Pb.int(1, 3) + Pb.text(2, "x"))).run { assertEquals("3: x", error); assertFalse(done) }
        // -2 as a ten-byte varint, the old end of an utterance.
        assertTrue(speech(Pb.bytes(2, "08feffffffffffffffff01".hexToByteArray())).done)
        assertTrue(speech(Pb.bytes(3, ByteArray(0))).done)
    }

    // --- SnApp, Ota, the phone's build info ---

    @Test
    fun `app manager messages`() {
        pin("SnApp data true", SnApp.data("k", true)); pin("SnApp data false", SnApp.data("k", false))
        pin("SnApp data int", SnApp.data("k", 300)); pin("SnApp data double", SnApp.data("k", -0.5)); pin("SnApp data text", SnApp.data("k", "v"))
        // Ten bytes of two's complement, as protobuf writes a negative int.
        assertEquals("0a016b18ffffffffffffffffff01", SnApp.data("k", -1).toHexString())
        pin("SnApp app bare", SnApp.app(14))
        pin("SnApp app full", SnApp.app(14, listOf(SnApp.data("a", true), SnApp.data("b", "c")), policy = Wire.message { varint(1, 5) }))
        pin("SnApp intent bare", SnApp.intent("act"))
        pin("SnApp intent full", SnApp.intent("act", listOf(SnApp.data("a", 1), SnApp.data("b", "c"))))
        pin("Ota start", Ota.start("full", "attempt", 700, false))
        pin("Ota start, transfers itself", Ota.start("full", "attempt", 700, true))
        pin("app info full", encodePeerAppInfo("1.0", "16", "Google", "id", "Pixel"))
        pin("app info bare", encodePeerAppInfo("", "", "", "", ""))
        pin("app info gaps", encodePeerAppInfo("1.0", "", "Google", "", "Pixel"))
    }

    // --- Thrift ---

    @Test
    fun `thrift compact structs`() {
        // Worked out from the compact protocol spec: short headers are delta << 4 | type, ints zigzag varints.
        assertEquals("11" + "12" + "150e" + "1601" + "180161" + "00", ThriftWriter().bool(1, true).bool(2, false).i32(3, 7).i64(4, -1).str(5, "a").done().toHexString())
        // A step of more than 15, or back, writes the field number out, zigzag.
        assertEquals("05" + "20" + "02" + "05" + "02" + "04" + "00", ThriftWriter().i32(16, 1).i32(1, 2).done().toHexString())
        assertEquals("f5" + "ffffffff0f" + "00", ThriftWriter().i32(15, Int.MIN_VALUE).done().toHexString())
        assertEquals("16" + "ff".repeat(9) + "01" + "00", ThriftWriter().i64(1, Long.MIN_VALUE).done().toHexString())
        pin("Thrift nested", ThriftWriter().str(1, "\u00e9").struct(3, ThriftWriter().i32(1, 1).done()).str(4, run(130)).bool(300, true).done())
        pin("Thrift list of 2", ThriftWriter().listOfBinaries(1, listOf(run(1), ByteArray(0))).done())
        pin("Thrift list of 14", ThriftWriter().listOfBinaries(1, List(14) { run(1, it) }).done())
        pin("Thrift list of 15", ThriftWriter().listOfBinaries(1, List(15) { run(1, it) }).done())
        pin("Thrift empty", ThriftWriter().done())
    }

    @Test
    fun `thrift reads back what it wrote`() {
        val inner = ThriftWriter().i32(1, -5).str(2, "x").done()
        val raw = ThriftWriter().bool(1, true).i64(2, Long.MIN_VALUE).str(3, "t").struct(20, inner).listOfBinaries(21, List(15) { "$it".toByteArray() }).str(40, byteArrayOf(-1)).done()
        val f = Thrift.loads(raw)
        assertEquals(listOf(1, 2, 3, 20, 21, 40), f.keys.toList())
        assertEquals(listOf(true, Long.MIN_VALUE, "t", mapOf(1 to -5L, 2 to "x"), List(15) { "$it" }), f.values.take(5))
        assertArrayEquals("bytes that are not text stay bytes", byteArrayOf(-1), f[40] as ByteArray)
        assertArrayEquals(inner, Thrift.rawStruct(raw, 20))
        assertNull(Thrift.rawStruct(raw, 3)); assertNull(Thrift.rawStruct(raw, 99))
        assertThrows(ProtocolFormatException::class.java) { Thrift.loads("15".hexToByteArray()) }
    }

    @Test
    fun `thrift reads the types only the glasses write`() {
        // 1 i8, 2 i16, 3 double, 4 float (big endian), 5 set of bools, 6 map, 7 an empty map.
        val f = Thrift.loads(("13ff" + "1403" + "17000000000000f83f" + "1d3fc00000" + "1a210102" + "1b02850161" + "02" + "0162" + "04" + "1b00" + "00").hexToByteArray())
        assertEquals(255, f[1]); assertEquals(-2L, f[2]); assertEquals(1.5, f[3]); assertEquals(1.5, f[4]); assertEquals(listOf(true, false), f[5])
        assertEquals(mapOf("a" to 1L, "b" to 2L), f[6]); assertEquals(emptyMap<Any, Any>(), f[7])
    }

    @Test
    fun `thrift strings replaced and bools flipped in place`() {
        val raw = ThriftWriter().str(1, "old").struct(2, ThriftWriter().str(1, "old").bool(2, true).done()).listOfBinaries(3, listOf("old".toByteArray(), "keep".toByteArray())).bool(4, true).done()
        val long = run(130, 0x20)
        val swapped = ThriftWriter().str(1, long).struct(2, ThriftWriter().str(1, long).bool(2, true).done()).listOfBinaries(3, listOf(long, "keep".toByteArray())).bool(4, true).done()
        assertArrayEquals(swapped, Thrift.replaceStrings(raw, mapOf("old" to long)))
        assertArrayEquals(raw, Thrift.replaceStrings(raw, mapOf("gone" to long)))
        val off = Thrift.setBool(raw, 4, false)
        assertEquals(false, Thrift.loads(off)[4]); assertEquals(raw.size, off.size)
        assertArrayEquals(raw, Thrift.setBool(off, 4, true))
        assertArrayEquals("only top-level bools", raw, Thrift.setBool(raw, 1, false))
    }
}
