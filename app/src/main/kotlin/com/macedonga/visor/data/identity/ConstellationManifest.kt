package com.macedonga.visor.data.identity

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.Ecdh
import com.macedonga.visor.data.proto.constellation.ManifestVersion
import com.macedonga.visor.data.proto.constellation.Sealed
import com.macedonga.visor.data.proto.constellation.WrappedKey
import com.macedonga.visor.data.proto.constellation.app
import com.macedonga.visor.data.proto.constellation.appList
import com.macedonga.visor.data.proto.constellation.constellationManifestBody
import com.macedonga.visor.data.proto.constellation.constellationSignedContent
import com.macedonga.visor.data.proto.constellation.device
import com.macedonga.visor.data.proto.constellation.deviceList
import com.macedonga.visor.data.proto.constellation.publicKey
import com.macedonga.visor.data.proto.constellation.sealed
import com.macedonga.visor.data.proto.constellation.setManifestAuthorityKey
import com.macedonga.visor.data.proto.constellation.wrappedKey
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The glasses' constellation manifest: the peers they trust, signed by an authority key the phone installs. Built as
 * Meta's own ManifestBuilder writes it (its output from the DAT SDK 1.0.1 checked against constellation_manifest.proto,
 * 2026-11-08).
 *
 * The glasses open their wrap with ECDH of their own key and the authority key that SetManifestAuthorityKey installed
 * (research notes/20), so every wrap is made with the authority key, never a fresh one. The body carries its
 * public half too. A wrap the glasses cannot open fails their loadDevices, and svc79 then refuses every app with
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

    /** The manifest the glasses hold: GET_VERSION's answer. */
    class Version(val version: Long, val salt: ByteArray)

    fun version(payload: ByteArray): Version = ManifestVersion.parseFrom(payload).let { Version(it.version, it.keySalt.toByteArray()) }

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

        fun wrap(publicKey: ByteArray): WrappedKey {
            val wrapKey = hkdf(Ecdh.computeSharedSecret(authority, publicKey), sha(salt))
            val iv = ByteArray(16).also(random::nextBytes)
            return wrappedKey {
                this.iv = iv.toByteString()
                key = aes(wrapKey, iv, contentKey).toByteString()
                keyTag = keyTag(publicKey, salt).copyOf(10).toByteString()
            }
        }

        fun seal(key: ByteArray, list: ByteArray): Sealed {
            val iv = ByteArray(16).also(random::nextBytes)
            return sealed {
                this.iv = iv.toByteString()
                data = aes(key, iv, pad(list)).toByteString()
            }
        }

        val deviceEntries = deviceList {
            for (d in devices) this.devices += device {
                publicKey = keyMessage(d.publicKey)
                vendorData = d.vendorData.toByteString()
                if (d.btcAddress.isNotEmpty()) btcAddress = d.btcAddress
                bleAddress = d.bleAddress
            }
            this.groupId = groupId.toByteString()
        }
        val appEntries = appList {
            for (a in apps) this.apps += app {
                publicKey = keyMessage(a.publicKey)
                bundleId = a.bundleId
            }
        }

        // Encoded once: the signature covers these very bytes.
        val signed = constellationManifestBody {
            this.version = version
            keySalt = salt.toByteString()
            for (d in devices) contentKeys += wrap(d.publicKey)
            for (a in apps) contentKeys += wrap(a.publicKey)
            this.authority = keyMessage(authorityPublic)
            deviceList = seal(listKey, deviceEntries.toByteArray())
            if (apps.isNotEmpty()) appList = seal(contentKey, appEntries.toByteArray())
        }.toByteArray()
        return constellationSignedContent {
            signature = signDigest(authority, sha(signed)).toByteString()
            unknown2 = 0
            body = signed.toByteString()
        }.toByteArray()
    }

    /** SetManifestAuthorityKey. Installing it clears the glasses' manifest. */
    fun authorityKey(publicKey: ByteArray): ByteArray = setManifestAuthorityKey { this.publicKey = publicKey.toByteString() }.toByteArray()

    /** The manifest in 1024-byte pieces, each with its message type: data, and the last one complete. */
    fun chunks(manifest: ByteArray): List<Pair<Int, ByteArray>> {
        val pieces = manifest.toList().chunked(CHUNK).map { it.toByteArray() }
        return pieces.mapIndexed { i, piece -> (if (i == pieces.lastIndex) FILE_COMPLETE else FILE_DATA) to piece }
    }

    private fun keyMessage(raw: ByteArray) = publicKey {
        key = raw.toByteString()
        curve = 0
    }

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
