package com.macedonga.visor

import java.time.Duration
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** When the star is asked for. On its own, as its clock is the test's: the instrumented package reads Robolectric's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], instrumentedPackages = ["com.macedonga.visor.data.update"])
class StarAskTest {
    private lateinit var s: StoreReach

    @Before fun open() {
        FakeKeystore.install()
        s = graph()
    }

    private fun pass(time: Duration) = ShadowSystemClock.advanceBy(time)

    private fun dueWhenOpened(): Boolean {
        s.star().opened()
        return s.star().due.value
    }

    @Test fun `the star is asked for a day after the first start`() {
        assertFalse(s.star().due.value)
        assertFalse(dueWhenOpened())
        pass(Duration.ofHours(23))
        s = restart(s)
        assertFalse(dueWhenOpened())
        pass(Duration.ofHours(1))
        s = restart(s)
        assertFalse(s.star().due.value)
        assertTrue(dueWhenOpened())
    }

    @Test fun `later is a week later`() {
        dueWhenOpened()
        pass(Duration.ofDays(2))
        assertTrue(dueWhenOpened())
        s.star().later()
        assertFalse(s.star().due.value)
        pass(Duration.ofDays(6))
        s = restart(s)
        assertFalse(dueWhenOpened())
        pass(Duration.ofDays(1))
        s = restart(s)
        assertTrue(dueWhenOpened())
    }

    @Test fun `never is never`() {
        dueWhenOpened()
        pass(Duration.ofDays(2))
        assertTrue(dueWhenOpened())
        s.star().never()
        assertFalse(s.star().due.value)
        pass(Duration.ofDays(400))
        s = restart(s)
        assertFalse(dueWhenOpened())
    }
}
