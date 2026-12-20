package com.macedonga.visor.data.identity

import com.macedonga.visor.data.glasses.protocol.Ecdh
import com.macedonga.visor.domain.util.Wire
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The glasses' constellation manifest: the peers they trust, signed by an authority key the phone installs. Built as
 * Meta's own ManifestBuilder writes it (its output from the DAT SDK 1.0.1 checked against this layout, 2026-11-08):
 * ConstellationSignedContent {1 signature, 2 0, 3 body}; body {1 version, 2 a 4-byte key salt, 3 the content key
 * wrapped for each device and then each app, 4 a public key, 5 the device list, sealed with a key derived from the
 * content key, 6 the app list, sealed with the content key itself}.
 *
 * The glasses open their wrap with ECDH of their own key and the authority key that SetManifestAuthorityKey installed
 * (research notes/20), so every wrap is made with the authority key, never a fresh one. Field 4 carries the authority's
 * public key too. A wrap the glasses cannot open fails their loadDevices, and svc79 then refuses every app with
 * status 1.
 */
object ConstellationManifest {
    /** svc10, the link manager, carries the install. */
    const val SERVICE = 10
    const val GET_VERSION = 4144
    const val VERSION_INFO = 4145
    const val SET_AUTHORITY_KEY = 4127
    const val FILE_DATA = 4122
    const val FILE_COMPLETE = 4126
    private const val CHUNK = 1024

    /** A device: its receipt key (64 raw bytes), vendor data (see [vendorData]) and Bluetooth addresses. */
    class Device(val publicKey: ByteArray, val vendorData: ByteArray, val btcAddress: String, val bleAddress: String)

    /** An app: its key and its package, which the glasses name its link's App scope by. */
    class App(val publicKey: ByteArray, val bundleId: String)

    /** The manifest the glasses hold: GET_VERSION's answer {1 version, 2 key salt}. */
    class Version(val version: Long, val salt: ByteArray)

    fun version(payload: ByteArray): Version = Wire.parse(payload).let { Version(it.varint(1), it.bytes(2)) }

    /** Vendor data as the Meta app writes it: 0x01 0xAB, then the product id, big endian. */
    fun vendorData(product: Int): ByteArray = byteArrayOf(1, 0xAB.toByte(), (product shr 8).toByte(), product.toByte())

    /** SHA256(SHA256(key) ‖ salt): a peer's tag. A key wrap keeps 10 bytes of it, an EnableTrust 8. */
    fun keyTag(publicKey: ByteArray, salt: ByteArray): ByteArray = sha(sha(publicKey), salt)

    /** The signed manifest for [devices] and [apps], at [version], with a fresh salt and content key. */
    fun build(authority: PrivateKey, authorityPublic: ByteArray, devices: List<Device>, apps: List<App>, version: Long, groupId: ByteArray): ByteArray {
        require(devices.isNotEmpty()) { "a manifest needs the glasses among its devices" }
        val random = SecureRandom()
        val salt = ByteArray(4).also(random::nextBytes)
        val contentKey = ByteArray(32).also(random::nextBytes)
        val listKey = hkdf(contentKey, sha(contentKey, sha(contentKey)))

        fun wrap(publicKey: ByteArray): ByteArray {
            val key = hkdf(Ecdh.computeSharedSecret(authority, publicKey), sha(salt))
            val iv = ByteArray(16).also(random::nextBytes)
            return Wire.message {
                bytes(1, iv)
                bytes(2, aes(key, iv, contentKey))
                bytes(3, keyTag(publicKey, salt).copyOf(10))
            }
        }

        fun sealed(key: ByteArray, list: ByteArray): ByteArray {
            val iv = ByteArray(16).also(random::nextBytes)
            return Wire.message { bytes(1, iv); bytes(2, aes(key, iv, pad(list))) }
        }

        val deviceList = Wire.message {
            for (d in devices) message(1) {
                bytes(1, publicKeyMessage(d.publicKey))
                bytes(2, d.vendorData)
                if (d.btcAddress.isNotEmpty()) string(4, d.btcAddress)
                string(5, d.bleAddress)
            }
            bytes(2, groupId)
        }
        val appList = Wire.message {
            for (a in apps) message(1) {
                bytes(1, publicKeyMessage(a.publicKey))
                string(3, a.bundleId)
            }
        }

        val body = Wire.message {
            varint(1, version)
            bytes(2, salt)
            for (d in devices) bytes(3, wrap(d.publicKey))
            for (a in apps) bytes(3, wrap(a.publicKey))
            bytes(4, publicKeyMessage(authorityPublic))
            bytes(5, sealed(listKey, deviceList))
            if (apps.isNotEmpty()) bytes(6, sealed(contentKey, appList))
        }
        return Wire.message { bytes(1, signDigest(authority, sha(body))); varint(2, 0); bytes(3, body) }
    }

    /** SetManifestAuthorityKey {1 the authority's 64-byte public key}. Installing it clears the glasses' manifest. */
    fun authorityKey(publicKey: ByteArray): ByteArray = Wire.message { bytes(1, publicKey) }

    /** The manifest in 1024-byte pieces, each with its message type: data, and the last one complete. */
    fun chunks(manifest: ByteArray): List<Pair<Int, ByteArray>> {
        val pieces = manifest.toList().chunked(CHUNK).map { it.toByteArray() }
        return pieces.mapIndexed { i, piece -> (if (i == pieces.lastIndex) FILE_COMPLETE else FILE_DATA) to piece }
    }

    // ConstellationManifest.PublicKey {1 key, 2 curve: secp256r1 is 0}.
    private fun publicKeyMessage(raw: ByteArray) = Wire.message { bytes(1, raw); varint(2, 0) }

    // AirShield's padding: PKCS#7 lengths with the top two bits of each pad byte set.
    private fun pad(data: ByteArray): ByteArray {
        val n = 16 - data.size % 16
        return data + ByteArray(n) { (n or 0xC0).toByte() }
    }

    private fun aes(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(data)
        }

    // HKDF-SHA256 to 32 bytes with AirShield's info, which its HKDF puts in when the caller gives none.
    private fun hkdf(ikm: ByteArray, salt: ByteArray): ByteArray {
        val prk = hmac(salt, ikm)
        return hmac(prk, "AirShield".encodeToByteArray() + byteArrayOf(1))
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private fun sha(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        parts.forEach(::update)
        digest()
    }
}
