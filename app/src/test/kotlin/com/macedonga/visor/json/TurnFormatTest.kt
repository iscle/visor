package com.macedonga.visor.json

import com.macedonga.visor.domain.model.assistant.ActionKind
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.MediaControl
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Test

/** A turn's problem and its actions' kinds are kept as the plain strings the diary has always had. */
class TurnFormatTest {
    private val turns = ListSerializer(TurnRecord.serializer())

    private fun turn(id: String, problem: String, kinds: List<String> = emptyList()) =
        """{"id":"$id","at":1,"question":"q","answer":"a","problem":"$problem","modelMs":0,"sentMs":0,"playedMs":-1,""" +
            """"image":"","audio":"","conversation":"","source":"GLASSES","session":"","remembered":[],"actions":[""" +
            kinds.joinToString(",") { """{"server":"","what":"w","ok":true,"kind":"$it","subject":""}""" } + "]}"

    @Test fun `stored problems read back as they were written`() {
        val stored = "[" + listOf(
            turn("fine", ""),
            turn("late", "too late for the glasses"),
            turn("glasses", "done on the glasses"),
            turn("failed", "HTTP 500 / no answer"),
        ).joinToString(",") + "]"
        val read = VisorJson.decodeFromString(turns, stored)
        assertEquals(
            listOf(TurnProblem.None, TurnProblem.TooLate, TurnProblem.OnGlasses, TurnProblem.Failed("HTTP 500 / no answer")),
            read.map { it.problem },
        )
        assertEquals(stored, VisorJson.encodeToString(turns, read))
    }

    @Test fun `stored action kinds read back as they were written`() {
        val names = listOf(
            "directions", "play_media", "call", "send_text", "reply_message", "find_phone", "set_reminder", "delete_reminder",
            "pause", "restart", "take_photo", "stop_recording", "", "from_a_newer_visor",
        )
        val stored = "[" + turn("acted", "", names) + "]"
        val read = VisorJson.decodeFromString(turns, stored).single()
        assertEquals(
            listOf(
                ActionKind.Directions, ActionKind.PlayMedia, ActionKind.Call, ActionKind.SendText, ActionKind.ReplyMessage,
                ActionKind.FindPhone, ActionKind.SetReminder, ActionKind.DeleteReminder, ActionKind.Media(MediaControl.PAUSE),
                ActionKind.Media(MediaControl.RESTART), ActionKind.Camera(CameraAction.TAKE_PHOTO),
                ActionKind.Camera(CameraAction.STOP_RECORDING), ActionKind.Server, ActionKind.Other("from_a_newer_visor"),
            ),
            read.actions.map { it.kind },
        )
        assertEquals(stored, VisorJson.encodeToString(turns, listOf(read)))
    }

    @Test fun `every kind is named apart`() {
        val all = listOf(
            ActionKind.Directions, ActionKind.PlayMedia, ActionKind.Call, ActionKind.SendText, ActionKind.ReplyMessage,
            ActionKind.FindPhone, ActionKind.SetReminder, ActionKind.DeleteReminder, ActionKind.Server,
        ) + MediaControl.entries.map(ActionKind::Media) + CameraAction.entries.map(ActionKind::Camera)
        assertEquals(all.size, all.map { it.name }.toSet().size)
        for (kind in all) assertEquals(kind, ActionKind.of(kind.name))
    }

    @Test fun `older files - no problem, a null, a number, no kind`() {
        val read = VisorJson.decodeFromString(
            turns,
            """[{"id":"a","at":1,"problem":null,"actions":[{"what":"w"},{"what":"x","kind":null}]},{"id":"b","at":2,"problem":7},{"id":"c","at":3}]""",
        )
        assertEquals(listOf(TurnProblem.None, TurnProblem.Failed("7"), TurnProblem.None), read.map { it.problem })
        assertEquals(listOf(ToolAction(what = "w"), ToolAction(what = "x")), read.first().actions)
        assertEquals(ActionKind.Server, read.first().actions.first().kind)
    }
}
