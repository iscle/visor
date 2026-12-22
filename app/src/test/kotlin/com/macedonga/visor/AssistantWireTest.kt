package com.macedonga.visor

import com.macedonga.visor.data.assistant.CustomWakeWord
import com.macedonga.visor.data.assistant.GlassesOcr
import com.macedonga.visor.data.assistant.Handset
import com.macedonga.visor.data.assistant.HandsetDone
import com.macedonga.visor.data.assistant.MT_STREAM_AUDIO
import com.macedonga.visor.data.assistant.MT_STREAM_END
import com.macedonga.visor.data.assistant.OpusPacket
import com.macedonga.visor.data.assistant.SVC_ASSISTANT
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.Visual
import com.macedonga.visor.data.assistant.asStruct
import com.macedonga.visor.data.assistant.svc15.ActionFulfilment
import com.macedonga.visor.data.assistant.svc15.Segments
import com.macedonga.visor.data.assistant.svc15.Svc15Inbound
import com.macedonga.visor.data.assistant.svc15.Svc15Session
import com.macedonga.visor.data.assistant.svc15.Svc15Wire
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.proto.meta.assistant.AudioStreamerSpec
import com.macedonga.visor.data.proto.meta.assistant.audioStreamerSpec
import com.macedonga.visor.data.proto.meta.assistant.customWakewordEnrollmentStreamHeader
import com.macedonga.visor.data.proto.meta.assistant.voiceStreamHeader
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** svc15's answers as Meta's app gives them: the VARM's header, the keep-alives, actions, segments, OCR and the audio taken. */
class AssistantWireTest {
    private val thrift = Thrift()
    private val oxide = Svc15Codec()

    private fun cu(varm: ByteArray) = thrift.loads(varm)[1].asStruct()[2].asStruct()

    @Test fun `the VARM's header says what ev60 says, and nothing else moves`() {
        val plain = oxide.varm("i-1", "is it sunny?", "Yes. Anything else?")
        assertEquals(listOf(false, true, false), cu(plain).let { listOf(it[4], it[15], it[22]) })
        val asks = oxide.varm("i-1", "is it sunny?", "Yes. Anything else?", requiresAnswer = true, followUp = false, endSession = true)
        assertEquals(listOf(true, false, true), cu(asks).let { listOf(it[4], it[15], it[22]) })
        // A boolean is in its field's header byte: the same size, three bytes apart, the rest as it was.
        assertEquals(plain.size, asks.size)
        assertEquals(3, plain.indices.count { plain[it] != asks[it] })
        assertEquals(thrift.loads(plain).keys, thrift.loads(asks).keys)
        assertEquals("i-1", thrift.loads(asks)[8])
    }

    @Test fun `a turn ends alike in ev60 and the VARM`() {
        val asks = Svc15Wire.TurnEnd("Which one?", listen = true)
        assertEquals(listOf(true, true, false), listOf(asks.requiresAnswer, asks.followUp, asks.endSession))
        val told = Svc15Wire.TurnEnd("It is sunny.", listen = true)
        assertEquals(listOf(false, true, false), listOf(told.requiresAnswer, told.followUp, told.endSession))
        val last = Svc15Wire.TurnEnd("Goodbye?", listen = false)
        assertEquals(listOf(false, false, true), listOf(last.requiresAnswer, last.followUp, last.endSession))
    }

    @Test fun `ev392 keeps the turn for a fixed while, by interaction, and ev389 has the audio's length`() {
        val wire = Svc15Wire(oxide, thrift, Svc15Session({ null }, { null }), { false }, { null }, {})
        val alive = thrift.loads(oxide.parseNetEvent(wire.answerAlive("i-9")).body)
        assertEquals(mapOf(1 to "VoiceActionResponseMessage", 2 to 20_000L, 3 to 1L, 4 to "i-9"), alive)
        val end = thrift.loads(wire.ttsEnd("i-9", mono = 5, ms = 2_340))
        assertEquals(listOf(5L, 2_340L, "i-9"), listOf(end[2], end[3], end[4]))
    }

    @Test fun `an answer's audio goes as the Meta app's, every piece tagged and at most 4060 bytes`() = lineTest { line ->
        val session = Svc15Session({ null }, { null })
        val wire = Svc15Wire(oxide, thrift, session, { false }, { null }, {})
        val l = session.newLink(line.mux)
        session.messages(l, line.mux.openChannel(SVC_ASSISTANT))
        val s0 = line.mux.openChannel(SVC_ASSISTANT).also { session.streams(l, it) }
        val packets = List(3) { OpusPacket(ByteArray(3_000) { 7 }, durationUs = 0) }
        val streaming = async { wire.stream(l, "i-1", "hi", "Hello.", packets, complete = false, listen = false) }
        val onStream = mutableListOf<Dx>()
        while (onStream.lastOrNull()?.type != MT_STREAM_END) line.next().let { if (it.channel == s0) onStream += it }
        streaming.await()
        val audio = onStream.drop(1).dropLast(1)
        assertEquals(listOf(4_060, 1_948, 3_004), audio.map { it.payload.size })
        assertTrue(audio.all { it.type == MT_STREAM_AUDIO })
    }

    private class Calls : Handset by unused() {
        val calls = mutableListOf<Triple<String, String, Boolean>>()
        override suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone {
            calls += Triple(who, kind, whatsApp)
            return HandsetDone("Calling $who", subject = who)
        }
    }

    private fun action(contract: String, output: ByteArray) =
        thrift.loads(ThriftWriter().struct(1, ThriftWriter().str(1, "i-5").str(3, contract).str(4, output).done()).done())

    @Test fun `ev55 places the call it carries on the phone and refuses what Visor cannot do`() = runBlocking {
        val handset = Calls()
        val fulfil = ActionFulfilment({ handset }) {}
        val json = """{"callProvider":3,"callees":[{"id":"1","name":"Ada","type":"contact","numbers":[{"number":"+1 555","label":"home"},{"number":"+1 666","label":"mobile"}]}],"isE2ee":false,"modality":1,"typeContact":"mobile"}"""
        val done = fulfil.fulfil(action(ActionFulfilment.CREATE_CALL, Base64.getEncoder().encode(json.toByteArray())))
        assertEquals(listOf(Triple("+1 666", "", false)), handset.calls)
        assertTrue(done.success)
        assertEquals(mapOf(1 to "i-5", 2 to true), thrift.loads(fulfil.response(done)))

        val byName = """{"callProvider":2,"callees":[{"name":"Bob"}]}"""
        assertTrue(fulfil.fulfil(action(ActionFulfilment.CREATE_CALL, byName.toByteArray())).success)
        assertEquals(Triple("Bob", "", true), handset.calls.last())

        val refused = fulfil.fulfil(action("1c6cf89f-5672-4a46-aec6-7f191abf8d53", ByteArray(0)))
        assertFalse(refused.success)
        val answer = thrift.loads(fulfil.response(refused))
        assertEquals(listOf("i-5", false), listOf(answer[1], answer[2]))
        assertTrue((answer[3] as String).contains("1c6cf89f"))
        assertEquals(2, handset.calls.size)
        assertFalse("a provider Visor cannot call on", fulfil.fulfil(action(ActionFulfilment.CREATE_CALL, """{"callProvider":1,"callees":[{"name":"Cy"}]}""".toByteArray())).success)
    }

    @Test fun `a segmented message is put back together, and one left open is dropped after 5 s`() {
        var now = 0L
        val segments = Segments { now }
        assertTrue(segments.header("a", 1010, 4))
        assertFalse("the same id again", segments.header("a", 1010, 4))
        assertSame(Segments.Piece.More, segments.piece("a", byteArrayOf(1, 2), last = false))
        val whole = segments.piece("a", byteArrayOf(3, 4), last = true) as Segments.Piece.Whole
        assertEquals(1010, whole.type)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), whole.bytes)
        assertSame("taken once", Segments.Piece.Unknown, segments.piece("a", byteArrayOf(5), last = true))

        segments.header("b", 1010, 9)
        val short = segments.piece("b", byteArrayOf(1), last = true) as Segments.Piece.Truncated
        assertEquals(listOf(1, 9), listOf(short.got, short.size))

        segments.header("old", 1010, 2)
        segments.header("new", 1010, 2)
        now = 4_000
        segments.header("newer", 1010, 2)
        now = 5_001
        assertSame(Segments.Piece.More, segments.piece("newer", byteArrayOf(1), last = false))
        assertSame("over 5 s old", Segments.Piece.Unknown, segments.piece("old", byteArrayOf(1, 2), last = true))
        assertTrue(segments.piece("newer", byteArrayOf(2), last = true) is Segments.Piece.Whole)
    }

    @Test fun `the microphone is listened to only in Opus`() {
        assertNull("no encoding named", Svc15Inbound.micRefusal(voiceStreamHeader { streamId = "2" }))
        assertNull(Svc15Inbound.micRefusal(voiceStreamHeader { audioEncoding = AudioStreamerSpec.AudioEncoding.OPUS; audioSampleRate = 16_000 }))
        assertNull(Svc15Inbound.micRefusal(voiceStreamHeader { audioEncoding = AudioStreamerSpec.AudioEncoding.OPUS_4B_LE }))
        assertEquals("audio encoded as RAW", Svc15Inbound.micRefusal(voiceStreamHeader { audioEncoding = AudioStreamerSpec.AudioEncoding.RAW }))
        assertEquals("audio encoded as OPUS_MULTISTREAM", Svc15Inbound.micRefusal(voiceStreamHeader { audioEncoding = AudioStreamerSpec.AudioEncoding.OPUS_MULTISTREAM }))
        assertEquals("audio at 44100 Hz", Svc15Inbound.micRefusal(voiceStreamHeader { audioEncoding = AudioStreamerSpec.AudioEncoding.OPUS; audioSampleRate = 44_100 }))
    }

    @Test fun `a wake word take hears only its own capture, in mono 16 kHz`() {
        val mine = customWakewordEnrollmentStreamHeader {
            requestId = "r1"; audioStreamerSpec = audioStreamerSpec { channelCount = 1; audioSampleRate = 16_000 }
        }.toByteArray()
        assertSame(CustomWakeWord.TakeHeader.Fine, CustomWakeWord.readHeader("r1", mine))
        val other = CustomWakeWord.readHeader("r2", mine) as CustomWakeWord.TakeHeader.Other
        assertEquals("r1", other.request)
        val stereo = customWakewordEnrollmentStreamHeader {
            requestId = "r1"; audioStreamerSpec = audioStreamerSpec { channelCount = 2; audioSampleRate = 48_000 }
        }.toByteArray()
        assertEquals("2 channels at 48000 Hz", (CustomWakeWord.readHeader("r1", stereo) as CustomWakeWord.TakeHeader.Refused).why)
        assertSame("no spec, as before", CustomWakeWord.TakeHeader.Fine, CustomWakeWord.readHeader("r1", customWakewordEnrollmentStreamHeader { requestId = "r1" }.toByteArray()))
    }

    @Test fun `a batch with no answer is sent once more, and its answer taken`() = runBlocking {
        val sent = mutableListOf<ByteArray>()
        val resent = CompletableDeferred<Unit>()
        lateinit var word: CustomWakeWord
        word = CustomWakeWord(
            send = { _, body -> sent += body; if (sent.size == 2) resent.complete(Unit); true },
            headset = { _, _, _ -> null },
            firstReplyMs = 50, resentReplyMs = 5_000,
        )
        val result = async { word.enroll("Hey Ada", listOf(ByteArray(10))) }
        resent.await()
        assertArrayEquals("the same batch", sent[0], sent[1])
        word.onResult(mapOf(1 to true, 3 to "hey ada"))
        assertEquals("hey ada", result.await()?.wakeword)

        sent.clear()
        val silent = CustomWakeWord(send = { _, body -> sent += body; true }, headset = { _, _, _ -> null }, firstReplyMs = 10, resentReplyMs = 10)
        assertNull(silent.enroll("Hey Ada", listOf(ByteArray(10))))
        assertEquals("sent twice, no more", 2, sent.size)
    }

    private fun gzipped(bytes: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes) } }.toByteArray()

    @Test fun `the glasses' OCR reads from ev65 or the question itself`() {
        val word = { text: String -> ThriftWriter().str(2, text).done() }
        // {1 lines {2 word indices}, 2 words {2 text}}, written by hand: a list of structs and of i32s.
        val ocr = byteArrayOf(0x19, 0x2C) + listOf(byteArrayOf(0x29, 0x25, 0x00, 0x02), byteArrayOf(0x29, 0x15, 0x04)).flatMap { (it + 0).toList() } +
            byteArrayOf(0x19, 0x3C) + listOf("total", "12", "eur").flatMap { word(it).toList() } + 0
        val encoded = Base64.getEncoder().encodeToString(gzipped(ocr))
        assertEquals("total 12\neur", GlassesOcr().read(encoded))
        assertEquals("plain words", GlassesOcr().read(" plain words "))

        val question = ThriftWriter().struct(2, ThriftWriter().struct(4, ThriftWriter().str(1, encoded).str(3, "u-1").bool(12, true).done()).done()).done()
        val visual = Visual.from(thrift.loads(question))
        assertEquals(listOf("total 12\neur", true, "u-1"), listOf(visual.ocrText, visual.ocrComing, visual.imageUuid))
        assertEquals(listOf("", false), Visual.NONE.let { listOf(it.ocrText, it.ocrComing) })
    }
}

/** A part of the phone a test never touches. */
private inline fun <reified T> unused(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("${method.name} is not for this test") } as T
