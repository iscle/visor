package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.live.QualityPilot
import com.macedonga.visor.data.live.StreamAnswer
import com.macedonga.visor.data.live.healthThermalWords
import com.macedonga.visor.data.live.parseHealthEvent
import com.macedonga.visor.data.live.parseStreamAnswer
import com.macedonga.visor.data.live.stopReasonWords
import com.macedonga.visor.data.live.streamErrorWords
import com.macedonga.visor.data.media.Assembly
import com.macedonga.visor.data.media.GalleryIndex
import com.macedonga.visor.data.media.readSensors
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.Edit
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.LADDER
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.media.StreamStats
import com.macedonga.visor.domain.model.media.VideoCodec
import com.macedonga.visor.domain.model.media.annexBToLengthPrefixed
import com.macedonga.visor.domain.model.media.annexBUnits
import com.macedonga.visor.domain.model.media.coverScale
import com.macedonga.visor.domain.model.media.detectVideoCodec
import com.macedonga.visor.domain.model.media.hevcParameterSets
import com.macedonga.visor.domain.model.media.hvcC
import com.macedonga.visor.domain.model.media.videoSize
import com.macedonga.visor.domain.util.Wire
import com.macedonga.visor.presentation.common.copy
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.toList
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the app reads out of the glasses' media: codecs, sensor logs, the gallery's own index. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaTest {
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }

    // ---- Video ----

    /** Writes a parameter set bit by bit, as the standards lay it out. */
    private class Bits(header: ByteArray) {
        private val out = StringBuilder(header.joinToString("") { (it.toInt() and 0xFF).toString(2).padStart(8, '0') })
        fun u(n: Int, v: Int) = apply { out.append(v.toString(2).padStart(n, '0')) }
        fun ue(v: Int) = apply { (v + 1).toString(2).let { out.append("0".repeat(it.length - 1)).append(it) } }
        fun end() = u(1, 1).out.toString().chunked(8) { it.toString().padEnd(8, '0').toInt(2).toByte() }.toByteArray()
    }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun annexB(vararg units: ByteArray) = units.fold(ByteArray(0)) { a, u -> a + bytes(0, 0, 0, 1) + u }

    private val vps = bytes(0x40, 1, 9)
    private val pps = bytes(0x44, 1, 8)
    private val sps = Bits(bytes(0x42, 1)).u(4, 0).u(3, 0).u(1, 1).apply { for (i in 1..12) u(8, i) }
        .ue(0).ue(1).ue(1920).ue(1088).u(1, 1).ue(0).ue(0).ue(0).ue(4).ue(0).ue(2).end()
    private fun avcSps(profile: Int) = Bits(bytes(0x67)).u(8, profile).u(16, 0xC01E).ue(0)
        .apply { if (profile == 100) ue(1).ue(0).ue(0).u(1, 0).u(1, 0) }
        .ue(0).ue(0).ue(0).ue(1).u(1, 0).ue(79).ue(44).u(1, 1).u(1, 1).u(1, 0).end()

    @Test fun `the codec and size of a stream are in its parameter sets`() {
        val hevc = annexB(vps, sps, pps)
        assertEquals(VideoCodec.HEVC, detectVideoCodec(hevc))
        assertEquals(1920 to 1080, videoSize(hevc))
        assertEquals(setOf(32, 33, 34), hevcParameterSets(hevc).keys)
        for (profile in listOf(66, 100)) {
            val avc = annexB(avcSps(profile), bytes(0x68, 1, 2))
            assertEquals(VideoCodec.AVC, detectVideoCodec(avc))
            assertEquals(1280 to 720, videoSize(avc))
        }
        assertEquals(null, detectVideoCodec(annexB(bytes(0x26, 1, 5))))
        assertEquals(null, videoSize(annexB(vps)))
    }

    @Test fun `parameter sets and keyframes are told apart by codec`() {
        val types = (0..63).map { bytes(it shl 1, 1) }
        assertEquals((32..34).toList(), (0..63).filter { VideoCodec.HEVC.isParameterSet(types[it]) })
        assertEquals((16..21).toList(), (0..63).filter { VideoCodec.HEVC.isKeyFrame(annexB(vps, types[it])) })
        assertEquals(listOf(7, 8), (0..31).filter { VideoCodec.AVC.isParameterSet(bytes(0x60 or it, 1)) })
        assertEquals(listOf(5), (0..31).filter { VideoCodec.AVC.isKeyFrame(annexB(bytes(0x60 or it, 1))) })
    }

    @Test fun `units for an MP4, with their lengths and without parameter sets`() {
        val slice = bytes(0x26, 1, 7)
        val data = annexB(vps, slice) + bytes(0, 0, 1, 0x02, 1)
        assertEquals(listOf(3, 3, 2), annexBUnits(data).map { it.size })
        assertArrayEquals(bytes(0, 0, 0, 3, 0x40, 1, 9, 0, 0, 0, 3, 0x26, 1, 7, 0, 0, 0, 2, 2, 1), annexBToLengthPrefixed(data))
        assertArrayEquals(bytes(0, 0, 0, 3, 0x26, 1, 7, 0, 0, 0, 2, 2, 1), annexBToLengthPrefixed(data, dropParameterSets = true))
        val record = hvcC(annexB(vps, sps, pps))!!
        assertArrayEquals(bytes(1, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 0xF0, 0, 0xFC, 0xFD, 0xF8, 0xFA, 0, 0, 0x0F, 3, 0xA0, 0, 1, 0, 3, 0x40, 1, 9), record.copyOf(31))
        assertEquals(31 + 5 + sps.size + 5 + pps.size, record.size)
        assertEquals(null, hvcC(annexB(vps)))
    }

    @Test fun `the stream's quality steps down when frames come late and back up after a calm`() {
        val good = StreamStats(fps = 30, delayMs = 100)
        val late = good.copy(maxGapMs = 1_000)
        fun at(p: QualityPilot) = LADDER.indexOfFirst { it.quality == p.rung.quality && it.frameRate == p.rung.frameRate }
        val p = QualityPilot().apply { reset(0) }
        assertEquals(null, p.step(5_000, late, null, null, holdSize = false))
        assertEquals(LADDER[1], p.step(6_000, late, null, null, holdSize = false))
        assertEquals(null, p.step(40_000, good, null, null, holdSize = false))
        assertEquals(LADDER[0], p.step(46_001, good, null, null, holdSize = false))
        // It failed again at once: that rung is left alone for three minutes.
        p.step(51_000, late, null, null, holdSize = false)
        assertEquals(1, p.step(52_000, late, null, null, holdSize = false)!!.let { at(p) })
        assertEquals(null, p.step(100_000, good, null, null, holdSize = false))
        assertEquals(0, p.step(232_001, good, null, null, holdSize = false)!!.let { at(p) })
        // Heat and the glasses' ceiling come first.
        assertEquals(StreamQuality.LOW, p.step(232_002, good, "SEVERE", null, holdSize = false)!!.quality)
        assertEquals(StreamQuality.VERY_LOW, p.refused(232_003)!!.quality)
        assertEquals(null, p.refused(232_004))
    }

    @Test fun `while recording, heat that lasts keeps the bitrate down`() {
        val good = StreamStats(fps = 30, delayMs = 100)
        val p = QualityPilot().apply { reset(0) }
        val low = listOf(5_000L, 10_000, 15_000).map { p.step(it, good, "SEVERE", null, holdSize = true)!!.bitrate }
        assertEquals(listOf(2_800_000, 2_000_000, 1_400_000), low)
        assertEquals(null, p.step(56_000, good, "SEVERE", null, holdSize = true))
        // The calm is counted from when it cooled.
        assertEquals(null, p.step(57_000, good, "NORMAL", null, holdSize = true))
        assertEquals(2_000_000, p.step(96_001, good, "NORMAL", null, holdSize = true)!!.bitrate)
    }

    @Test fun `while recording, mild heat takes the bitrate no lower than it must`() {
        val good = StreamStats(fps = 30, delayMs = 100)
        val p = QualityPilot().apply { reset(0) }
        val seen = (1..30).mapNotNull { p.step(it * 5_000L, good, "MODERATE", null, holdSize = true)?.bitrate }
        assertEquals(listOf(2_800_000, 2_000_000), seen)
    }

    @Test fun `while recording, once cool the bitrate comes all the way back`() {
        val good = StreamStats(fps = 30, delayMs = 100)
        val p = QualityPilot().apply { reset(0) }
        val full = p.rung.bitrate
        assertEquals(2_800_000, p.step(5_000, good, "SEVERE", null, holdSize = true)!!.bitrate)
        assertEquals(null, p.step(45_000, good, "NORMAL", null, holdSize = true))
        assertEquals(full, p.step(45_001, good, "NORMAL", null, holdSize = true)!!.bitrate)
    }

    @Test fun `the stream's answers`() {
        assertEquals(StreamAnswer(7, 4, "doff"), parseStreamAnswer(Wire.message { varint(1, 7); bytes(2, Wire.message { varint(1, 4); string(2, "doff") }) }))
        assertEquals(StreamAnswer(7, 0, ""), parseStreamAnswer(Wire.message { varint(1, 7) }))
        assertEquals(listOf("success", "glasses not worn", "error 9"), listOf(0L, 4L, 9L).map { streamErrorWords(it) })
        assertEquals(listOf("unknown", "doff", "service destroyed", "reason 24"), listOf(0L, 8L, 23L, 24L).map { stopReasonWords(it) })
        // The level is zigzag: 3 is -2, 4 is 2.
        assertEquals(listOf(-2L, 2L), listOf(3L, 4L).map { parseHealthEvent(Wire.message { varint(3, it) }).level })
        assertEquals(listOf(null, "CRITICAL", "SEVERE", "MODERATE", "NORMAL", "NORMAL"), (0L..5L).map { healthThermalWords(it) })
    }

    // ---- Photos ----

    @Test fun `a turned photo grows to cover its frame`() {
        assertEquals(1f, coverScale(4f, 3f, 0f), 1e-6f)
        assertEquals(4 / 3f, coverScale(4f, 3f, 90f), 1e-5f)
        assertEquals(coverScale(4f, 3f, 5f), coverScale(4f, 3f, -5f), 0f)
        assertEquals(listOf(true, false, false, false), listOf(Edit(), Edit(frameUs = 0), Edit(angle = 1f), Edit(crop = listOf(0f, 0f, 1f, 0.5f))).map { it.isOriginal })
    }

    private val index get() = File(app.filesDir, "gallery.json")
    private val full = Kept("h1", "content://1", CaptureType.LIVE, 5, 6, 7, 8, 1.5, -2.5, Edit(9, 1.5f, listOf(0.25f, 0f, 1f, 0.5f)))

    @Test fun `the gallery's index is written and read under its names`() {
        val gallery = GalleryIndex(app)
        gallery.put(full)
        gallery.put(Kept("h2", "content://2", CaptureType.PHOTO, 5))
        gallery.dismiss("gone")
        val rows = JSONArray(index.readText()).let { a -> List(a.length()) { a.getJSONObject(it) } }
        assertEquals(setOf("handle", "uri", "type", "takenAt", "clipBytes", "keyFrameUs", "shutterNs", "lat", "lon", "edit"), rows[0].keys().asSequence().toSet())
        assertEquals(setOf("handle", "uri", "type", "takenAt", "clipBytes", "keyFrameUs", "shutterNs"), rows[1].keys().asSequence().toSet())
        assertEquals("LIVE" to 9, rows[0].run { getString("type") to getJSONObject("edit").getInt("frameUs") })
        val again = GalleryIndex(app)
        assertEquals(gallery.entries.value, again.entries.value)
        assertEquals(full, again.entries.value["h1"])
        assertEquals(setOf("gone"), again.dismissed.value)
        assertEquals(File(app.filesDir, "captures/h1"), again.originals("h1"))
        assertFalse(File(app.filesDir, "gallery.json.tmp").exists())
    }

    @Test fun `an index from this version's past reads, and a damaged row costs only itself`() {
        index.writeText(
            """[{"handle":"old","uri":"u","type":"VIDEO","takenAt":3},{"handle":"bad","uri":"u","type":"UNKNOWN","takenAt":3},7,
            {"handle":"cut","uri":"u","type":"PHOTO","takenAt":4,"edit":{"angle":2,"crop":[0,0,1]}},
            {"handle":"new","uri":"u","type":"PHOTO","takenAt":5,"later":true,"edit":{"angle":2,"crop":[0,0,1,1]}}]""",
        )
        val read = GalleryIndex(app).entries.value
        assertEquals(listOf("old", "new"), read.keys.toList())
        assertEquals(Kept("old", "u", CaptureType.VIDEO, 3, 0, -1, 0), read["old"])
        assertEquals(Edit(angle = 2f), read.getValue("new").edit)
        index.writeText("half a fi")
        assertEquals(0, GalleryIndex(app).entries.value.size)
    }

    // ---- Sensor logs ----

    private fun log(magic: String, record: Int, rows: Int, fill: ByteBuffer.(Int) -> Unit): ByteArray {
        val b = ByteBuffer.allocate(4 + record * rows).order(ByteOrder.LITTLE_ENDIAN)
        b.put(magic.toByteArray()).putShort(1)
        repeat(rows) { b.position(4 + record * it); b.fill(it) }
        return b.array()
    }

    private fun imu(rows: Int, gx: (Int) -> Float = { 0f }) = log("SI", 38, rows) { i ->
        putShort(0).putLong(1_000_000_000L + i * 10_000_000L)
        listOf(0f, 9.8f, 9.8f, gx(i), 0f, 0f, 31.5f).forEach { putFloat(it) }
    }

    @Test fun `the sensor logs read around the shutter`() {
        val dir = File(app.filesDir, "captures/s").apply { mkdirs() }
        File(dir, Assembly.IMU).writeBytes(imu(101) { if (it == 50) Math.PI.toFloat() else 0f })
        File(dir, Assembly.FRAMES).writeBytes(log("SF", 18, 2) { i -> putShort(i.toShort()).putLong(1_250_000_000L + i * 500_000_000L).putLong(if (i == 0) 16_000_000 else 0) })
        val r = readSensors(dir, shutterNs = 1_500_000_000)!!
        assertEquals(101, r.samples)
        assertEquals(100f, r.rateHz, 0.01f)
        assertEquals(1f, r.spanS, 1e-6f)
        assertEquals(0f to 45f, r.rollDeg + 0f to r.pitchDeg)
        assertEquals(180f, r.gyroDps[0], 0.01f)
        assertEquals(180f, r.peakDps, 0.01f)
        assertEquals(31.5f, r.dieC, 0f)
        assertEquals(0.5f, r.shutterAt!!, 1e-6f)
        assertEquals(0.25f to 0.75f, r.clip!!.run { start to endInclusive })
        assertEquals(listOf(16_000_000L), r.exposuresNs)
        assertEquals(1, r.motion.count { it > 0f })
        assertEquals(null, readSensors(dir, shutterNs = 5)!!.shutterAt)
    }

    @Test fun `a log that is not whole records is refused`() {
        val dir = File(app.filesDir, "captures/t").apply { mkdirs() }
        assertEquals(null, readSensors(dir, 0))
        for (bad in listOf(imu(3).copyOf(100), imu(1), "SX".toByteArray() + imu(3).drop(2), ByteArray(2))) {
            File(dir, Assembly.IMU).writeBytes(bad)
            assertEquals(null, readSensors(dir, 0))
        }
        File(dir, Assembly.IMU).writeBytes(imu(3))
        File(dir, Assembly.FRAMES).writeBytes(ByteArray(7))
        assertEquals(null to 0, readSensors(dir, 0)!!.run { clip to exposuresNs.size })
    }
}
