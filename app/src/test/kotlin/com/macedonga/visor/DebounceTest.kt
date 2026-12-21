package com.macedonga.visor

import com.macedonga.visor.data.coroutines.Debounce
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Many pokes, one run; a drop forgets the wait. */
class DebounceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runs = AtomicInteger()
    private val debounce = Debounce(scope, QUIET_MS) { runs.incrementAndGet() }

    @After fun tearDown() = scope.cancel()

    @Test fun `pokes from many threads at once start one run`() {
        val pool = Executors.newFixedThreadPool(4)
        repeat(4) { pool.submit { repeat(50) { debounce.poke() } } }
        pool.shutdown(); pool.awaitTermination(5, TimeUnit.SECONDS)
        Thread.sleep(QUIET_MS * 4)
        assertEquals(1, runs.get())
    }

    @Test fun `a dropped wait does not run, a later poke does`() {
        debounce.poke()
        debounce.drop()
        Thread.sleep(QUIET_MS * 4)
        assertEquals("dropped", 0, runs.get())
        debounce.poke()
        Thread.sleep(QUIET_MS * 4)
        assertEquals("poked again", 1, runs.get())
    }

    private companion object {
        const val QUIET_MS = 60L
    }
}
