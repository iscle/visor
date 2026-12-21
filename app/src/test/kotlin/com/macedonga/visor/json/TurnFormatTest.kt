package com.macedonga.visor.json

import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Test

/** A turn's problem is kept as the plain string the diary has always had. */
class TurnFormatTest {
    private val turns = ListSerializer(TurnRecord.serializer())

    private fun turn(id: String, problem: String) =
        """{"id":"$id","at":1,"question":"q","answer":"a","problem":"$problem","modelMs":0,"sentMs":0,"playedMs":-1,""" +
            """"image":"","audio":"","conversation":"","source":"GLASSES","session":"","remembered":[],"actions":[]}"""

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

    @Test fun `older files - no problem, a null, a number`() {
        val read = VisorJson.decodeFromString(turns, """[{"id":"a","at":1,"problem":null},{"id":"b","at":2,"problem":7},{"id":"c","at":3}]""")
        assertEquals(listOf(TurnProblem.None, TurnProblem.Failed("7"), TurnProblem.None), read.map { it.problem })
    }
}
