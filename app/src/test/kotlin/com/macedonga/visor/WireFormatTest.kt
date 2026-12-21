package com.macedonga.visor

import com.macedonga.visor.data.glasses.protocol.FrameCrypto
import com.macedonga.visor.data.glasses.protocol.AuthenticationException
import com.macedonga.visor.data.glasses.protocol.MessageInfo
import com.macedonga.visor.data.glasses.protocol.SessionKeys
import com.macedonga.visor.data.glasses.protocol.toEndLinkSetup
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.transport.SduStream
import com.macedonga.visor.data.identity.keyHint
import com.macedonga.visor.data.identity.keyHintMatches
import com.macedonga.visor.data.identity.signDigest
import com.macedonga.visor.data.proto.oculus.atc.EndLinkSetup
import java.math.BigInteger
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.junit.Assert.*
import org.junit.Test

class WireFormatTest {
    private fun hex(s: String) = s.filterNot { it == ' ' }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun rnd(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

    @Test fun `total is four plus length, extension included`() {
        // ext bit set, length 10, channel 8002; tag 1 (more) = 26, tag 2 = 3; two bytes of data
        val m = MessageInfo.parse(hex("80 0a 80 02  81 00 00 1a  02 00 00 03  aa bb").let { it[0] = (0x80).toByte(); it })
        assertEquals(14, m.wireTotal)
        assertEquals(0x8002, m.channelId)
    }

    @Test fun `key schedule equals RFC 5869 from BouncyCastle`() {
        val secret = rnd(32); val nonce = rnd(16); val seed = rnd(32); val iv = rnd(16)
        val k = SessionKeys.deriveDirectionKeys(secret, nonce, seed, iv)
        fun hkdf(salt: ByteArray) = ByteArray(32).also { out ->
            HKDFBytesGenerator(SHA256Digest()).run { init(HKDFParameters(secret, salt, "AirShield".toByteArray())); generateBytes(out, 0, 32) }
        }
        val sha = { a: ByteArray -> MessageDigest.getInstance("SHA-256").digest(a) }
        assertArrayEquals(hkdf(sha(nonce + seed)), k.aesKey)
        assertArrayEquals(hkdf(sha(seed + nonce + "hmac_derive".toByteArray())), k.hmacKey)
    }

    @Test fun `frames open in order, tampered ones do not`() {
        val keys = SessionKeys(rnd(32), rnd(32), rnd(16))
        val tx = FrameCrypto(keys); val rx = FrameCrypto(keys)
        // Aligned data goes unpadded, so it must not end like a pad: SecureLink splits off such a last byte.
        for (n in listOf(1, 15, 16, 17, 900)) { val p = rnd(n).also { it[it.size - 1] = 7 }; assertArrayEquals(p, FrameCrypto.stripPad(rx.unseal(tx.seal(p)))) }
        val bad = tx.seal(rnd(20)); bad[12] = (bad[12] + 1).toByte()
        assertThrows(AuthenticationException::class.java) { rx.unseal(bad) }
    }

    @Test fun `aligned data gets no pad, and a tail like one is noticed`() {
        assertEquals(16, FrameCrypto.pad(ByteArray(16) { 1 }).size)
        assertEquals(32, FrameCrypto.pad(ByteArray(17) { 1 }).size)
        // Empty data would be a whole block of 0xD0.
        assertThrows(IllegalArgumentException::class.java) { FrameCrypto.pad(ByteArray(0)) }
        assertTrue(FrameCrypto.endsLikePad(ByteArray(15) { 1 } + 0xC1.toByte()))
        assertFalse(FrameCrypto.endsLikePad(ByteArray(16) { 1 }))
        assertFalse(FrameCrypto.endsLikePad(ByteArray(15) { 1 } + 0xC1.toByte() + 1))
    }

    @Test fun `end link setup refuses uuids that are not v4`() {
        val ok = ByteArray(16).also { it[6] = 0x40; it[8] = 0x80.toByte() }
        EndLinkSetup.State.MAIN.toEndLinkSetup(ok, ok)
        val bad = ok.copyOf().also { it[6] = 0x10 }
        assertThrows(IllegalArgumentException::class.java) { EndLinkSetup.State.MAIN.toEndLinkSetup(bad, ok) }
        assertThrows(IllegalArgumentException::class.java) { EndLinkSetup.State.MAIN.toEndLinkSetup(ok, ok.copyOf().also { it[8] = 0x00 }) }
    }

    @Test fun `registry keeps the two sides apart by the high bit`() {
        val r = ChannelRegistry()
        val c = r.nextLocalChannel(); assertEquals(0x8002, c)
        r.bindLocal(c, 31); r.bindInbound(0x8002, 46)
        assertEquals(31, r.serviceForInbound(0x0002)); assertEquals(46, r.serviceForInbound(0x8002))
    }

    @Test fun `key hint says its salt length`() = repeat(200) {
        val key = rnd(64); val h = key.keyHint()
        assertEquals(3, (h[0].toInt() and 0xF0) shr 4); assertEquals(12, h.size); assertTrue(h.keyHintMatches(key))
    }

    @Test fun `trust signature is raw, low s, over the digest itself`() {
        val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        val half = (pair.public as ECPublicKey).params.order.shiftRight(1)
        repeat(300) {
            val digest = rnd(32); val sig = pair.private.signDigest(digest)
            assertEquals(64, sig.size); assertTrue(BigInteger(1, sig.copyOfRange(32, 64)) <= half)
            assertTrue(Signature.getInstance("NONEwithECDSAinP1363Format").run { initVerify(pair.public); update(digest); verify(sig) })
        }
    }

    @Test fun `only the opening frame carries service and type`() {
        assertArrayEquals(hex("80 0a 80 02  81 00 00 1a  02 00 00 03"), MessageInfo.header(0x8002, 2, serviceId = 26, messageType = 3))
        assertArrayEquals(hex("00 02 80 02"), MessageInfo.header(0x8002, 2))
        MessageInfo.parse(hex("80 0a 80 02  81 00 00 1a  02 00 00 03  aa bb")).let { assertEquals(26, it.serviceId); assertEquals(3, it.messageType); assertEquals(12, it.headerLen) }
        MessageInfo.parse(hex("00 02 80 02  aa bb")).let { assertEquals(0, it.serviceId); assertEquals(0, it.messageType); assertEquals(4, it.headerLen); assertFalse(it.flags.setType) }
    }

    @Test fun `status and close frames`() {
        assertArrayEquals(hex("80 04 00 05  03 00 c0 01"), MessageInfo.header(5, 0, errorId = 0xC001))
        MessageInfo.parse(hex("80 04 00 05  03 00 00 00")).let { assertTrue(it.flags.hasError); assertEquals(0, it.errorId); assertFalse(it.flags.isClosed) }
        assertTrue(MessageInfo.parse(hex("80 04 00 05  01 00 00 00")).flags.isClosed)
        // Tag 4 is an out-of-band type, not a close.
        MessageInfo.parse(hex("80 04 00 05  04 00 00 07")).let {
            assertFalse(it.flags.isClosed); assertTrue(it.flags.isOutOfBand); assertFalse(it.flags.setType); assertEquals(7, it.messageType)
        }
        assertEquals(4 + 16383, MessageInfo.header(5, 16383).size + 16383)
        assertThrows(IllegalArgumentException::class.java) { MessageInfo.header(5, 16380, messageType = 1) }
    }

    @Test fun `mirror clears the originator bit, own flips it`() {
        assertEquals(listOf(0x0005, 0x0005), listOf(0x8005, 0x0005).map(DataXConnection::mirror))
        assertEquals(listOf(0x0005, 0x8005), listOf(0x8005, 0x0005).map(DataXConnection::own))
        assertEquals(listOf(true, false), listOf(0x8005, 0x0005).map(DataXConnection::hasOriginatorBit))
    }

    @Test fun `key schedule without Multikey and with quirks`() {
        val secret = rnd(32); val nonce = rnd(16); val seed = rnd(32); val iv = rnd(16)
        fun hkdf(salt: ByteArray, info: ByteArray) = ByteArray(32).also { out ->
            HKDFBytesGenerator(SHA256Digest()).run { init(HKDFParameters(secret, salt, info)); generateBytes(out, 0, 32) }
        }
        val plain = "AirShield".toByteArray()
        val qcs7 = plain + ByteArray(119) + hex("20 00 00 00 00 01 00 00")
        val aesSalt = sha256(nonce, seed); val macSalt = sha256(seed, nonce, "hmac_derive".toByteArray())
        for ((quirks, info) in listOf(0 to plain, 1 to qcs7, 2 to plain)) {
            val one = SessionKeys.deriveDirectionKeys(secret, nonce, seed, iv, multikey = false, quirks = quirks)
            assertArrayEquals(hkdf(aesSalt, info), one.aesKey); assertArrayEquals(one.aesKey, one.hmacKey); assertArrayEquals(iv, one.iv)
            val two = SessionKeys.deriveDirectionKeys(secret, nonce, seed, iv, quirks = quirks)
            assertArrayEquals(one.aesKey, two.aesKey); assertArrayEquals(hkdf(macSalt, info), two.hmacKey)
        }
    }

    @Test fun `the MAC covers 02 02 00, the quirks, the counter, the block count and the ciphertext`() {
        val keys = SessionKeys(rnd(32), rnd(32), rnd(16))
        val body = FrameCrypto(keys, initSeq = 0x01020304, quirks = 1).seal(rnd(20))
        assertEquals(8 + 1 + 32, body.size); assertEquals(1, body[8].toInt())
        val mac = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(keys.hmacKey, "HmacSHA256")); doFinal(hex("02 02 00 01  04 03 02 01") + body.copyOfRange(8, body.size)) }
        assertArrayEquals(mac.copyOf(8), body.copyOf(8))
    }

    @Test fun `how long a frame is, from its head`() {
        assertEquals(4 + 0x0102, SduStream.length(hex("81 02")))
        assertEquals(2, SduStream.length(hex("80 01"), encrypted = true))
        assertNull(SduStream.length(hex("80 80"), encrypted = true))
        assertEquals(5 + 0x0102, SduStream.length(hex("80 80 01 02 00"), encrypted = true))
        assertEquals(3 + 0x10, SduStream.length(hex("03 10")))
        assertNull(SduStream.length(hex("40 00")))
        assertEquals(10 + 16 * 3, SduStream.length(hex("40 0000000000000000 02")))
    }
}
