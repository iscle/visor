package com.macedonga.visor

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.toP256PrivateKey
import com.macedonga.visor.data.glasses.protocol.toP256PublicKey
import com.macedonga.visor.data.identity.ConstellationManifest
import com.macedonga.visor.data.identity.CredentialsException
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.toBundles
import com.macedonga.visor.data.identity.toBundleJson
import com.macedonga.visor.data.identity.devicePublicKey
import com.macedonga.visor.data.identity.keyHint
import com.macedonga.visor.data.identity.keyHintMatches
import com.macedonga.visor.data.identity.path
import com.macedonga.visor.data.identity.rawPublicKey
import com.macedonga.visor.data.identity.pemToPrivateKey
import com.macedonga.visor.data.identity.to32
import com.macedonga.visor.data.proto.meta.identity.IdentityResponse
import com.macedonga.visor.data.proto.meta.identity.SkipChallengeResponse
import com.macedonga.visor.data.proto.meta.identity.StartChangeOwnerRequest
import com.macedonga.visor.data.proto.meta.identity.startChangeOwnerRequest
import java.math.BigInteger
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.junit.Assert.*
import org.junit.Test

/** The identity side's formats: the constellation manifest, opened as the glasses do, keys, hints and the store's JSON. */
class IdentityBytesTest {
    private val constellationManifest = ConstellationManifest()

    private fun pad32(v: BigInteger) = v.toString(16).padStart(64, '0').hexToByteArray()

    /** Private key [k] and its 64-byte public key, worked out by BouncyCastle. */
    private fun pair(k: Long) = CustomNamedCurves.getByName("secp256r1").g.multiply(BigInteger.valueOf(k)).normalize().let {
        (pad32(BigInteger.valueOf(k))).toP256PrivateKey() to pad32(it.affineXCoord.toBigInteger()) + pad32(it.affineYCoord.toBigInteger())
    }

    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    private fun hkdf(ikm: ByteArray, salt: ByteArray) = hmac(hmac(salt, ikm), "AirShield".toByteArray() + 1)
    private fun open(key: ByteArray, sealed: Map<Int, List<Any>>) = Cipher.getInstance("AES/CBC/NoPadding").run {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(sealed.raw(1))); doFinal(sealed.raw(2))
    }
    private fun unpad(b: ByteArray): ByteArray = (b.last().toInt() and 0xFF).minus(0xC0).let { n -> assertTrue(n in 1..16 && b.takeLast(n).all { it == b.last() }); b.copyOf(b.size - n) }
    private fun Map<Int, List<Any>>.raw(n: Int) = getValue(n).single() as ByteArray

    private val authority = pair(11)
    private val glasses = pair(12)
    private val band = pair(13)
    private val app = pair(14)
    private val devices = listOf(
        ConstellationManifest.Device(glasses.second, constellationManifest.vendorData(0x0107), "11:22:33:44:55:66", "AA:BB:CC:DD:EE:FF"),
        ConstellationManifest.Device(band.second, constellationManifest.vendorData(2), "", "01:02:03:04:05:06"),
    )

    @Test
    fun `every peer of a manifest opens it, and reads the lists`() {
        val apps = listOf(ConstellationManifest.App(app.second, "com.example.app"))
        val manifest = constellationManifest.build(authority.first, authority.second, devices, apps, 300, ByteArray(16) { it.toByte() })
        val outer = Pb.read(manifest); val rawBody = outer.raw(3); val body = Pb.read(rawBody)
        val sig = outer.raw(1).also { assertEquals(64, it.size) }
        val der = DERSequence(arrayOf(ASN1Integer(BigInteger(1, sig.copyOf(32))), ASN1Integer(BigInteger(1, sig.copyOfRange(32, 64))))).encoded
        assertTrue("the authority's signature", Signature.getInstance("SHA256withECDSA").run { initVerify(authority.second.toP256PublicKey()); update(rawBody); verify(der) })

        val salt = body.raw(2)
        val contentKeys = listOf(glasses, band, app).mapIndexed { i, peer ->
            val wrap = Pb.read(body.getValue(3)[i] as ByteArray)
            assertArrayEquals("the key's tag", sha256(sha256(peer.second), salt).copyOf(10), wrap.raw(3))
            val secret = KeyAgreement.getInstance("ECDH").run { init(peer.first); doPhase(authority.second.toP256PublicKey(), true); generateSecret() }
            open(hkdf(secret, sha256(salt)), wrap)
        }
        val key = contentKeys[0]
        assertTrue(contentKeys.all { it.contentEquals(key) })
        pin("manifest device list", unpad(open(hkdf(key, sha256(key, sha256(key))), Pb.read(body.raw(5)))))
        pin("manifest app list", unpad(open(key, Pb.read(body.raw(6)))))
        pin("manifest layout", layout(manifest, apps = true))
    }

    @Test
    fun `a manifest without apps has no app list`() {
        val manifest = constellationManifest.build(authority.first, authority.second, devices.take(1), emptyList(), 0, ByteArray(0))
        pin("manifest layout, no apps", layout(manifest, apps = false))
        assertThrows(IllegalArgumentException::class.java) { constellationManifest.build(authority.first, authority.second, emptyList(), emptyList(), 0, ByteArray(0)) }
    }

    /** The manifest with all that is random or sealed blanked out. */
    private fun layout(manifest: ByteArray, apps: Boolean): ByteArray {
        val sized = mapOf("1" to 64, "3.2" to 4, "3.3.1" to 16, "3.3.2" to 32, "3.3.3" to 10, "3.5.1" to 16, "3.5.2" to 0) + if (apps) mapOf("3.6.1" to 16, "3.6.2" to 0) else emptyMap()
        return sized.entries.fold(manifest) { out, (path, size) -> still(out, path) { if (size == 0) it.size % 16 == 0 else it.size == size } }
    }

    @Test
    fun `the manifest's small messages`() {
        pin("manifest authority key", constellationManifest.authorityKey(authority.second))
        assertEquals("01ab0107", constellationManifest.vendorData(0x0107).toHexString())
        val v = constellationManifest.version(Pb.int(1, 300) + Pb.bytes(2, byteArrayOf(1, 2, 3, 4)))
        assertEquals(300, v.version); assertEquals("01020304", v.salt.toHexString())
        assertArrayEquals(sha256(sha256(app.second), byteArrayOf(9)), constellationManifest.keyTag(app.second, byteArrayOf(9)))
        fun sizes(n: Int) = constellationManifest.chunks(ByteArray(n)).map { (type, piece) -> type to piece.size }
        assertEquals(listOf(4126 to 1024), sizes(1024))
        assertEquals(listOf(4122 to 1024, 4126 to 1), sizes(1025))
        val whole = ByteArray(3000) { it.toByte() }
        assertArrayEquals(whole, constellationManifest.chunks(whole).fold(ByteArray(0)) { out, (_, piece) -> out + piece })
        pin("receipt", startChangeOwnerRequest { pendingReceiptSignature = byteArrayOf(1, 2).toByteString(); pendingReceipt = "{}" }.toByteArray())
    }

    @Test
    fun `what the glasses say in a change of owner`() {
        val identity = IdentityResponse.parseFrom(Pb.bytes(1, byteArrayOf(0x30, 1)) + Pb.text(2, "S1") + Pb.bytes(3, byteArrayOf(5)) + Pb.int(4, 1) + Pb.bytes(5, byteArrayOf(6)))
        assertEquals(listOf("3001", "05", "06"), listOf(identity.certificate, identity.registrationChallengeRequestPackageBytes, identity.secondaryCertificate).map { it.toByteArray().toHexString() })
        assertEquals("S1", identity.serial)
        // Glasses Meta never registered (#118).
        IdentityResponse.parseFrom(Pb.bytes(3, byteArrayOf(5))).let { assertTrue(it.certificate.isEmpty); assertEquals(1, it.registrationChallengeRequestPackage.length) }
        assertEquals("0708", SkipChallengeResponse.parseFrom(Pb.bytes(1, byteArrayOf(7, 8))).pendingOwnershipChangeNonce.toByteArray().toHexString())
        // Meta gets the glasses' receipt back as it was, whatever order it is in.
        val receipt = StartChangeOwnerRequest.parseFrom(Pb.text(2, """{"b":1, "a":2}""") + Pb.bytes(1, byteArrayOf(9)))
        assertEquals("""{"b":1, "a":2}""", receipt.pendingReceipt); assertEquals("09", receipt.pendingReceiptSignature.toByteArray().toHexString())
    }

    @Test
    fun `a coordinate with a leading zero keeps its 32 bytes`() {
        val g = CustomNamedCurves.getByName("secp256r1").g
        val small = BigInteger.ONE.shiftLeft(248)
        fun first(short: (BigInteger, BigInteger) -> Boolean) = (1L..5000).first { k -> g.multiply(BigInteger.valueOf(k)).normalize().let { short(it.affineXCoord.toBigInteger(), it.affineYCoord.toBigInteger()) } }
        for (k in listOf(1L, first { x, _ -> x < small }, first { _, y -> y < small })) {
            val raw = pair(k).second
            val der = raw.toP256PublicKey().encoded
            assertArrayEquals("$k", raw, der.rawPublicKey())
            assertArrayEquals(raw, (byteArrayOf(4) + raw).rawPublicKey())
            assertArrayEquals(raw, raw.rawPublicKey())
        }
        assertNull(ByteArray(10).rawPublicKey())
        assertEquals("ff".repeat(32), BigInteger.ONE.shiftLeft(256).dec().to32().toHexString())
        assertEquals("00".repeat(32), BigInteger.ZERO.to32().toHexString())
        assertThrows(CredentialsException::class.java) { BigInteger.ONE.shiftLeft(256).to32() }
    }

    @Test
    fun `a key hint's salt says its own length`() {
        val key = app.second
        repeat(20) {
            val hint = key.keyHint()
            assertEquals(12, hint.size); assertEquals("the length of the salt, less one", 3, hint[0].toInt() shr 4)
            assertArrayEquals(sha256(sha256(key), hint.copyOf(4)).copyOf(8), hint.copyOfRange(4, 12))
            assertTrue(hint.keyHintMatches(key)); assertFalse(hint.keyHintMatches(band.second))
        }
        for (first in listOf(0x10, 0x5a, 0xf0)) {
            val salt = ByteArray((first shr 4) + 1) { (first + it).toByte() }
            assertTrue("$first", (salt + sha256(sha256(key), salt).copyOf(8)).keyHintMatches(key))
            assertFalse("a salt and no hash", salt.keyHintMatches(key))
        }
        assertFalse(ByteArray(0).keyHintMatches(key)); assertFalse(key.keyHint().keyHintMatches(key.copyOf(63)))
    }

    @Test
    fun `a SEC1 owner key is read, short scalars too, and anything else refused`() {
        fun der(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte(), body.size.toByte()) + body
        fun read(der: ByteArray) = ("-----BEGIN EC PRIVATE KEY-----\n${java.util.Base64.getMimeEncoder().encodeToString(der)}\n-----END EC PRIVATE KEY-----\n".toByteArray()).pemToPrivateKey() as ECPrivateKey
        fun sec1(scalar: ByteArray) = der(0x30, der(2, byteArrayOf(1)) + der(4, scalar))
        for (size in listOf(32, 31, 33)) {
            val scalar = ByteArray(size) { if (it == 0 && size == 33) 0 else (it + 1).toByte() }
            assertEquals("$size", BigInteger(1, scalar), read(sec1(scalar)).s)
        }
        val bad = listOf(
            ByteArray(0), byteArrayOf(0x30), sec1(ByteArray(33) { 1 }), der(0x30, ByteArray(0)), der(0x30, der(2, byteArrayOf(1))),
            der(0x30, der(2, byteArrayOf(1)) + der(2, byteArrayOf(5))), der(4, byteArrayOf(1)), sec1(ByteArray(32) { 1 }).copyOf(20),
        )
        for (b in bad) assertThrows(b.toHexString(), CredentialsException::class.java) { read(b) }
    }

    private val bundle = IdentityBundle("PEM".toByteArray(), "AA:BB", "S1", "2026-10-05T01:02:03Z", "change-owner", "active", byteArrayOf(1, 2, 3))

    @Test
    fun `the store's JSON names`() {
        assertEquals(
            """[{"private_key_pem":"UEVN","glasses_address":"AA:BB","serial":"S1","created_at":"2026-10-05T01:02:03Z","provenance":"change-owner","state":"active","device_public_key":"AQID"}]""",
            listOf(bundle).toBundleJson(),
        )
        assertFalse("a missing key is left out", "device_public_key" in (listOf(bundle.copy(devicePublicKey = null))).toBundleJson())
        assertEquals("[]", emptyList<IdentityBundle>().toBundleJson())
    }

    @Test
    fun `the store reads its JSON, unknown names and a missing device key too`() {
        for (b in listOf(bundle, bundle.copy(devicePublicKey = null))) {
            val back = (listOf(b, b).toBundleJson()).toBundles().also { assertEquals(2, it.size) }[1]
            assertArrayEquals(b.privateKeyPem, back.privateKeyPem); assertArrayEquals(b.devicePublicKey, back.devicePublicKey)
            assertEquals(listOf(b.glassesAddress, b.serial, b.createdAt, b.provenance, b.state), listOf(back.glassesAddress, back.serial, back.createdAt, back.provenance, back.state))
        }
        assertEquals("S1", (listOf(bundle).toBundleJson().replace("[{", """[{"new":{"a":[1]},""")).toBundles().single().serial)
        assertThrows(Exception::class.java) { ("""[{"serial":"S1"}]""").toBundles() }
    }
}
