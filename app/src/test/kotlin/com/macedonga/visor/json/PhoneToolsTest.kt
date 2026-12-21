package com.macedonga.visor.json

import com.macedonga.visor.data.assistant.NowPlaying
import com.macedonga.visor.data.assistant.Phone
import com.macedonga.visor.data.assistant.PhoneDone
import com.macedonga.visor.data.assistant.PhoneTools
import com.macedonga.visor.domain.model.assistant.ActionKind
import com.macedonga.visor.domain.model.assistant.MediaControl
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the model is told, and the diary's line, for each way a phone action can end. */
class PhoneToolsTest {
    private class Scripted(var done: PhoneDone = PhoneDone.Played(""), var now: NowPlaying = NowPlaying.Unknown("")) : Phone {
        override suspend fun directions(destination: String, mode: String) = done
        override suspend fun play(query: String, app: String) = done
        override suspend fun control(control: MediaControl) = done
        override fun nowPlaying() = now
    }

    private val phone = Scripted()
    private val tools = PhoneTools(phone)

    private fun run(done: PhoneDone, name: String, input: String) = runBlocking {
        phone.done = done
        Seams.run(tools, name, input)!!
    }

    @Test fun directions() {
        val to = """{"destination":"Via Roma 1"}"""
        fun line(app: String, ok: Boolean) = ToolAction(app, "Directions · Via Roma 1", ok, ActionKind.Directions, "Via Roma 1")
        run(PhoneDone.Opened("Maps"), "directions", to).let {
            assertEquals(ToolResult("The route to Via Roma 1 is open in Maps on the phone; the wearer starts it there.", false), it.result)
            assertEquals(line("Maps", true), it.action)
        }
        run(PhoneDone.Played(""), "directions", to).let {
            assertEquals(ToolResult("The route to Via Roma 1 is open in the map app on the phone; the wearer starts it there.", false), it.result)
            assertEquals(line("", true), it.action)
        }
        run(PhoneDone.TapToOpen("Maps"), "directions", to).let {
            assertEquals(ToolResult("The route to Via Roma 1 waits in a notification on the phone; tapping it opens Maps.", false), it.result)
            assertEquals(line("Maps", false), it.action)
        }
        run(PhoneDone.Failed("Maps", "no app on the phone opens it"), "directions", to).let {
            assertEquals(ToolResult("It did not work: no app on the phone opens it.", true), it.result)
            assertEquals(line("Maps", false), it.action)
        }
        assertEquals(ToolResult("no destination", true), run(PhoneDone.Played(""), "directions", "{}").result)
        assertNull(run(PhoneDone.Played(""), "directions", "{}").action)
    }

    @Test fun play() {
        val jazz = """{"query":"jazz"}"""
        fun line(ok: Boolean) = ToolAction("Music", "Play · jazz", ok, ActionKind.PlayMedia, "jazz")
        fun told(done: PhoneDone) = run(done, "play_media", jazz).also { assertEquals(line(done is PhoneDone.Played), it.action) }.result
        assertEquals(ToolResult("Playing in Music: A song.", false), told(PhoneDone.Played("Music", "A song")))
        assertEquals(ToolResult("Playing in Music.", false), told(PhoneDone.Played("Music")))
        assertEquals(
            ToolResult("Nothing is playing yet. Music is open on the phone on the search; the wearer picks the song there.", false),
            told(PhoneDone.Opened("Music")),
        )
        assertEquals(
            ToolResult("Nothing is playing yet: its session played nothing. Music needs a tap: a notification on the phone opens it on the search.", false),
            told(PhoneDone.TapToOpen("Music", "its session played nothing")),
        )
        assertEquals(
            ToolResult("It did not work: its session played nothing; Music does not take searches from other apps.", true),
            told(PhoneDone.Failed("Music", "Music does not take searches from other apps", "its session played nothing")),
        )
        assertEquals(ToolAction("", "Play", false, ActionKind.PlayMedia, ""), run(PhoneDone.Failed("", "no app"), "play_media", "{}").action)
    }

    @Test fun `media control and now playing`() {
        val pause = """{"action":"Pause"}"""
        run(PhoneDone.Played("Music"), "media_control", pause).let {
            assertEquals(ToolResult("Done: ${MediaControl.PAUSE.done}.", false), it.result)
            assertEquals(ToolAction("Music", MediaControl.PAUSE.what, true, ActionKind.Media(MediaControl.PAUSE)), it.action)
        }
        run(PhoneDone.Failed("", "nothing is playing"), "media_control", pause).let {
            assertEquals(ToolResult("It did not work: nothing is playing.", true), it.result)
            assertEquals(ToolAction("", MediaControl.PAUSE.what, false, ActionKind.Media(MediaControl.PAUSE)), it.action)
        }
        assertEquals(ToolResult("unknown action", true), run(PhoneDone.Played(""), "media_control", """{"action":"x"}""").result)
        phone.now = NowPlaying.Unknown("nothing is playing")
        assertEquals(ToolResult("nothing is playing", false), run(PhoneDone.Played(""), "now_playing", "{}").result)
        phone.now = NowPlaying.Known("Music", "", "", false)
        assertEquals(ToolResult("Paused in Music: an untitled item", false), run(PhoneDone.Played(""), "now_playing", "{}").result)
        phone.now = NowPlaying.Known("Music", "Song", "Band", true)
        run(PhoneDone.Played(""), "now_playing", "{}").let {
            assertEquals(ToolResult("Playing in Music: Song by Band", false), it.result)
            assertNull(it.action)
        }
    }
}
