package com.macedonga.visor

import com.macedonga.visor.data.live.ManagerAnswer
import com.macedonga.visor.data.proto.meta.wearable.screencast.screencastResponseData
import com.macedonga.visor.domain.model.assistant.McpCheck
import com.macedonga.visor.domain.model.assistant.McpProblem
import com.macedonga.visor.domain.model.assistant.McpStatus
import com.macedonga.visor.domain.model.media.BroadcastState
import com.macedonga.visor.domain.model.media.ScreencastFault
import com.macedonga.visor.domain.model.media.ScreencastState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the statuses read from their variants, and the screencast manager's answers. */
class StatusesTest {
    @Test fun `the screencast manager's answer by its code, unknown codes kept`() {
        assertEquals(ManagerAnswer.Started, ManagerAnswer.of(true, 0))
        assertEquals("a yes says nothing more", ManagerAnswer.Started, ManagerAnswer.of(true, 2))
        assertEquals(ManagerAnswer.Asleep, ManagerAnswer.of(false, 2))
        assertEquals(ManagerAnswer.GlassesTimeout, ManagerAnswer.of(false, 3))
        assertEquals(ManagerAnswer.Refused(1), ManagerAnswer.of(false, 1))
        assertEquals(ManagerAnswer.Refused(0), ManagerAnswer.of(false, 0))
        assertEquals(ManagerAnswer.Refused(99), ManagerAnswer.of(false, 99))
    }

    @Test fun `only type 1 on the manager's service is an answer`() {
        val no = screencastResponseData { success = false; failureResponseValue = 2 }.toByteArray()
        assertEquals(ManagerAnswer.Asleep, ManagerAnswer.read(1, no))
        assertNull("another type, even one that would parse", ManagerAnswer.read(129, no))
        assertNull(ManagerAnswer.read(2, ByteArray(0)))
        assertNull("broken", ManagerAnswer.read(1, byteArrayOf(0x7f)))
    }

    @Test fun `what each answer does to the mirror`() {
        assertNull(ManagerAnswer.Started.fault)
        assertEquals(
            listOf(ScreencastFault.NEEDS_RESTART, ScreencastFault.ASLEEP, ScreencastFault.GLASSES_TIMEOUT, ScreencastFault.UNKNOWN, ScreencastFault.NO_ANSWER),
            listOf(ManagerAnswer.NotRunning, ManagerAnswer.Asleep, ManagerAnswer.GlassesTimeout, ManagerAnswer.Refused(7), ManagerAnswer.NoAnswer).map { it.fault },
        )
    }

    @Test fun `the mirror holds Wi-Fi while starting or live`() {
        val all = listOf(ScreencastState.Idle, ScreencastState.Starting, ScreencastState.Live, ScreencastState.Failed(ScreencastFault.NO_WIFI, "busy"))
        assertEquals(listOf(false, true, true, false), all.map { it.active })
    }

    @Test fun `a broadcast airs from connecting until it is off or gives up`() {
        val all = listOf(BroadcastState.Off, BroadcastState.Connecting, BroadcastState.Live(1L, 4000), BroadcastState.Reconnecting("reset"), BroadcastState.Failed("gone"))
        assertEquals(listOf(false, true, true, true, false), all.map { it.airing })
    }

    @Test fun `a server is ready or has a problem, the last check kept while busy`() {
        val ready = McpCheck.Ready(emptyList(), null, latencyMs = 40, at = 1)
        val problem = McpCheck.Problem(McpProblem.SIGN_IN, "401", at = 2)
        assertEquals(
            listOf(null, null, ready, null),
            listOf(McpCheck.Idle, McpCheck.Off, ready, problem).map { McpStatus(it).ready },
        )
        assertEquals(listOf(false, false, false, true), listOf(McpCheck.Idle, McpCheck.Off, ready, problem).map { McpStatus(it).isProblem })
        assertEquals(ready, McpStatus(ready, busy = true).ready)
    }
}
