package com.macedonga.visor

import com.macedonga.visor.data.glasses.protocol.FrameCrypto
import com.macedonga.visor.data.glasses.protocol.AuthenticationException
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.GlassesSession
import com.macedonga.visor.data.glasses.session.HandshakeException
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.glasses.session.SecureLink
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.session.SessionEvent
import com.macedonga.visor.data.glasses.session.TrustResult
import com.macedonga.visor.data.identity.BundleCredentials
import com.macedonga.visor.data.identity.ConstellationTrustExchange
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.IdentityTrustExchange
import com.macedonga.visor.data.identity.point64
import com.macedonga.visor.domain.model.glasses.LinkState
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class HandshakeTest {
    private val owner = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    private val owner64 = (owner.public as ECPublicKey).let { it.point64() }
    private val credentials = BundleCredentials(
        IdentityBundle(
            "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder().encodeToString(owner.private.encoded)}\n-----END PRIVATE KEY-----\n".toByteArray(),
            "AA:BB", "serial", "then", "change-owner", "owned",
        ),
    )

    private fun verify(digest: ByteArray, signature: ByteArray) =
        Signature.getInstance("NONEwithECDSAinP1363Format").run { initVerify(owner.public); update(digest); verify(signature) }

    /** One message each way, then a second, so the chained IV and the counter count too. */
    private suspend fun talk(glasses: PretendGlasses, link: SecureLink) = repeat(3) { i ->
        link.send(Dx(0x8002, byteArrayOf(1, i.toByte()), service = 31, type = 7).encode())
        assertArrayEquals(byteArrayOf(1, i.toByte()), glasses.hearMessage().payload)
        val reply = Dx(0x0002, byteArrayOf(2, i.toByte()), type = 8)
        glasses.say(reply)
        assertArrayEquals(reply.encode(), FrameCrypto.stripPad(link.receive()))
    }

    @Test fun `the link opens and a frame goes each way`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        assertEquals(1, glasses.handshakesDone)
        assertEquals(16, link.peerAirshieldVersion)
        assertArrayEquals(glasses.binding, link.binding!!.txChallenge())
        talk(glasses, link)
    }

    @Test fun `the phone's two opening messages`() = linkTest {
        val glasses = PretendGlasses()
        linkTo(glasses)
        val r = glasses.request; val e = glasses.enable
        assertEquals(listOf(0x8001, 5, 1), listOf(r.channel, r.service, r.type))
        // Only the first message of the exchange names the service.
        assertEquals(listOf(0x0001, null, 2), listOf(e.channel, e.service, e.type))
        val request = Pb.read(r.payload); val enable = Pb.read(e.payload)
        assertEquals(listOf(1, 2, 3, 4, 7), request.keys.toList())
        assertEquals(listOf(64, 16), listOf(1, 2).map { (request[it]!!.single() as ByteArray).size })
        assertEquals(listOf(0L, 31L, 16L), listOf(3, 4, 7).map { request[it]!!.single() })
        assertEquals(listOf(1, 2, 3, 4, 5), enable.keys.toList())
        assertEquals(listOf(64, 32, 16), listOf(1, 2, 3).map { (enable[it]!!.single() as ByteArray).size })
        assertArrayEquals(request[1]!!.single() as ByteArray, enable[1]!!.single() as ByteArray)
        assertTrue(enable[4]!!.single() as Long in 0..0xFFFFFFFFL); assertEquals(31L, enable[5]!!.single())
    }

    @Test fun `without Multikey the band's link opens`() = linkTest { PretendGlasses(parameters = 27).let { talk(it, linkTo(it)) } }

    @Test fun `with no parameters in the request there is no Multikey`() = linkTest { PretendGlasses(parameters = null).let { talk(it, linkTo(it)) } }

    @Test fun `each side's quirks pick the keys of its own direction`() = linkTest {
        PretendGlasses(requestQuirks = 1).let { talk(it, linkTo(it)) }
        PretendGlasses(enableQuirks = 1).let { talk(it, linkTo(it)) }
        PretendGlasses(requestQuirks = 1, enableQuirks = 1).let { talk(it, linkTo(it)) }
    }

    @Test fun `nothing to send sends no frame of pad`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val before = glasses.sent.size
        link.send(ByteArray(0))
        assertEquals(before, glasses.sent.size)
    }

    @Test fun `a long message is split over frames and put together again`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val big = ByteArray(9_000) { (it * 31).toByte() }
        val before = glasses.sent.size
        link.send(Dx(0x8002, big, service = 31, type = 7).encode())
        assertArrayEquals(big, glasses.hearMessage().payload)
        // 4095 bytes a frame at most: 256 blocks less one byte of pad, behind a 10-byte head.
        assertEquals(listOf(4106, 4106, 842), glasses.sent.drop(before).map { it.size })

        val mux = DataXConnection(link, ChannelRegistry())
        glasses.say(Dx(0x0002, big, type = 8), Dx(0x0002, byteArrayOf(5), type = 9), cut = 1_000)
        assertArrayEquals(big, mux.receive().payload)
        assertEquals(9, mux.receive().info.messageType)
    }

    @Test fun `a wrong MAC ends it`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val mux = DataXConnection(link, ChannelRegistry())
        mux.startReader(this)
        glasses.give(glasses.seal(Dx(0x0002, byteArrayOf(1), type = 8).encode()).also { it[3] = (it[3] + 1).toByte() })
        val error = failsWith<AuthenticationException> { mux.receive() }
        assertTrue(error.message, error.message!!.startsWith("MAC verification failed (frame 0, stream 0, after the handshake)"))
        mux.awaitGone()
        failsWith<IllegalStateException> { mux.send(mux.openChannel(31), byteArrayOf(1), 7, 31) }
    }

    @Test fun `a replayed frame is a wrong MAC`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val frame = glasses.seal(byteArrayOf(1, 2, 3))
        glasses.give(frame); glasses.give(frame)
        link.receive()
        failsWith<AuthenticationException> { link.receive() }
    }

    @Test fun `a peer that never enables encryption fails the handshake after eight messages`() = linkTest {
        val glasses = PretendGlasses()
        repeat(8) { glasses.give(glasses.requestMessage()) }
        glasses.give(glasses.enableMessage())
        val link = SecureLink(glasses.transport)
        failsWith<HandshakeException> { link.open() }
        assertNull(link.binding); assertEquals(0, glasses.handshakesDone)
    }

    @Test fun `a peer that never requests encryption fails it too, an eighth message still counts`() = linkTest {
        val glasses = PretendGlasses()
        repeat(8) { glasses.give(glasses.enableMessage()) }
        failsWith<HandshakeException> { SecureLink(glasses.transport).open() }
        val late = PretendGlasses()
        repeat(7) { late.give(late.requestMessage()) }
        late.give(late.enableMessage())
        SecureLink(late.transport).open()
    }

    @Test fun `data sent ahead of the handshake's end is kept for later`() = linkTest {
        val glasses = PretendGlasses()
        launch { glasses.hear(); glasses.give(glasses.requestMessage()); glasses.say(Dx(0x8005, byteArrayOf(9), service = 46, type = 3)); glasses.give(glasses.enableMessage()) }
        val link = SecureLink(glasses.transport).also { it.open() }
        assertTrue(link.handshake, link.handshake.endsWith("queuedDuringHandshake=1"))
        glasses.say(Dx(0x8005, byteArrayOf(10)))
        assertArrayEquals(Dx(0x8005, byteArrayOf(9), service = 46, type = 3).encode(), FrameCrypto.stripPad(link.receive()))
        assertArrayEquals(Dx(0x8005, byteArrayOf(10)).encode(), FrameCrypto.stripPad(link.receive()))
    }

    @Test fun `commands are passed over, sub-streams handed on whole`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val relayed = ArrayList<ByteArray>(); link.substreams = { relayed += it }
        glasses.give(byteArrayOf(0x80.toByte(), 1))
        glasses.give(byteArrayOf(0x43, 1, 2, 3))
        glasses.give(glasses.seal(byteArrayOf(7)))
        assertArrayEquals(byteArrayOf(7), FrameCrypto.stripPad(link.receive()))
        assertEquals(1, link.lastCommand)
        assertArrayEquals(byteArrayOf(0x43, 1, 2, 3), relayed.single())
    }

    @Test fun `svc36 trust succeeds both ways and leaves other messages alone`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val mux = DataXConnection(link, ChannelRegistry())
        mux.startReader(this)
        val result = async { IdentityTrustExchange(credentials).run(mux, link.binding!!) }
        val ours = glasses.hearMessage()
        assertEquals(listOf(0x8002, 36, 0x1000), listOf(ours.channel, ours.service, ours.type))
        val trust = Pb.read(ours.payload)
        assertEquals(listOf(1, 2, 3), trust.keys.toList())
        assertArrayEquals(sha256(owner64), trust[1]!!.single() as ByteArray)
        assertTrue(verify(glasses.binding, trust[2]!!.single() as ByteArray))
        assertEquals(2L, trust[3]!!.single())

        glasses.say(Dx(0x8005, byteArrayOf(4), service = 46, type = 3))
        // Neither DataX's OK nor an error is the last word while theirs is to come.
        glasses.say(Dx(0x0002, error = 0x1043)); glasses.say(Dx(0x0002, error = 0x1000)); glasses.say(Dx(0x0002, error = 0))
        glasses.say(Dx(0x8006, byteArrayOf(1), service = 36, type = 0x1001))
        // svc36's own success, on the mirror of the channel the glasses opened.
        glasses.hearMessage().let { assertEquals(listOf(0x0006, 0x1000, null, null), listOf(it.channel, it.error, it.service, it.type)) }
        assertEquals(TrustResult(txOk = true, rxOk = true), result.await())
        assertEquals(46, mux.receive().info.serviceId)
    }

    @Test fun `svc79 trust succeeds, and a refusal ends it at once`() = linkTest {
        val salt = byteArrayOf(1, 2, 3, 4)
        for (status in listOf(0, 4)) {
            val glasses = PretendGlasses()
            val link = linkTo(glasses)
            val mux = DataXConnection(link, ChannelRegistry())
            mux.startReader(this)
            val result = async { ConstellationTrustExchange(owner.private, owner64, 300, salt).run(mux, link.binding!!) }
            val ours = glasses.hearMessage()
            assertEquals(listOf(0x8002, 79, 1), listOf(ours.channel, ours.service, ours.type))
            val trust = Pb.read(ours.payload)
            assertEquals(listOf(1, 2, 3, 5), trust.keys.toList())
            assertArrayEquals(sha256(sha256(owner64), salt).copyOf(8), trust[1]!!.single() as ByteArray)
            assertTrue(verify(glasses.binding, trust[2]!!.single() as ByteArray))
            assertEquals(300L, trust[3]!!.single())
            assertEquals("acdc-android:8.0.0.0.0", String(trust[5]!!.single() as ByteArray))
            glasses.say(Dx(0x8006, byteArrayOf(1), service = 79, type = 1))
            glasses.hearMessage().let { assertEquals(listOf(0x0006, 0), listOf(it.channel, it.error)) }
            glasses.say(Dx(0x0002, error = status))
            assertEquals(TrustResult(txOk = status == 0, rxOk = true, refusal = status.takeIf { it != 0 }), result.await())
        }
    }

    /** The session up to READY over [glasses], whose verdict on the phone's credential is [verdict]. */
    private suspend fun CoroutineScope.session(glasses: PretendGlasses, verdict: Int, events: Channel<SessionEvent>): GlassesSession {
        val session = GlassesSession(glasses.transport, IdentityTrustExchange(credentials))
        launch { session.events.collect { events.send(it) } }
        session.start(this)
        glasses.shakeHands()
        val trust = glasses.hearMessage()
        glasses.say(Dx(trust.channel and 0x7FFF, error = verdict))
        glasses.say(Dx(0x8006, byteArrayOf(1), service = 36, type = 0x1001))
        assertEquals(0x1000, glasses.hearMessage().error)
        // EndLinkSetup: main link, and two v4 uuids.
        val end = glasses.hearMessage()
        assertEquals(listOf(0x8001, null, 0x1000), listOf(end.channel, end.service, end.type))
        val body = Pb.read(end.payload)
        assertEquals(listOf(1, 2, 3), body.keys.toList()); assertEquals(1L, body[1]!!.single())
        for (n in 2..3) (body[n]!!.single() as ByteArray).let { assertEquals(16, it.size); assertEquals(0x40, it[6].toInt() and 0xF0); assertEquals(0x80, it[8].toInt() and 0xC0) }
        glasses.say(Dx(0x8001, end.payload, type = 0x1000))
        // Accepted with DataX OK: the glasses take any other status as an error.
        glasses.hearMessage().let { assertEquals(listOf(0x0001, 0), listOf(it.channel, it.error)) }
        return session
    }

    @Test fun `the session gets ready and answers what the glasses open`() = linkTest {
        val glasses = PretendGlasses(); val events = Channel<SessionEvent>(Channel.UNLIMITED)
        val session = session(glasses, 0x1000, events)
        for (state in listOf(LinkState.CONNECTING, LinkState.LINK_SETUP, LinkState.TRUST, LinkState.READY)) assertEquals(LinkStateChanged(state), events.receive())
        assertTrue(session.trustResult!!.complete)

        glasses.say(Dx(0x8007, byteArrayOf(1), service = 4, type = 0))
        glasses.hearMessage().let { assertEquals(listOf(0x0007, 0), listOf(it.channel, it.error)) }
        glasses.say(Dx(0x8008, byteArrayOf(1), service = 30, type = 1))
        glasses.hearMessage().let { assertEquals(listOf(0x0008, 0xC001), listOf(it.channel, it.error)) }
        // A continuation names no service: the channel's still counts.
        glasses.say(Dx(0x8009, byteArrayOf(1), service = 46, type = 3), Dx(0x8009, byteArrayOf(2)))
        val data = List(4) { events.receive() as ServiceData }
        assertEquals(listOf(4 to 0, 30 to 1, 46 to 3, 46 to 3), data.map { it.serviceId to it.messageType })
        // svc10413 RequestInfo: an empty ResponseInfo on the mirror, as nothing is incompatible.
        glasses.say(Dx(0x800a, Pb.bytes(1, Pb.int(1, 28) + Pb.int(2, 3)), service = 10413, type = 0))
        glasses.hearMessage().let { assertEquals(listOf(0x000a, null, 1, null), listOf(it.channel, it.service, it.type, it.error)); assertEquals(0, it.payload.size) }
        assertEquals(10413 to 0, (events.receive() as ServiceData).let { it.serviceId to it.messageType })
        session.stop()
        assertEquals(LinkStateChanged(LinkState.DISCONNECTED), events.receive())
    }

    @Test fun `a channel the glasses lost or closed is opened again on the next send`() = linkTest {
        val glasses = PretendGlasses(); val events = Channel<SessionEvent>(Channel.UNLIMITED)
        val session = session(glasses, 0x1000, events)
        suspend fun sendOn31(): Dx {
            session.submit { it.connection!!.sendOnService(31, 7, byteArrayOf(1)) }
            return glasses.hearMessage()
        }
        for (status in listOf(0xC001, 0xC002, 0xC006)) {
            val first = sendOn31()
            assertEquals(31, first.service)
            assertEquals(null, sendOn31().service)
            glasses.say(Dx(DataXConnection.mirror(first.channel), error = status))
            // Their status is read before the next command runs.
            while ((events.receive() as? DataXError)?.errorId != status) Unit
            val again = sendOn31()
            assertEquals(31, again.service); assertNotEquals(first.channel, again.channel)
            glasses.say(Dx(DataXConnection.mirror(again.channel), error = status))
            while ((events.receive() as? DataXError)?.errorId != status) Unit
        }
        session.stop()
    }

    @Test fun `a refused credential is reported and the session goes on`() = linkTest {
        val glasses = PretendGlasses(); val events = Channel<SessionEvent>(Channel.UNLIMITED)
        val began = System.nanoTime()
        val session = session(glasses, 0x1043, events)
        assertTrue("it does not wait out the five seconds", System.nanoTime() - began < 3_000_000_000)
        assertEquals(TrustResult(txOk = false, rxOk = true, refusal = 0x1043), session.trustResult)
        val seen = generateSequence { events.tryReceive().getOrNull() }.toList()
        assertEquals(
            "trust incomplete: the glasses did not accept our credential (status 0x1043) (txOk=false rxOk=true)",
            seen.filterIsInstance<ProtocolError>().single().detail,
        )
        session.stop()
    }
}
