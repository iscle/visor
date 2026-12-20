package com.macedonga.visor

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.graphics.Color
import com.macedonga.visor.domain.login.bloks.core
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.HINGE_CLOSED
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.Mood
import com.macedonga.visor.presentation.common.copy
import com.macedonga.visor.presentation.stage.GlassesPose
import com.macedonga.visor.presentation.stage.LightFrame
import com.macedonga.visor.presentation.stage.LightLook
import com.macedonga.visor.presentation.stage.closedOf
import com.macedonga.visor.presentation.stage.flashedCore
import com.macedonga.visor.presentation.stage.liveliness
import com.macedonga.visor.presentation.stage.lookOf
import com.macedonga.visor.presentation.stage.moodAway
import com.macedonga.visor.presentation.stage.nod
import com.macedonga.visor.presentation.stage.poolLevel
import com.macedonga.visor.presentation.stage.shake
import com.macedonga.visor.presentation.theme.VisorColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The light and the pair's own movements, worked out without drawing them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StageTest {
    private val look = LightLook(Color(1f, 0.5f, 0f), Color(0f, 0f, 1f), level = 0.8f, spread = 0.9f, warp = 0.3f)
    private fun lit(look: LightLook = this.look) = LightFrame().apply { still = true; aim(look); step(0f); still = false }

    @Test fun `without animations each mood comes at once and holds`() {
        val f = LightFrame().apply { still = true; aim(look.copy(breathSeconds = 2f, breathDepth = 0.5f)); flash(); pulse(1f); flicker(); step(0.016f) }
        assertEquals(listOf(0.8f, 0.9f, 0.3f, 0f, 0f, 0f), f.run { listOf(level, spread, warp, flash, swell, time) })
        assertArrayEquals(floatArrayOf(1f, 0.5f, 0f), f.core, 0.01f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), f.rim, 0.01f)
    }

    @Test fun `the light eases towards a mood`() {
        val f = LightFrame().apply { aim(look); step(0.45f) }
        assertEquals(0.8f * (1 - Math.exp(-1.0)).toFloat(), f.level, 1e-4f)
        assertEquals(0.45f, f.time, 1e-6f)
        assertEquals(1L, f.tick.longValue)
        f.dark()
        assertEquals(0f, f.level, 0f)
    }

    @Test fun `a flash turns the heart white and fades`() {
        val f = lit().apply { flash() }
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), f.flashedCore(), 0.01f)
        assertEquals(0.8f + 0.6f, f.poolLevel, 1e-5f)
        f.step(0.175f)
        assertEquals(0.5f, f.flash, 1e-5f)
        assertEquals(0.75f, f.flashedCore()[1], 0.01f)
        f.step(1f)
        assertEquals(0f, f.flash, 0f)
    }

    @Test fun `a word swells the pool, the strongest one counting`() {
        val f = lit().apply { pulse(0.4f); pulse(0.2f) }
        assertEquals(1.2f, f.poolLevel, 1e-5f)
        f.step(0.24f)
        assertEquals(0.2f, f.swell, 1e-5f)
    }

    @Test fun `a fault makes the light falter twice and breath makes it sink`() {
        val f = lit().apply { flicker() }
        val levels = List(40) { f.step(0.02f); f.level }
        assertEquals(2, levels.zipWithNext().count { (a, b) -> a > 0.3f && b <= 0.3f })
        assertEquals(0.8f, levels.last(), 0.05f)
        val breathing = lit(look.copy(breathSeconds = 1f, breathDepth = 0.5f))
        val low = List(100) { breathing.step(0.02f); breathing.level }.min()
        assertTrue("$low", low in 0.4f..0.75f)
    }

    @Test fun `moods and the pair's hinge`() {
        val colors = VisorColors()
        assertEquals(lookOf(Mood.CHARGING, colors), lookOf(Mood.IN_CASE, colors))
        assertEquals(Mood.CONNECTED, Mood.entries.maxBy { lookOf(it, colors).level })
        assertEquals(Mood.SEARCHING, Mood.entries.maxBy { liveliness(it) })
        val open = GlassesState(device = DeviceState(hinge = "OPEN"))
        val closed = GlassesState(device = DeviceState(hinge = HINGE_CLOSED))
        assertEquals(listOf(false, true, true, false), listOf(open to true, closed to false, GlassesState() to true, GlassesState() to false).map { (s, last) -> closedOf(s, Mood.CONNECTED, last) })
        assertTrue(closedOf(open, Mood.CHARGING, lastFolded = false))
    }

    @Test fun `away from home the last mood stays true`() {
        val target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:00:00:01"), "SER1")
        assertEquals(Mood.ABSENT, moodAway(GlassesState(), false, Mood.CONNECTED))
        assertEquals(Mood.CONNECTED, moodAway(GlassesState(target = target, link = LinkState.READY), false, Mood.FAR))
        val gone = GlassesState(target = target, link = LinkState.LOST)
        assertEquals(
            listOf(Mood.ABSENT, Mood.FAR, Mood.SEARCHING, Mood.ASLEEP, Mood.IN_CASE),
            Mood.entries.filter { moodAway(gone, false, it) == it },
        )
        assertEquals(Mood.SEARCHING, moodAway(gone, false, Mood.RECORDING))
    }

    /** Frames as fast as they are asked for, sixty to the second, each telling [seen] first. */
    private class Frames(private val seen: () -> Unit) : MonotonicFrameClock {
        private var now = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            seen()
            now += 16_666_667
            return onFrame(now)
        }
    }

    @Test fun `the pair nods and shakes, and comes to rest`() = runBlocking {
        val pose = GlassesPose()
        val pitch = ArrayList<Float>()
        withContext(Frames { pitch += pose.pitchDegrees }) { pose.nod() }
        assertEquals(7f, pitch.max(), 0.1f)
        assertTrue("it springs past", pitch.min() < -0.5f)
        val yaw = ArrayList<Float>()
        withContext(Frames { yaw += pose.gestureYaw }) { pose.shake() }
        assertEquals(9f, yaw.max(), 0.1f)
        assertEquals(-9f, yaw.min(), 0.1f)
        assertEquals(0f to 0f, pose.pitchDegrees to pose.gestureYaw)
    }
}
