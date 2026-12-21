package com.macedonga.visor

import android.app.Application
import com.macedonga.visor.di.CoroutineScopes
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A class's own scope: failures stay inside it, serial work runs alone, and the app's end ends it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class CoroutineScopesTest {
    private val root = CoroutineScope(SupervisorJob())
    private val scopes = CoroutineScopes(root, Dispatchers.IO, Dispatchers.Default, Dispatchers.Main)

    @Test fun `a failure is heard, and the scope's other work goes on`() = runBlocking {
        val heard = CompletableDeferred<Throwable>()
        val scope = scopes.io("test") { heard.complete(it) }
        scope.launch { error("boom") }
        assertEquals("boom", withTimeout(5_000) { heard.await() }.message)
        val after = CompletableDeferred<Unit>()
        scope.launch { after.complete(Unit) }
        withTimeout(5_000) { after.await() }
        assertTrue(scope.isActive)
    }

    @Test fun `serial work never runs on two threads at once`() = runBlocking {
        val scope = scopes.serialIo("test")
        val running = AtomicInteger(); var most = 0
        val jobs = List(20) {
            scope.launch {
                val now = running.incrementAndGet()
                synchronized(this@CoroutineScopesTest) { most = maxOf(most, now) }
                Thread.sleep(2) // blocking: a suspension would let the next one in, by design
                running.decrementAndGet()
            }
        }
        withTimeout(5_000) { jobs.joinAll() }
        assertEquals(1, most)
    }

    @Test fun `the app's end ends every scope made from it`() {
        val a = scopes.default("a"); val b = scopes.serialDefault("b")
        root.cancel()
        assertFalse(a.isActive || b.isActive)
    }
}
