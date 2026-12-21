package com.macedonga.visor

import com.macedonga.visor.data.coroutines.Owner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** One coroutine that owns some state: work from many threads, in order, one at a time, and a clean end. */
class OwnerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ended = AtomicInteger()
    private val owner = Owner(scope) { ended.incrementAndGet() }

    @After fun tearDown() = scope.cancel()

    @Test fun `work from many threads runs one at a time, in each thread's order`() {
        // Plain, unsynchronised: only the owner touches them.
        val done = ArrayList<Pair<Int, Int>>()
        var running = 0
        var overlapped = false
        val threads = (0 until 8).map { t ->
            thread {
                repeat(500) { i ->
                    owner.post {
                        if (++running != 1) overlapped = true
                        done += t to i
                        running--
                    }
                }
            }
        }
        threads.forEach(Thread::join)
        val seen = runBlocking { withTimeout(5_000) { owner.ask { done.toList() } } }
        assertEquals(4_000, seen.size)
        for (t in 0 until 8) assertEquals("thread $t in order", List(500) { it }, seen.filter { it.first == t }.map { it.second })
        assertFalse("never two at once", runBlocking { owner.ask { overlapped } })
    }

    @Test fun `an answer comes after what was given before it, and a throw costs only that ask`() = runBlocking {
        var x = 0
        owner.post { x = 1 }
        assertEquals(1, owner.ask { x })
        val failed = runCatching { owner.ask { error("bad") } }.exceptionOrNull()
        assertEquals("bad", failed?.message)
        owner.post { x = 2 }
        assertEquals("still runs", 2, owner.ask { x })
    }

    @Test fun `closing runs what it had, ends once, and takes no more`() = runBlocking {
        val ran = AtomicInteger()
        repeat(100) { owner.post { ran.incrementAndGet() } }
        owner.close()
        withTimeout(5_000) { owner.job.join() }
        assertEquals(100, ran.get())
        assertEquals(1, ended.get())
        assertFalse(owner.post { ran.incrementAndGet() })
        try {
            owner.ask { 1 }
            fail("an ask after the close")
        } catch (_: CancellationException) {
        }
        assertEquals(100, ran.get())
    }

    @Test fun `a cancelled scope drops what was left and leaves no ask waiting`() = runBlocking {
        val busy = CountDownLatch(1)
        val release = CountDownLatch(1)
        owner.post {
            busy.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        assertTrue(busy.await(5, TimeUnit.SECONDS))
        val waiting = CoroutineScope(Dispatchers.Default).async { runCatching { owner.ask { "late" } } }
        // The ask is queued behind the busy work when the scope goes.
        Thread.sleep(50)
        scope.cancel()
        release.countDown()
        val answer = withTimeout(5_000) { waiting.await() }
        assertTrue("dropped, not answered: $answer", answer.exceptionOrNull() is CancellationException)
        withTimeout(5_000) { owner.job.join() }
        assertEquals(1, ended.get())
    }
}
