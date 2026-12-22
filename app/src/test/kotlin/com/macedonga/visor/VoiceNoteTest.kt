package com.macedonga.visor

import com.macedonga.visor.data.assistant.DefaultVoiceNoteRepository
import com.macedonga.visor.data.assistant.NoteEars
import com.macedonga.visor.data.assistant.toNoteSummary
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.proto.meta.assistant.voiceMemoStreamHeader
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.InviteToJoin
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceMemoDetailsResponse
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceMemoHistoryResponse
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.VoiceNotesAck
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.inviteToJoin
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceMemoDetailsRequest
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceMemoHistoryRequest
import com.macedonga.visor.data.proto.meta.smartglass.voicenotes.voiceNotesSessionProto
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartApp
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStopApp
import com.macedonga.visor.domain.model.assistant.NotePhase
import com.macedonga.visor.domain.model.assistant.NoteSummary
import com.macedonga.visor.domain.model.assistant.VoiceNote
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.util.VisorJson
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

/** Voice notes on svc201: the glasses' state and end, the audio on the assistant's stream, the model's summary, and the history the glasses ask for. */
class VoiceNoteTest {
    /** Ears that hear each chunk as its own text. */
    private class FakeEars(private val onLine: (String) -> Unit) : NoteEars {
        val heard: MutableList<String> = Collections.synchronizedList(ArrayList())
        override fun hear(chunk: ByteArray) { heard += chunk.decodeToString(); onLine(chunk.decodeToString()) }
        // The last words come after the end, as the phone's recogniser gives them.
        @Volatile var last: String? = null
        override fun finish(onDone: () -> Unit) { last?.let(onLine); onDone() }
        override fun stop() = Unit
    }

    private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    private var ears: FakeEars? = null

    private fun notes(connection: DefaultGlassesRepository, file: File = Files.createTempDirectory("notes").resolve("notes.json").toFile(), fails: Boolean = false, graceMs: Long = 60_000) = DefaultVoiceNoteRepository(
        connection, file,
        ears = { _, onLine, _ -> FakeEars(onLine).also { ears = it } },
        summarize = { text, _ ->
            asked += text
            if (fails) error("no model")
            NoteSummary("Shopping", "Milk and bread.", listOf("Buy milk"))
        },
        graceMs = graceMs,
        scopes = testScopes(),
    )

    private suspend fun until(what: String, ok: () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!ok()) delay(10) }
        assertTrue(what, ok())
    }

    @Test fun `a note the glasses record is written down, summed up and listed back to them`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        assertFalse("no note, no audio taken", notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "x".toByteArray()))

        // The glasses' own ack goes unanswered, as the Meta app leaves it: the next thing sent answers what follows.
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 5)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, DefaultVoiceNoteRepository.MT_HISTORY)
        assertEquals(DefaultVoiceNoteRepository.MT_HISTORY + 1, line.next().type)
        // A start asked by voice is answered with a yes.
        line.ask(notes, DefaultVoiceNoteRepository.SVC, DefaultVoiceNoteRepository.MT_VOICE_START)
        val ok = line.next()
        assertEquals(5, ok.type)
        assertTrue(VoiceNotesAck.parseFrom(ok.payload).isSuccess)

        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s1"; timestampMs = 1_000; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        until("recording") { notes.notes.value.singleOrNull()?.state == NotePhase.RECORDING }
        assertTrue(notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "r1"; language = "en_US" }.toByteArray()))
        until("ears ready") { ears != null }
        assertTrue(notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "buy milk".toByteArray()))
        assertTrue(notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "and bread".toByteArray()))
        until("written down") { notes.notes.value.single().transcript == "buy milk\nand bread" }

        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s1"; status = InviteToJoin.Status.SESSION_STATUS_PAUSED }.toByteArray())
        until("paused") { notes.notes.value.single().state == NotePhase.PAUSED }

        // An end without a session, or for another, ends nothing; the first is not even acked.
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 2)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 2, voiceNotesSessionProto { sessionId = "s0" }.toByteArray())
        assertEquals(5, line.next().type)
        delay(100)
        assertEquals(NotePhase.PAUSED, notes.notes.value.single().state)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 2, voiceNotesSessionProto { sessionId = "s1"; endReason = 0 }.toByteArray())
        assertEquals(5, line.next().type)
        until("summed up") { notes.notes.value.single().state == NotePhase.DONE }
        val n = notes.notes.value.single()
        assertEquals(listOf("s1", "Shopping", "Milk and bread.", listOf("Buy milk"), 1_000L), listOf(n.id, n.title, n.summary, n.actions, n.startedAt))
        assertEquals(listOf("buy milk\nand bread"), asked)
        assertFalse("ended, no audio taken", notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "x".toByteArray()))

        line.ask(notes, DefaultVoiceNoteRepository.SVC, 19, voiceMemoHistoryRequest { requestId = "h"; limit = 10 }.toByteArray())
        val history = line.next()
        assertEquals(20, history.type)
        val h = VoiceMemoHistoryResponse.parseFrom(history.payload)
        assertEquals(listOf("h", "s1", "Shopping", false), listOf(h.requestId, h.sessionsList.single().sessionId, h.sessionsList.single().title, h.hasMore))

        line.ask(notes, DefaultVoiceNoteRepository.SVC, 21, voiceMemoDetailsRequest { requestId = "d"; sessionId = "s1" }.toByteArray())
        val details = line.next()
        assertEquals(22, details.type)
        val d = VoiceMemoDetailsResponse.parseFrom(details.payload)
        assertEquals(listOf("Milk and bread.", "Buy milk", VoiceMemoDetailsResponse.SummarizationStatus.SUMMARIZATION_STATUS_COMPLETE), listOf(d.summary, d.actionItems, d.summarizationStatus))
    }

    @Test fun `the glasses' list comes ten at a time`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val file = Files.createTempDirectory("notes").resolve("notes.json").toFile()
        file.writeText(VisorJson.encodeToString((1..12).map { VoiceNote("n$it", it.toLong(), endedAt = it.toLong(), state = NotePhase.DONE) }))
        val notes = notes(glasses, file)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 19, voiceMemoHistoryRequest { requestId = "a" }.toByteArray())
        val first = VoiceMemoHistoryResponse.parseFrom(line.next().payload)
        assertEquals(10, first.sessionsCount)
        assertTrue(first.hasMore)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 19, voiceMemoHistoryRequest { requestId = "b"; cursor = first.nextCursor }.toByteArray())
        val rest = VoiceMemoHistoryResponse.parseFrom(line.next().payload)
        assertEquals(listOf("n11", "n12"), rest.sessionsList.map { it.sessionId })
        assertFalse(rest.hasMore)
    }

    @Test fun `the phone starts and stops a note on the Display with the app manager`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        notes.start()
        val start = line.nextFor(28)
        assertEquals(2000, start.type)
        val app = CompanionDeviceStartApp.parseFrom(start.payload)
        assertEquals(46, app.appIDValue)
        val data = app.dataList.associate { it.key.toStringUtf8() to it.s.toStringUtf8() }
        assertEquals("action.speech_voice_memo.start", data["action.lst_lc.action"])
        assertEquals(setOf("action.lst_lc.self_lang", "action.lst_lc.other_lang", "action.lst_lc.request_id", "action.lst_lc.action"), data.keys)

        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s2"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        until("recording") { notes.notes.value.isNotEmpty() }
        notes.stop()
        val stop = line.nextFor(28)
        assertEquals(2002, stop.type)
        assertEquals("action.speech_voice_memo.stop", CompanionDeviceStopApp.parseFrom(stop.payload).dataList.first().s.toStringUtf8())
    }

    @Test fun `a note the glasses still report after it ended is stopped on them`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s7"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        until("recording") { notes.notes.value.isNotEmpty() }
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 2, voiceNotesSessionProto { sessionId = "s7" }.toByteArray())
        until("summed up") { notes.notes.value.single().state == NotePhase.DONE }
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s7"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        val stop = line.nextFor(28)
        assertEquals(2002, stop.type)
        assertEquals("action.speech_voice_memo.stop", CompanionDeviceStopApp.parseFrom(stop.payload).dataList.first().s.toStringUtf8())
        assertEquals(listOf("s7" to NotePhase.DONE), notes.notes.value.map { it.id to it.state })
    }

    @Test fun `a note begun by its audio takes the session's id when the glasses name it`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "req" }.toByteArray())
        until("begun") { notes.notes.value.singleOrNull()?.id == "req" }
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s3"; requestId = "req"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        until("one note, the session's") { notes.notes.value.map { it.id } == listOf("s3") }
    }

    @Test fun `lines heard after the glasses rename a note begun by its audio land on the renamed note`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "req" }.toByteArray())
        until("begun by its audio") { notes.notes.value.singleOrNull()?.id == "req" && ears != null }
        assertTrue(notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "before".toByteArray()))
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s6"; requestId = "req"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        until("renamed") { notes.notes.value.map { it.id } == listOf("s6") }
        assertTrue(notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "after".toByteArray()))
        assertTrue(notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "and more".toByteArray()))
        until("every line on the renamed note") { notes.notes.value.map { it.id to it.transcript } == listOf("s6" to "before\nafter\nand more") }
    }

    @Test fun `a summary that fails says why, and a note cut by a restart is kept`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val file = Files.createTempDirectory("notes").resolve("notes.json").toFile()
        val notes = notes(glasses, file, fails = true)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s4"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "r" }.toByteArray())
        until("ears") { ears != null }
        notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "hello".toByteArray())
        until("heard") { notes.notes.value.single().transcript == "hello" }
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 2, voiceNotesSessionProto { sessionId = "s4" }.toByteArray())
        until("failed") { notes.notes.value.single().state == NotePhase.FAILED }
        assertEquals("no model", notes.notes.value.single().problem)
        // Its own save of the failure must land first, or it would write over the note below.
        until("saved") { file.isFile && "no model" in file.readText() }

        file.writeText(VisorJson.encodeToString(listOf(VoiceNote("cut", 5, transcript = "half"))))
        val again = notes(glasses, file)
        val cut = again.notes.value.single()
        assertEquals(listOf(NotePhase.FAILED, "half"), listOf(cut.state, cut.transcript))
    }

    @Test fun `the model's answer is read however it wraps the JSON`() {
        assertEquals(
            NoteSummary("Trip", "Pack bags.", listOf("Book train")),
            ("Here it is:\n```json\n{\"title\": \"Trip\", \"summary\": \"Pack bags.\", \"action_items\": [\"Book train\", \" \"]}\n```").toNoteSummary(),
        )
        assertEquals("not JSON, the words are the summary", NoteSummary("", "Just words.", emptyList()), (" Just words. ").toNoteSummary())
        assertEquals("a bad list costs only itself", NoteSummary("T", "S", emptyList()), ("""{"title":"T","summary":"S","action_items":"none"}""").toNoteSummary())
    }

    @Test fun `the last words, heard after the end, are kept`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "s5"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        until("recording") { notes.notes.value.isNotEmpty() }
        notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "r"; language = "it_IT" }.toByteArray())
        notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "first".toByteArray())
        ears!!.last = "and the last"
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 2, voiceNotesSessionProto { sessionId = "s5" }.toByteArray())
        until("summed up") { notes.notes.value.single().state == NotePhase.DONE }
        assertEquals("first\nand the last", notes.notes.value.single().transcript)
        assertEquals("it-IT", notes.notes.value.single().language)
    }

    @Test fun `a note the link cut ends after a while, and the next one is its own`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val notes = notes(glasses, graceMs = 300)
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, inviteToJoin { sessionId = "old"; status = InviteToJoin.Status.SESSION_STATUS_ACTIVE }.toByteArray())
        notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "r" }.toByteArray())
        notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "before".toByteArray())
        until("heard") { notes.notes.value.single().transcript == "before" }
        session.say(LinkStateChanged(LinkState.CONNECTING))
        until("ended on its own") { notes.notes.value.single().state == NotePhase.DONE }
        assertFalse("ended, no audio taken", notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "x".toByteArray()))

        session.say(LinkStateChanged(LinkState.READY))
        notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "new" }.toByteArray())
        notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "after".toByteArray())
        until("a note of its own") { notes.notes.value.map { it.id to it.transcript } == listOf("new" to "after", "old" to "before") }
    }

    @Test fun `the stream, svc201 and the screen at once keep one note, its words in order`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val notes = notes(glasses)
        val taken: MutableList<Boolean> = Collections.synchronizedList(ArrayList())
        fun invite(status: InviteToJoin.Status) = inviteToJoin { sessionId = "s"; this.status = status }.toByteArray()
        line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, invite(InviteToJoin.Status.SESSION_STATUS_ACTIVE))
        val stream = thread {
            notes.onStream(DefaultVoiceNoteRepository.MT_HEADER, voiceMemoStreamHeader { requestId = "r" }.toByteArray())
            repeat(200) { taken += notes.onStream(DefaultVoiceNoteRepository.MT_AUDIO, "c$it".toByteArray()) }
        }
        val screen = thread {
            repeat(50) {
                notes.rename("s", "t$it")
                notes.delete("s")
            }
        }
        val states = launch(Dispatchers.Default) {
            repeat(50) {
                val status = if (it % 2 == 1) InviteToJoin.Status.SESSION_STATUS_PAUSED else InviteToJoin.Status.SESSION_STATUS_ACTIVE
                line.ask(notes, DefaultVoiceNoteRepository.SVC, 1, invite(status))
            }
        }
        withContext(Dispatchers.IO) {
            stream.join()
            screen.join()
        }
        states.join()
        assertEquals("every chunk found its note", List(200) { true }, taken.toList())
        val words = List(200) { "c$it" }.joinToString("\n")
        until("one note, every word in order") { notes.notes.value.map { it.id to it.transcript } == listOf("s" to words) }
        assertEquals(NotePhase.PAUSED, notes.notes.value.single().state)
    }

    @Test fun `a notes file that does not read is put aside, not written over`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val file = Files.createTempDirectory("notes").resolve("notes.json").toFile()
        file.writeText("[{\"id\": cut")
        val notes = notes(glasses, file)
        assertEquals(emptyList<VoiceNote>(), notes.notes.value)
        assertEquals("[{\"id\": cut", File(file.path + ".bad").readText())
    }
}
