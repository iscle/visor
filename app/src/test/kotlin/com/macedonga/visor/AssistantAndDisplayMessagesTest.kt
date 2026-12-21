package com.macedonga.visor

import android.app.Application
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.GlassesPhotos
import com.macedonga.visor.data.assistant.SVC_HEARING
import com.macedonga.visor.data.assistant.SVC_TAR
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.display.DefaultCaptionPackRepository
import com.macedonga.visor.data.display.DefaultCaptionsRepository
import com.macedonga.visor.data.display.DefaultTeleprompterRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.protocol.SVC_TRANSLATION
import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingAppState
import com.macedonga.visor.domain.model.assistant.HearingCause
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRefusal
import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.model.display.CaptionsPhase
import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.model.display.PrompterPhase
import com.macedonga.visor.domain.model.settings.PackOffer
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the assistant's and the Display's services read, and the messages no whole service test sends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AssistantAndDisplayMessagesTest {
    // A varint cut off.
    private val broken = byteArrayOf(8, -1)

    /** [say] over and over until [seen]: the first may go before the service listens. */
    private suspend fun until(say: () -> Unit, seen: suspend () -> Unit) = coroutineScope {
        val saying = launch { while (true) { say(); delay(50) } }
        seen()
        saying.cancel()
    }

    @Test
    fun `an answer's stream header`() {
        pin("assistant stream header", DefaultAssistantRepository.streamHeader("2", "i-1"))
        pin("assistant stream header, no stream", DefaultAssistantRepository.streamHeader("", "i-1"))
    }

    @Test
    fun `a caption pack's install`() {
        val artifact = UUID.fromString(PAIR_UUID)
        val offer = PackOffer("feature.x", "x-resource", "12", "https://x", 5, "00", appId = "750")
        pin("caption pack install", DefaultCaptionPackRepository.installRequest("id", "session", artifact, offer, 5_000_000_000))
        pin("caption pack feature change", DefaultCaptionPackRepository.featureChange("session", "feature.x"))
        assertEquals("code 7, OMAHA_REQUEST_ERROR", DefaultCaptionPackRepository.errorWords(Pb.int(3, 7) + Pb.int(5, 2)))
        assertEquals("code -1", DefaultCaptionPackRepository.errorWords(Pb.int(3, -1)))
        assertEquals("08ff", DefaultCaptionPackRepository.errorWords(broken))
        // The feature change's answer, an OTAFeature, and the glasses' check of the pack.
        assertEquals("feature.x, update result 2", DefaultCaptionPackRepository.featureWords(Pb.int(1, 1) + Pb.text(2, "feature.x") + Pb.int(4, 2)))
        assertEquals("08ff", DefaultCaptionPackRepository.featureWords(broken))
        assertNull(DefaultCaptionPackRepository.verified(Pb.text(3, "feature.x") + Pb.int(4, 1)))
        assertEquals("the glasses could not verify feature.x: bad hash", DefaultCaptionPackRepository.verified(Pb.text(3, "feature.x") + Pb.text(5, "bad hash")))
        assertEquals("the glasses could not verify a1: no reason given", DefaultCaptionPackRepository.verified(Pb.text(1, "a1")))
    }

    @Test
    fun `hearing, as the glasses report it`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val hearing = DefaultHearingRepository(glasses)
        suspend fun heard(type: Int, payload: ByteArray) = line.ask(hearing, SVC_HEARING, type, payload).let { hearing.state.value }
        heard(1, Pb.int(1, 2) + Pb.int(2, 5) + Pb.int(3, 10) + Pb.bytes(4, Pb.int(1, 3) + Pb.int(2, -3) + Pb.int(4, 2)) + Pb.bytes(5, Pb.int(2, -2) + Pb.int(13, 2)) + Pb.bytes(8, Pb.int(1, 1))).let {
            assertEquals(listOf(HearingAppState.PAUSED, HearingCause.CAPTURING_VIDEO, HearingMode.CORRECTION_NARROW), listOf(it.run, it.cause, it.mode))
            assertEquals(CorrectionTone(3, -3, 0, noisy = true), it.correction)
            assertEquals(listOf(FocusStyle.BOOSTED, -2, true), listOf(it.style, it.volume, it.fitted))
        }
        // What it leaves out stays; its run and cause do not.
        heard(1, Pb.bytes(5, ByteArray(0)) + Pb.bytes(8, Pb.int(1, 0))).let {
            assertEquals(listOf(HearingAppState.UNKNOWN, HearingCause.NONE, HearingMode.CORRECTION_NARROW), listOf(it.run, it.cause, it.mode))
            assertEquals(listOf(FocusStyle.BOOSTED, -2, false), listOf(it.style, it.volume, it.fitted))
        }
        val before = heard(7, Pb.int(1, 5))
        assertEquals(HearingRefusal.BT_REQUIRED, before.refusal)
        assertEquals(before, heard(1, broken))
    }

    @Test
    fun `a photo's id, then its pieces`() = lineTest { line ->
        val photos = GlassesPhotos()
        suspend fun photo(open: ByteArray) {
            line.ask(photos, 53, 1, open); line.ask(photos, 53, 2, byteArrayOf(1)); line.ask(photos, 53, 2, byteArrayOf(2)); line.ask(photos, 53, 3)
        }
        photo(Pb.bytes(1, "11112222333344448555666677778888".hexToByteArray()))
        assertArrayEquals(byteArrayOf(1, 2), photos.take(PAIR_UUID))
        photo(broken); photo(Pb.bytes(1, byteArrayOf(1)))
        assertNull(photos.take(""))
    }

    @Test
    fun `a timer keeps what Visor does not name`() = lineTest { line ->
        val timers = Timers(Files.createTempDirectory("timers").toFile().resolve("timers.json"))
        val rest = Pb.int(2, 2) + Pb.bytes(7, byteArrayOf(-1, -2)) + Pb.bytes(102, Pb.int(1, 3)) + Pb.int(900, 5)
        line.ask(timers, SVC_TAR, 1, Pb.bytes(1, rest))
        val kept = Pb.read(Pb.read(line.next().payload).getValue(2).single() as ByteArray)
        assertTrue(isUuidText(kept.getValue(1).single() as ByteArray))
        val sent = Pb.read(rest)
        assertEquals(sent.keys + 1, kept.keys)
        for ((field, value) in sent) (value.single() to kept.getValue(field).single()).let { (a, b) -> if (a is ByteArray) assertArrayEquals(a, b as ByteArray) else assertEquals(a, b) }
    }

    @Test
    fun `captions, as the glasses send them`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val captions = DefaultCaptionsRepository(glasses, testScopes(), snApp = SnApp())
        suspend fun line(id: String) = captions.state.first { s -> s.lines.any { it.id == id } }.lines.first { it.id == id }
        captions.start(CaptionsMode.TRANSLATION, "en", "it")
        line.next()
        until({ session.say(SVC_STATUS, SnApp.MT_START_APP_RESPONSE, Pb.int(1, 12)) }) { captions.state.first { it.phase == CaptionsPhase.LIVE } }
        session.say(SVC_TRANSLATION, 1, broken)
        session.say(SVC_TRANSLATION, 1, Pb.text(1, "a") + Pb.text(9, " world") + Pb.text(10, "hello") + Pb.text(11, " mondo") + Pb.text(12, "ciao"))
        line("a").let { assertEquals(listOf("hello world", "ciao mondo", false), listOf(it.text, it.source, it.done)) }
        session.say(SVC_TRANSLATION, 1, Pb.text(4, "four") + Pb.text(5, "...") + Pb.int(6, 9) + Pb.int(13, 1))
        line("t9").let { assertEquals(listOf("four", null, true), listOf(it.text, it.source, it.done)) }
        session.say(SVC_TRANSLATION, 1, Pb.text(1, "b") + Pb.text(2, "two"))
        assertEquals("two", line("b").text)
        session.say(SVC_TRANSLATION, 17, Pb.int(1, 1)); session.say(SVC_TRANSLATION, 2, ByteArray(0)); session.say(SVC_TRANSLATION, 17, Pb.int(1, 0))
        captions.state.first { it.phase == CaptionsPhase.IDLE }
        captions.start(CaptionsMode.CAPTIONS, "en", "it")
        line.next()
        session.say(SVC_STATUS, SnApp.MT_START_APP_RESPONSE, Pb.int(1, 6))
        assertEquals(6, captions.state.first { it.phase == CaptionsPhase.IDLE && it.refusal != null }.refusal)
    }

    @Test
    fun `the teleprompter's start, answered`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val prompter = DefaultTeleprompterRepository(glasses, testScopes(), snApp = SnApp())
        for ((answer, refusal) in listOf(Pb.int(1, 5) to 5, broken to 0)) {
            prompter.show("text", PrompterLook())
            line.next()
            until({ session.say(SVC_STATUS, SnApp.MT_START_APP_RESPONSE, answer) }) { assertEquals(refusal, prompter.state.first { it.refusal != null }.refusal) }
        }
        prompter.show("text", PrompterLook())
        line.next()
        session.say(SVC_STATUS, SnApp.MT_START_APP_RESPONSE, Pb.int(1, 1))
        prompter.state.first { it.phase == PrompterPhase.SHOWING }
    }
}
