package com.macedonga.visor

import com.macedonga.visor.data.assistant.svc15.PartnerSession
import com.macedonga.visor.data.assistant.svc15.Svc15Session
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The assistant link's one owner: its changes never interleave, go in the order asked, and add no wait when alone. */
class Svc15SessionTest {
    private fun session() = Svc15Session(glassesVoice = { null }, chosenLocale = { null })

    private suspend fun mux() = DataXConnection(linkTo(PretendGlasses()), ChannelRegistry())

    @Test fun `changes from many threads never interleave`() {
        val session = session()
        var count = 0
        val pool = Executors.newFixedThreadPool(THREADS)
        val done = (1..THREADS).map {
            pool.submit {
                runBlocking {
                    repeat(ROUNDS) {
                        session.confined {
                            val seen = count
                            Thread.yield()
                            count = seen + 1
                        }
                    }
                }
            }
        }
        done.forEach { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(THREADS * ROUNDS, count)
    }

    @Test fun `changes waiting for the owner go in the order they asked`() = runBlocking {
        val session = session()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread { runBlocking { session.confined { entered.countDown(); release.await() } } }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val order = Collections.synchronizedList(mutableListOf<Int>())
        // Undispatched, each runs here up to the lock and queues behind the one before it.
        val waiting = (1..WAITERS).map { n ->
            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { session.confined { order += n } }
        }
        assertTrue(order.isEmpty())
        release.countDown()
        waiting.joinAll()
        holder.join(5_000)
        assertEquals((1..WAITERS).toList(), order)
    }

    @Test fun `a change alone runs at once, without a dispatch`() = runBlocking {
        val session = session()
        var ran = false
        launch(start = CoroutineStart.UNDISPATCHED) { session.confined { ran = true } }
        assertTrue(ran)
    }

    @Test fun `links opened at once each drop the one before`() = linkTest {
        val session = session()
        val mux = mux()
        val links = (1..THREADS * 50).map { n ->
            session.newLink(mux).also { it.partnerSessions["s$n"] = PartnerSession("s$n", "i$n") }
        }
        links.chunked(50).map { mine ->
            launch(Dispatchers.Default) { for (l in mine) session.open(l) }
        }.joinAll()
        val current = session.link!!
        for (l in links) {
            val partner = l.partnerSessions.values.single()
            if (l === current) assertFalse(l.ended(partner)) else assertTrue("a replaced link kept its partner session", l.ended(partner))
        }
        session.drop()
        assertNull(session.link)
        assertTrue(current.ended(current.partnerSessions.values.single()))
    }

    @Test fun `a stream ends the microphone opened last`() = linkTest {
        val session = session()
        val l = session.newLink(mux())
        session.open(l)
        assertNull(session.listen(l, "a") { _, _ -> null })
        val first = session.micEnded!!
        assertEquals("a", l.listening)
        session.listen(l, "b") { _, _ -> null }
        val second = session.micEnded!!
        assertEquals("b", l.listening)
        session.streamEnded(l)
        assertTrue(second.isCompleted)
        assertFalse(first.isCompleted)
        // A microphone for a partner session that has ended opens nothing.
        val partner = PartnerSession("c", "c1").also { l.partnerSessions["c"] = it; l.end(it) }
        assertNull(session.listen(l, partner.id) { _, _ -> error("no ears for an ended session") })
        assertEquals("b", l.listening)
        assertSame(second, session.micEnded)
    }

    @Test fun `a request's stream id never overrides the glasses' own`() = linkTest {
        val session = session()
        val l = session.newLink(mux())
        session.streamIfNone(l, "i", "from-request")
        assertEquals("from-request", l.streamIds["i"])
        session.stream(l, "i", "2")
        session.streamIfNone(l, "i", "later-request")
        assertEquals("2", l.streamIds["i"])
        assertEquals("2", l.latestStream)
        session.messages(l, 0x8002)
        session.streams(l, 0x8003)
        assertEquals(listOf(0x8002, 0x8003), listOf(l.m0, l.s0))
    }

    private companion object {
        const val THREADS = 8
        const val ROUNDS = 2_000
        const val WAITERS = 20
    }
}
