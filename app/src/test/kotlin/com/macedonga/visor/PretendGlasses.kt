package com.macedonga.visor

import com.macedonga.visor.data.glasses.session.SecureLink
import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.data.glasses.transport.TransportClosedException
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.*
import javax.crypto.*
import javax.crypto.spec.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** A DataX message as the glasses see it; null is a tag that was not on the wire. */
class Dx(val channel: Int, val payload: ByteArray = ByteArray(0), val service: Int? = null, val type: Int? = null, val error: Int? = null, val outOfBand: Int? = null) {
    fun encode(): ByteArray {
        val tags = listOfNotNull(service?.let { 1 to it }, type?.let { 2 to it }, error?.let { 3 to it }, outOfBand?.let { 4 to it })
        val length = tags.size * 4 + payload.size
        val out = ByteBuffer.allocate(4 + length).putShort((length or if (tags.isEmpty()) 0 else 0x8000).toShort()).putShort(channel.toShort())
        tags.forEachIndexed { i, (id, value) -> out.put((id or if (i < tags.lastIndex) 0x80 else 0).toByte()).put(0).putShort(value.toShort()) }
        return out.put(payload).array()
    }

    override fun toString() = "ch=%04x svc=%s type=%s error=%s payload=%d".format(channel, service, type, error, payload.size)

    companion object {
        fun lengthOf(b: ByteArray) = 4 + (ByteBuffer.wrap(b).short.toInt() and 0x3FFF)

        fun decode(b: ByteArray): Dx {
            val buf = ByteBuffer.wrap(b)
            var more = buf.short < 0
            val channel = buf.short.toInt() and 0xFFFF
            val tags = HashMap<Int, Int>()
            while (more) {
                val id = buf.get().toInt(); buf.get()
                tags[id and 0x7F] = buf.short.toInt() and 0xFFFF
                more = id < 0
            }
            return Dx(channel, ByteArray(buf.remaining()).also(buf::get), tags[1], tags[2], tags[3], tags[4])
        }
    }
}

/** Protobuf by hand, so the peer does not lean on Wire: varints as Long, the rest as bytes. */
object Pb {
    fun read(b: ByteArray): Map<Int, List<Any>> {
        val out = LinkedHashMap<Int, MutableList<Any>>(); var at = 0
        fun varint(): Long { var v = 0L; var s = 0; while (true) { val x = b[at++].toInt(); v = v or ((x and 0x7F).toLong() shl s); s += 7; if (x >= 0) return v } }
        while (at < b.size) {
            val key = varint().toInt()
            val value: Any = when (key and 7) {
                0 -> varint()
                1 -> b.copyOfRange(at, at + 8).also { at += 8 }
                2 -> varint().toInt().let { n -> b.copyOfRange(at, at + n).also { at += n } }
                5 -> b.copyOfRange(at, at + 4).also { at += 4 }
                else -> error("wire type ${key and 7}")
            }
            out.getOrPut(key ushr 3) { mutableListOf() } += value
        }
        return out
    }

    private fun varint(value: Long) = ByteArrayOutputStream().also { var v = value; while (v and 0x7F.inv() != 0L) { it.write((v.toInt() and 0x7F) or 0x80); v = v ushr 7 }; it.write(v.toInt()) }.toByteArray()
    fun int(field: Int, value: Long) = varint(field * 8L) + varint(value)
    fun bytes(field: Int, value: ByteArray) = varint(field * 8L + 2) + varint(value.size.toLong()) + value
    fun text(field: Int, value: String) = bytes(field, value.toByteArray())
}

fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }

/**
 * The glasses' side of a link, in memory: its own handshake, key schedule and frame cipher out of the JDK and
 * BouncyCastle, none of it the app's. [parameters] null leaves the field out, as some glasses do.
 */
class PretendGlasses(
    private val parameters: Int? = 31,
    private val requestQuirks: Int = 0,
    private val enableQuirks: Int = 0,
    // Wraps on the third frame, so the counter is pinned as unsigned 32-bit.
    private val base: Long = 0xFFFFFFFEL,
) {
    private val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
    private val fromPhone = Channel<ByteArray>(Channel.UNLIMITED)

    /** Every SDU the phone sent, and how often it said the handshake was done. */
    val sent = ArrayList<ByteArray>()
    var handshakesDone = 0

    val transport = object : Transport {
        override suspend fun connect() = Unit
        override suspend fun send(frame: ByteArray) { sent += frame; fromPhone.send(frame) }
        override suspend fun receive(): ByteArray = toPhone.receive()
        override fun close() { toPhone.close(TransportClosedException("closed")) }
        override fun handshakeDone() { handshakesDone++ }
    }

    private val keys = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    private val public64 = (keys.public as ECPublicKey).w.let { fixed(it.affineX) + fixed(it.affineY) }
    private val challenge = random(16)
    private val seed = random(32)
    private val iv = random(16)

    private lateinit var tx: Direction
    private lateinit var rx: Direction
    private var stream = ByteArray(0)

    /** What the phone's trust signature must cover, worked out from this side of the handshake. */
    lateinit var binding: ByteArray

    /** The phone's two opening messages, taken apart. */
    lateinit var request: Dx
    lateinit var enable: Dx

    fun requestMessage() = Dx(
        0x8001, Pb.bytes(1, public64) + Pb.bytes(2, challenge) + Pb.int(3, 0) + field(4) +
            (if (requestQuirks != 0) Pb.int(6, requestQuirks.toLong()) else ByteArray(0)) + Pb.int(7, 16), service = 5, type = 1,
    ).encode()

    fun enableMessage() = Dx(
        0x0001, Pb.bytes(1, public64) + Pb.bytes(2, seed) + Pb.bytes(3, iv) + Pb.int(4, base) + field(5) +
            (if (enableQuirks != 0) Pb.int(6, enableQuirks.toLong()) else ByteArray(0)), type = 2,
    ).encode()

    private fun field(n: Int) = parameters?.let { Pb.int(n, it.toLong()) } ?: ByteArray(0)

    /** Read the phone's two messages and work out the keys. */
    suspend fun hear() {
        request = Dx.decode(fromPhone.receive()); enable = Dx.decode(fromPhone.receive())
        val r = Pb.read(request.payload); val e = Pb.read(enable.payload)
        fun Map<Int, List<Any>>.raw(n: Int) = getValue(n).single() as ByteArray
        val curve = (keys.public as ECPublicKey).params
        val point = e.raw(1).let { ECPoint(BigInteger(1, it.copyOfRange(0, 32)), BigInteger(1, it.copyOfRange(32, 64))) }
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(keys.private); doPhase(KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, curve)), true); generateSecret()
        }
        // Left out of the request it reads 0, so no Multikey.
        val multikey = (parameters ?: 0) and 4 != 0
        tx = Direction(secret, r.raw(2), seed, iv, base.toInt(), multikey, enableQuirks, Cipher.ENCRYPT_MODE)
        rx = Direction(secret, challenge, e.raw(2), e.raw(3), (e.getValue(4).single() as Long).toInt(), multikey, requestQuirks, Cipher.DECRYPT_MODE)
        binding = sha256(sha256(challenge, public64), sha256(e.raw(2), e.raw(1)))
    }

    suspend fun shakeHands() { hear(); give(requestMessage()); give(enableMessage()) }

    /** Hand the phone raw bytes. */
    fun give(sdu: ByteArray) { check(toPhone.trySend(sdu).isSuccess) }

    fun hangUp() = transport.close()

    /** One sealed frame holding [plaintext]. */
    fun seal(plaintext: ByteArray): ByteArray {
        val n = 16 - plaintext.size % 16
        val sealed = tx.cipher.update(plaintext + ByteArray(n) { (0xC0 + n).toByte() })
        val body = byteArrayOf((sealed.size / 16 - 1).toByte()) + sealed
        return byteArrayOf(0x40) + tx.mac(body) + body
    }

    /** Seal [messages] as one stream, cut into frames of at most [cut] bytes. */
    fun say(vararg messages: Dx, cut: Int = 4095) {
        val all = messages.fold(ByteArray(0)) { out, m -> out + m.encode() }
        for (at in all.indices step cut) give(seal(all.copyOfRange(at, minOf(all.size, at + cut))))
    }

    /** The next message the phone sent, its MAC checked. */
    suspend fun hearMessage(): Dx {
        while (stream.size < 4 || stream.size < Dx.lengthOf(stream)) {
            val frame = fromPhone.receive()
            assertEquals("a DATA frame on stream 0", 0x40, frame[0].toInt())
            val body = frame.copyOfRange(9, frame.size)
            assertEquals("the block count", (body[0].toInt() and 0xFF) + 1, (body.size - 1) / 16)
            assertTrue("the phone's MAC", frame.copyOfRange(1, 9).contentEquals(rx.mac(body)))
            val plain = rx.cipher.update(body, 1, body.size - 1)
            // As the glasses read it: a pad when the tail is one, none on aligned data that does not end like one.
            val pad = ((plain.last().toInt() and 0xFF) - 0xC0).takeIf { n -> n in 1..16 && plain.takeLast(n).all { it == plain.last() } } ?: 0
            stream += plain.copyOfRange(0, plain.size - pad)
        }
        val n = Dx.lengthOf(stream)
        return Dx.decode(stream.copyOfRange(0, n)).also { stream = stream.copyOfRange(n, stream.size) }
    }

    private class Direction(secret: ByteArray, nonce: ByteArray, seed: ByteArray, iv: ByteArray, private var seq: Int, multikey: Boolean, private val quirks: Int, mode: Int) {
        private val info = "AirShield".toByteArray().let { if (quirks == 1) it.copyOf(128) + byteArrayOf(32, 0, 0, 0, 0, 1, 0, 0) else it }
        private val aes = hkdf(secret, sha256(nonce, seed))
        private val hmac = if (multikey) hkdf(secret, sha256(seed, nonce, "hmac_derive".toByteArray())) else aes

        // One cipher for the whole direction: CBC runs on from frame to frame.
        val cipher: Cipher = Cipher.getInstance("AES/CBC/NoPadding").apply { init(mode, SecretKeySpec(aes, "AES"), IvParameterSpec(iv)) }

        private fun hkdf(secret: ByteArray, salt: ByteArray) = ByteArray(32).also { out ->
            HKDFBytesGenerator(SHA256Digest()).run { init(HKDFParameters(secret, salt, info)); generateBytes(out, 0, 32) }
        }

        fun mac(body: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(hmac, "HmacSHA256"))
            update(byteArrayOf(2, 2, 0, quirks.toByte()))
            update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(seq++).array())
            doFinal(body).copyOf(8)
        }
    }

    private companion object {
        fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
        fun fixed(v: BigInteger) = v.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
    }
}

/** Run [body] with a bound on every wait, and stop what it left running. */
fun linkTest(body: suspend CoroutineScope.() -> Unit): Unit = runBlocking {
    withTimeout(30_000) { body(); coroutineContext.cancelChildren() }
}

/** A link to [glasses], past the handshake. */
suspend fun linkTo(glasses: PretendGlasses): SecureLink = coroutineScope {
    launch { glasses.shakeHands() }
    SecureLink(glasses.transport).also { it.open() }
}

suspend inline fun <reified T : Throwable> failsWith(crossinline body: suspend () -> Unit): T {
    try { body() } catch (e: Throwable) { if (e is T) return e; throw e }
    throw AssertionError("expected ${T::class.simpleName}")
}
