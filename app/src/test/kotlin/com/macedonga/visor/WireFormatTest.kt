package com.macedonga.visor

import com.macedonga.visor.data.glasses.protocol.*
import com.macedonga.visor.data.glasses.session.*
import com.macedonga.visor.data.identity.*
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.math.BigInteger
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
        val m = Header.parse(hex("80 0a 80 02  81 00 00 1a  02 00 00 03  aa bb").let { it[0] = (0x80).toByte(); it })
        assertEquals(14, m.wireTotal)
        assertEquals(0x8002, m.channelId)
    }

    @Test fun `key schedule equals RFC 5869 from BouncyCastle`() {
        val secret = rnd(32); val nonce = rnd(16); val seed = rnd(32); val iv = rnd(16)
        val k = Kdf.deriveDirectionKeys(secret, nonce, seed, iv)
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
        for (n in listOf(1, 15, 16, 17, 900)) { val p = rnd(n); assertArrayEquals(p, AirShieldCipher.stripPad(rx.unseal(tx.seal(p)))) }
        val bad = tx.seal(rnd(20)); bad[12] = (bad[12] + 1).toByte()
        assertThrows(AuthenticationException::class.java) { rx.unseal(bad) }
    }

    @Test fun `end link setup refuses uuids that are not v4`() {
        val ok = ByteArray(16).also { it[6] = 0x40; it[8] = 0x80.toByte() }
        EndLinkSetup.encode(EndLinkSetup.MAIN, ok, ok)
        val bad = ok.copyOf().also { it[6] = 0x10 }
        assertThrows(IllegalArgumentException::class.java) { EndLinkSetup.encode(EndLinkSetup.MAIN, bad, ok) }
        assertThrows(IllegalArgumentException::class.java) { EndLinkSetup.encode(EndLinkSetup.MAIN, ok, ok.copyOf().also { it[8] = 0x00 }) }
    }

    @Test fun `registry keeps the two sides apart by the high bit`() {
        val r = ChannelRegistry()
        val c = r.nextLocalChannel(); assertEquals(0x8002, c)
        r.bindLocal(c, 31); r.bindInbound(0x8002, 46)
        assertEquals(31, r.serviceForInbound(0x0002)); assertEquals(46, r.serviceForInbound(0x8002))
    }

    @Test fun `key hint says its salt length`() = repeat(200) {
        val key = rnd(64); val h = keyHint(key)
        assertEquals(3, (h[0].toInt() and 0xF0) shr 4); assertEquals(12, h.size); assertTrue(keyHintMatches(h, key))
    }

    @Test fun `trust signature is raw, low s, over the digest itself`() {
        val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        val half = (pair.public as ECPublicKey).params.order.shiftRight(1)
        repeat(300) {
            val digest = rnd(32); val sig = signDigest(pair.private, digest)
            assertEquals(64, sig.size); assertTrue(BigInteger(1, sig.copyOfRange(32, 64)) <= half)
            assertTrue(Signature.getInstance("NONEwithECDSAinP1363Format").run { initVerify(pair.public); update(digest); verify(sig) })
        }
    }
}
