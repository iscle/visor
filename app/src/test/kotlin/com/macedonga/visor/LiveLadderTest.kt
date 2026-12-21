package com.macedonga.visor

import com.macedonga.visor.data.live.LiveLadder
import com.macedonga.visor.domain.model.media.LADDER
import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.media.StreamStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLadderTest {
    @Test fun `a run asks for the rung reached, and a refusal walks down`() {
        val ladder = LiveLadder()
        ladder.ask(StreamQuality.MEDIUM)
        assertEquals(StreamQuality.MEDIUM, ladder.requested)

        ladder.begin(auto = false, LADDER[0], now = 0)
        assertFalse(ladder.auto.value)
        assertEquals(LADDER[0], ladder.rung.value)
        ladder.ask(StreamQuality.LOW)
        assertEquals(LADDER[0].quality, ladder.requested)

        val next = ladder.refused(now = 1)
        assertEquals(LADDER[1], next)
        assertEquals(LADDER[1], ladder.rung.value)
        assertEquals(LADDER[1].quality, ladder.requested)
        repeat(LADDER.size) { ladder.refused(now = 2) }
        assertNull(ladder.refused(now = 3))
        assertEquals(LADDER.last(), ladder.rung.value)
    }

    @Test fun `a new size is a new generation, a new bitrate is not`() {
        val ladder = LiveLadder()
        ladder.begin(auto = true, LADDER[0], now = 0)
        val start = ladder.generation.value
        ladder.newGeneration()
        assertEquals(start + 1, ladder.generation.value)

        // Too hot for the top rung: down to the one heat allows, a new size.
        val calm = StreamStats(fps = 30, delayMs = 100)
        val down = ladder.step(now = 1_000, calm, thermal = "SEVERE", supported = null, holdSize = false)!!
        assertEquals(StreamQuality.LOW, down.quality)
        assertEquals(down, ladder.rung.value)
        assertEquals(StreamQuality.LOW, ladder.requested)
        assertEquals(start + 2, ladder.generation.value)

        // Recording holds the size: only the bitrate goes down, the decoder stays.
        ladder.begin(auto = true, LADDER[0], now = 0)
        val held = ladder.step(now = 5_000, calm, thermal = "SEVERE", supported = null, holdSize = true)!!
        assertEquals(LADDER[0].quality, held.quality)
        assertEquals(start + 2, ladder.generation.value)
        assertNull(ladder.step(now = 5_001, calm, thermal = null, supported = null, holdSize = true))
    }

    @Test fun `a quality picked mid-stream is configured once, a new size rebuilding the decoder`() {
        val ladder = LiveLadder()
        ladder.begin(auto = true, LADDER[0], now = 0)
        val start = ladder.generation.value
        // Still auto: nothing to send.
        assertNull(ladder.retune(auto = true, LADDER[0], now = 1))

        // Manual 1080p at 24 fps: sent, and a new size.
        val picked = Rung(StreamQuality.FULL_HD, 4_000_000, 24)
        assertEquals(picked, ladder.retune(auto = false, picked, now = 2))
        assertFalse(ladder.auto.value)
        assertEquals(picked, ladder.rung.value)
        assertEquals(StreamQuality.FULL_HD, ladder.requested)
        assertEquals(start + 1, ladder.generation.value)
        assertNull("the same pick again", ladder.retune(auto = false, picked, now = 3))

        // Only the frame rate: sent, the decoder kept.
        val faster = picked.copy(frameRate = 30)
        assertEquals(faster, ladder.retune(auto = false, faster, now = 4))
        assertEquals(start + 1, ladder.generation.value)

        // Back to auto: from the top of the ladder.
        assertEquals(LADDER[0], ladder.retune(auto = true, LADDER[0], now = 5))
        assertTrue(ladder.auto.value)
        assertEquals(start + 2, ladder.generation.value)
    }
}
