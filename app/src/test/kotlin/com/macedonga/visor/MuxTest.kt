package com.macedonga.visor

import com.macedonga.visor.data.glasses.session.ChannelRefused
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.SecureLink
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class MuxTest {
    private class Up(val glasses: PretendGlasses, val link: SecureLink, val registry: ChannelRegistry, val mux: DataXConnection)

    private fun muxTest(body: suspend CoroutineScope.(Up) -> Unit) = linkTest {
        val glasses = PretendGlasses(); val link = linkTo(glasses); val registry = ChannelRegistry()
        val mux = DataXConnection(link, registry)
        mux.startReader(this)
        body(Up(glasses, link, registry, mux))
    }

    private fun tags(m: Dx) = listOf(m.channel, m.service, m.type, m.error)
    private val one = byteArrayOf(1)

    @Test fun `a channel opened here names its service once`() = muxTest { up ->
        val ch = up.mux.openChannel(31)
        assertEquals(0x8002, ch); assertEquals(31, up.mux.localService(ch))
        up.mux.send(ch, one, messageType = 7, serviceId = 31)
        up.mux.send(ch, one)
        assertEquals(listOf(ch, 31, 7, null), tags(up.glasses.hearMessage()))
        assertEquals(listOf(ch, null, null, null), tags(up.glasses.hearMessage()))
        // The answer comes on the mirrored id.
        up.glasses.say(Dx(0x0002, one, type = 8))
        up.mux.receive().info.let { assertEquals(0x0002, it.channelId); assertEquals(8, it.messageType); assertEquals(31, up.registry.serviceForInbound(it.channelId)) }
    }

    @Test fun `a message without a type has its channel's last one`() = muxTest { up ->
        up.glasses.say(
            Dx(0x8005, one, service = 46, type = 3), Dx(0x8005, one), Dx(0x8006, one), Dx(0x8005, error = 2),
            Dx(0x8005, one, type = 0), Dx(0x8005, one),
        )
        val got = List(6) { up.mux.receive().info }
        assertEquals(listOf(3, 3, 0, 0, 0, 0), got.map { it.messageType })
        assertEquals(listOf(46, 0, 0, 0, 0, 0), got.map { it.serviceId })
        assertEquals(2, got[3].errorId)
    }

    @Test fun `an out-of-band type is the message's alone and closes nothing`() = muxTest { up ->
        up.registry.bindInbound(0x8005, 46)
        up.glasses.say(Dx(0x8005, one, service = 46, type = 3), Dx(0x8005, one, outOfBand = 9), Dx(0x8005, one))
        val got = List(3) { up.mux.receive() }
        assertEquals(listOf(3, 9, 3), got.map { it.info.messageType })
        assertTrue(got[1].info.flags.isOutOfBand); assertFalse(got[1].info.flags.isClosed); assertEquals(0, got[1].closedService)
        assertEquals(46, up.registry.serviceForInbound(0x8005))
    }

    @Test fun `a reply on a channel the glasses opened goes on its mirror`() = muxTest { up ->
        up.glasses.say(Dx(0x8005, one, service = 46, type = 3))
        val ch = up.mux.receive().info.channelId
        up.mux.send(DataXConnection.mirror(ch), byteArrayOf(2), messageType = 4)
        up.mux.sendStatus(DataXConnection.mirror(ch), 0)
        up.glasses.hearMessage().let { assertEquals(listOf(0x0005, null, 4, null), tags(it)); assertArrayEquals(byteArrayOf(2), it.payload) }
        up.glasses.hearMessage().let { assertEquals(listOf(0x0005, null, null, 0), tags(it)); assertEquals(0, it.payload.size) }
    }

    @Test fun `a close says whose channel it was, once`() = muxTest { up ->
        val ch = up.mux.openChannel(31); up.registry.bindInbound(0x8005, 46)
        up.glasses.say(Dx(0x0002, service = 0), Dx(0x8005, service = 0), Dx(0x0002, service = 0))
        val first = up.mux.receive()
        assertTrue(first.info.flags.isClosed); assertEquals(31, first.closedService); assertEquals(0, up.mux.localService(ch))
        assertEquals(46, up.mux.receive().closedService)
        assertEquals(0, up.mux.receive().closedService)
        // Put back, it still knows.
        up.mux.pushback(listOf(first))
        assertEquals(31, up.mux.receive().closedService)
        failsWith<ChannelRefused> { up.mux.send(ch, one) }
    }

    @Test fun `a send under another service's tag is refused and nothing goes out`() = muxTest { up ->
        val ch = up.mux.openChannel(31); val before = up.glasses.sent.size
        failsWith<ChannelRefused> { up.mux.send(ch, one, messageType = 7, serviceId = 32) }
        failsWith<ChannelRefused> { up.mux.send(0x8009, one, messageType = 7, serviceId = 31) }
        assertEquals(before, up.glasses.sent.size)
        up.mux.send(ch, byteArrayOf(5), messageType = 7, serviceId = 31)
        assertArrayEquals(byteArrayOf(5), up.glasses.hearMessage().payload)
    }

    @Test fun `sendOnService keeps its channel until the glasses close it`() = muxTest { up ->
        repeat(2) { up.mux.sendOnService(33, 5, one) }
        up.mux.sendOnService(34, 6, one)
        assertEquals(listOf(0x8002, 33, 5, null), tags(up.glasses.hearMessage()))
        assertEquals(listOf(0x8002, null, 5, null), tags(up.glasses.hearMessage()))
        assertEquals(listOf(0x8003, 34, 6, null), tags(up.glasses.hearMessage()))
        up.glasses.say(Dx(0x0002, service = 0)); up.mux.receive()
        up.mux.sendOnService(33, 5, one)
        assertEquals(listOf(0x8004, 33, 5, null), tags(up.glasses.hearMessage()))
    }

    @Test fun `first sends at once share one channel, and the one that names the service goes first`() = muxTest { up ->
        val services = 100..149
        withContext(Dispatchers.Default) { for (s in services) repeat(4) { launch { up.mux.sendOnService(s, 5, one) } } }
        val heard = List(services.count() * 4) { up.glasses.hearMessage() }.groupBy { it.channel }
        assertEquals(services.toSet(), heard.values.map { it.first().service }.toSet())
        for ((channel, sent) in heard) assertEquals("channel $channel", listOf(4, 1), listOf(sent.size, sent.count { it.service != null }))
    }

    @Test fun `a forgotten channel is opened anew, by either id`() = muxTest { up ->
        up.mux.sendOnService(33, 5, one); up.mux.sendOnService(34, 5, one)
        up.mux.forgetServiceChannel(0x0002)
        up.mux.sendOnService(33, 5, one); up.mux.sendOnService(34, 5, one)
        up.mux.forgetServiceChannel(0x8003)
        up.mux.sendOnService(34, 5, one)
        assertEquals(
            listOf(0x8002 to 33, 0x8003 to 34, 0x8004 to 33, 0x8003 to null, 0x8005 to 34),
            List(5) { up.glasses.hearMessage().let { it.channel to it.service } },
        )
    }

    @Test fun `messages put back come first, in their order`() = muxTest { up ->
        up.glasses.say(Dx(0x8005, one, type = 1), Dx(0x8005, one, type = 2), Dx(0x8005, one, type = 3))
        val two = List(2) { up.mux.receive() }
        up.mux.pushback(two)
        assertEquals(listOf(1, 2, 3), List(3) { up.mux.receive().info.messageType })
        assertNull(up.mux.poll())
    }

    @Test fun `a switch waits for the answer, then reads the other link`() = muxTest { up ->
        val other = Channel<ByteArray>(Channel.UNLIMITED); var moved = 0
        val switched = async { up.mux.switchLinks(10, 4128, byteArrayOf(8), { other.receive() }, { it.info.messageType == 4117 }, 20_000) { moved++ } }
        up.glasses.hearMessage().let { assertEquals(listOf(0x8002, 10, 4128, null), tags(it)); assertEquals(0, moved) }
        val held = launch { up.mux.sendOnService(33, 5, one) }
        yield(); assertFalse(held.isCompleted)
        up.glasses.say(Dx(0x8005, one, service = 10, type = 4117))
        assertTrue(switched.await()); assertEquals(1, moved)
        held.join()
        assertEquals(4117, up.mux.receive().info.messageType)
        other.send(up.glasses.seal(Dx(0x8005, one, type = 9).encode()))
        assertEquals(9, up.mux.receive().info.messageType)
    }

    @Test fun `a switch nobody answers moves nothing`() = muxTest { up ->
        val other = Channel<ByteArray>(Channel.UNLIMITED); var moved = 0
        assertFalse(up.mux.switchLinks(10, 4128, one, { other.receive() }, { it.info.messageType == 4117 }, 50) { moved++ })
        up.glasses.say(Dx(0x8005, one, service = 10, type = 4117)); up.glasses.say(Dx(0x8005, one, type = 9))
        assertEquals(listOf(4117, 9), List(2) { up.mux.receive().info.messageType })
        assertEquals(0, moved)
    }
}
