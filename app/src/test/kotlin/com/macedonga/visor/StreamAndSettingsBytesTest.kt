package com.macedonga.visor

import com.macedonga.visor.data.glasses.settings.LOCAL_WRITER
import com.macedonga.visor.data.glasses.settings.MT_SYNC_MESSAGE
import com.macedonga.visor.data.glasses.settings.PushObject
import com.macedonga.visor.data.glasses.settings.RlDriveResponder
import com.macedonga.visor.data.glasses.settings.SVC_RLDRIVE
import com.macedonga.visor.data.glasses.settings.SyncReply
import com.macedonga.visor.data.glasses.settings.encodeWrite
import com.macedonga.visor.data.glasses.settings.rlDriveChunks
import com.macedonga.visor.data.glasses.settings.syncRequest
import com.macedonga.visor.data.glasses.settings.toSyncReply
import com.macedonga.visor.data.live.LIVE_AUDIO
import com.macedonga.visor.data.live.StreamProto
import com.macedonga.visor.data.proto.meta.media.stream.proto.ConfigureAudioStreamResponse
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest.Action.CONTROL_STREAM_ACTION_START
import com.macedonga.visor.data.proto.meta.media.stream.proto.ControlStreamRequest.Action.CONTROL_STREAM_ACTION_STOP
import com.macedonga.visor.data.proto.meta.media.stream.proto.copy
import com.macedonga.visor.data.proto.meta.media.stream.proto.videoConfig
import com.macedonga.visor.data.proto.meta.rldrive.core.message.RLDriveMessage
import com.macedonga.visor.data.proto.meta.rldrive.core.message.copy
import com.google.protobuf.kotlin.toByteString
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import com.macedonga.visor.domain.model.settings.ProtoField
import com.macedonga.visor.domain.model.settings.SettingInfo
import com.macedonga.visor.domain.model.settings.SettingKind
import com.macedonga.visor.domain.model.settings.encodeProto
import com.macedonga.visor.domain.model.settings.parseProto
import org.junit.Assert.*
import org.junit.Test

/** The Live view's requests and the settings store's messages, against recorded.txt. */
class StreamAndSettingsBytesTest {
    @Test
    fun `stream requests`() {
        pin("stream settings", StreamProto().sessionSettings(3, 10, 300, bypassDonCheck = true, allowOcr = true))
        pin("stream settings, all off", StreamProto().sessionSettings(0, 0, 0, bypassDonCheck = false))
        pin("stream audio", StreamProto().configureAudio(1, LIVE_AUDIO))
        pin("stream audio off", StreamProto().configureAudio(300, LIVE_AUDIO.copy { sampleRateHz = 16_000; bitrateBps = 32_000; numberOfChannels = 1 }, enabled = false))
        pin("stream video", StreamProto().configureVideo(2, StreamProto().hevcVideo(width = 1080, height = 1920, bitrate = 4_000_000, frameRate = 30, iFrameInterval = 2)))
        val full = videoConfig {
            mime = "video/avc"; width = 1; height = 2; bitrate = 3; frameRate = 4; iFrameInterval = 5; eisModeValue = 6; captureFrameRate = 7
        }
        pin("stream video full", StreamProto().configureVideo(2, full))
        pin("stream photo", StreamProto().requestPhotoCapture())
        pin("stream start", StreamProto().controlStream(3, CONTROL_STREAM_ACTION_START))
        pin("stream stop", StreamProto().controlStream(0, CONTROL_STREAM_ACTION_STOP))
        val refused = ConfigureAudioStreamResponse.parseFrom(Pb.int(1, 2) + Pb.bytes(2, Pb.int(1, 5) + Pb.text(2, "busy")))
        assertEquals(Triple(2, 5, "busy"), refused.run { Triple(nonce, error.code, error.reason) })
        assertEquals("no error is success", 0, ConfigureAudioStreamResponse.parseFrom(Pb.int(1, 2)).error.code)
    }

    private val known = mapOf("kv" to linkedMapOf("w1" to 3L, LOCAL_WRITER to 7L), "other" to mapOf("w2" to 300L))
    private val objects = listOf(PushObject("u1", "kv", byteArrayOf(1, 2)), PushObject("u2", "kv", ByteArray(0), deleted = true), PushObject("u3", "new", byteArrayOf(3)))

    @Test
    fun `a sync of the settings store`() {
        pin("rldrive first", "ns".syncRequest("r1", 0))
        pin("rldrive first, known", "ns".syncRequest("r1", 0, known, objects = objects, usecaseTag = "tag"))
        pin("rldrive push", "ns".syncRequest("r1", 2, known, objects = objects, terminated = true))
        pin("rldrive no types", "ns".syncRequest("r1", 1, types = emptyList()))
    }

    @Test
    fun `a sync reads back`() {
        val back = "ns".syncRequest("r1", 2, known, objects = objects, terminated = true, usecaseTag = "tag").toSyncReply()
        assertEquals(listOf<Any>("ns", 2L, true, "r1", "tag"), listOf(back.namespace, back.round, back.terminated, back.requestId, back.usecaseTag))
        // Each pushed object is a step of our own writer.
        assertEquals(mapOf("w1" to 3L, LOCAL_WRITER to 9L), back.versions["kv"])
        assertEquals(mapOf(LOCAL_WRITER to 1L), back.versions["new"])
        assertEquals(listOf("u1" to false, "u2" to true, "u3" to false), back.objects.map { it.uri to it.deleted })
        assertEquals("0102", back.objects[0].bytes.toHexString())
    }

    private val big by lazy { "ns".syncRequest("r1", 1, known, objects = List(60) { PushObject("uri$it", "kv", ByteArray(30) { b -> b.toByte() }) }) }

    @Test
    fun `over a kilobyte it goes in numbered pieces`() {
        val small = "ns".syncRequest("r1", 0)
        assertArrayEquals(small, small.rlDriveChunks().single())
        val pieces = big.rlDriveChunks()
        assertEquals("one id for all", 1, pieces.map { (Pb.read(it).getValue(5).single() as ByteArray).decodeToString() }.distinct().size)
        pieces.forEachIndexed { i, p -> pin("rldrive piece $i", still(p, "5", ::isUuidText)) }
        pin("rldrive piece of one byte", still(small.rlDriveChunks(1).last(), "5", ::isUuidText))
        val size = RLDriveMessage.parseFrom(small).data.size()
        assertEquals("the limit itself still goes whole", 1, small.rlDriveChunks(size).size); assertEquals(2, small.rlDriveChunks(size - 1).size)
    }

    @Test
    fun `pieces are put together in any order`() = lineTest { line ->
        val responder = RlDriveResponder(); val got = ArrayList<SyncReply>()
        responder.handler = { reply, _ -> got += reply }
        suspend fun give(payload: ByteArray, type: Int = MT_SYNC_MESSAGE) = line.ask(responder, SVC_RLDRIVE, type, payload)
        val pieces = big.rlDriveChunks()
        give(pieces[0], type = 2)
        pieces.reversed().forEach { assertEquals(0, got.size); give(it) }
        assertEquals(60, got.single().objects.size); assertEquals("ns", got.single().namespace)
        give(pieces[0]); assertEquals("the pieces were dropped once whole", 1, got.size)
        give(("ns2").syncRequest("r", 0)); assertEquals("ns2", got.last().namespace)
    }

    @Test
    fun `a compressed sync is inflated, in pieces or whole, and other kinds are let go`() = lineTest { line ->
        val responder = RlDriveResponder(); val got = ArrayList<SyncReply>(); val notes = ArrayList<String>()
        responder.handler = { reply, _ -> got += reply }
        responder.note = { notes += it }
        suspend fun give(payload: ByteArray) = line.ask(responder, SVC_RLDRIVE, MT_SYNC_MESSAGE, payload)
        val plain = RLDriveMessage.parseFrom(big)
        val packed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(plain.data.toByteArray()) } }.toByteArray()
        val compressed = plain.copy { data = packed.toByteString(); this.compressed = true; uncompressedDataSize = plain.data.size().toLong() }.toByteArray()
        give(compressed)
        assertEquals(60, got.single().objects.size)
        compressed.rlDriveChunks(100).forEach { give(it) }
        assertEquals("put together, then inflated", 60, got.last().objects.size)
        give(plain.copy { this.compressed = true; uncompressedDataSize = 5 }.toByteArray())
        assertEquals(2, got.size); assertTrue(notes.single().contains("could not be read"))
        for (type in listOf(2, 3, 6)) give(plain.copy { typeValue = type }.toByteArray())
        assertEquals(2, got.size); assertEquals(4, notes.size)
    }

    @Test
    fun `a setting's value as the glasses take it`() {
        fun write(kind: SettingKind, value: String, field: Int? = 12) = SettingInfo("k", field, kind, null, null, true).encodeWrite(value)
        pin("setting true", write(SettingKind.BOOL, "true")!!); pin("setting false", write(SettingKind.BOOL, "false")!!)
        pin("setting int", write(SettingKind.INT, " 300 ")!!); pin("setting negative int", write(SettingKind.INT, "-1")!!)
        pin("setting text", write(SettingKind.STR, "\u00e9 ")!!); pin("setting float", write(SettingKind.FLOAT, "-0.5")!!)
        assertNull(write(SettingKind.INT, "x")); assertNull(write(SettingKind.FLOAT, "x")); assertNull(write(SettingKind.BOOL, "true", field = null))
    }

    @Test
    fun `an edited message keeps every field, its order and what it does not know`() {
        val raw = ("0801" + "08ffffffffffffffffff01" + "12020102" + "2100000000000000ff" + "1d00000080" + "1200" + "f8ffffff0f01").hexToByteArray()
        val fields = raw.parseProto()!!
        assertEquals(listOf(1, 1, 2, 4, 3, 2, 536_870_911), fields.map { it.number }); assertEquals(-1, fields[1].varint)
        assertArrayEquals(raw, fields.encodeProto())
        for (bad in listOf("08", "1205", "0b", "0001", "210000", "1d00", "12ffffffffffffffffff01")) assertNull(bad, bad.hexToByteArray().parseProto())
        assertEquals(0, emptyList<ProtoField>().encodeProto().size)
    }
}
