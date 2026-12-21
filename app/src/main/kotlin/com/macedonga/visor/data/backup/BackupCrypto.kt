package com.macedonga.visor.data.backup

import javax.inject.Inject
import com.macedonga.visor.domain.model.backup.InvalidBackupException
import com.macedonga.visor.domain.model.backup.MIN_PASSPHRASE_LENGTH
import com.macedonga.visor.domain.model.backup.WrongPassphraseException
import com.macedonga.visor.domain.util.IntField
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.TextField
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Passphrase-based encryption for backups that carry keys and credentials.
 * Uses PBKDF2-HMAC-SHA256 (600,000 iterations) and AES-256-GCM with the envelope parameters bound as AAD.
 */
class BackupCrypto @Inject constructor() {
    companion object {
        private const val VERSION = 1
        private const val KDF = "PBKDF2WithHmacSHA256"
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val ITERATIONS = 600_000
        private const val MIN_ITERATIONS = 10_000
        private const val MAX_ITERATIONS = 5_000_000
        private const val KEY_BITS = 256
        private const val SALT_BYTES = 16
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8

        private val random = SecureRandom()
    }

    fun isEncrypted(json: JsonObject): Boolean =
        VisorJson.decodeFromJsonElement<Envelope>(json).encrypted

    fun encrypt(payload: JsonObject, passphrase: CharArray): JsonObject {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) { "passphrase too short" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val ivB64 = Base64.getEncoder().encodeToString(iv)
        val keyBytes = deriveKey(passphrase, salt, ITERATIONS)
        val plaintext = payload.toString().toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            cipher.updateAAD(aad(KDF, ITERATIONS, saltB64))
            val ciphertext = cipher.doFinal(plaintext)
            val saved = (payload["saved"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            VisorJson.encodeToJsonElement(
                Envelope(
                    VERSION,
                    true,
                    saved,
                    KDF,
                    ITERATIONS,
                    saltB64,
                    CIPHER,
                    ivB64,
                    Base64.getEncoder().encodeToString(ciphertext)
                )
            ).jsonObject
        } finally {
            keyBytes.fill(0)
            plaintext.fill(0)
        }
    }

    fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject {
        val file = VisorJson.decodeFromJsonElement<Envelope>(envelope)
        if (!file.encrypted) throw InvalidBackupException("backup is not encrypted")
        val version = file.visor ?: -1
        if (version != VERSION) throw InvalidBackupException("unsupported backup version: $version")
        val kdf = file.kdf
        val cipherName = file.cipher
        val iterations = file.iterations ?: -1
        if (kdf != KDF) throw InvalidBackupException("unsupported KDF: $kdf")
        if (cipherName != CIPHER) throw InvalidBackupException("unsupported cipher: $cipherName")
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw InvalidBackupException("invalid KDF iterations: $iterations")

        val salt = decodeBase64(file.salt, "salt")
        val iv = decodeBase64(file.iv, "iv")
        val ciphertext = decodeBase64(file.ciphertext, "ciphertext")
        if (salt.size != SALT_BYTES) throw InvalidBackupException("invalid salt length")
        if (iv.size != IV_BYTES) throw InvalidBackupException("invalid IV length")
        if (ciphertext.size <= TAG_BYTES) throw InvalidBackupException("invalid ciphertext length")

        val keyBytes = deriveKey(passphrase, salt, iterations)
        var plaintext: ByteArray? = null
        return try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            cipher.updateAAD(aad(kdf, iterations, file.salt))
            plaintext = cipher.doFinal(ciphertext)
            val parsed = VisorJson.decodeFromString<JsonObject>(String(plaintext, Charsets.UTF_8))
            if ("visor" !in parsed) throw InvalidBackupException("decrypted payload is not a Visor backup")
            parsed
        } catch (error: AEADBadTagException) {
            throw WrongPassphraseException(error)
        } catch (error: GeneralSecurityException) {
            throw WrongPassphraseException(error)
        } catch (error: SerializationException) {
            throw InvalidBackupException("decrypted payload is not valid JSON", error)
        } finally {
            keyBytes.fill(0)
            plaintext?.fill(0)
        }
    }

    @Serializable
    private class Envelope(
        val visor: IntField = null,
        @Serializable(LooseBoolean::class) val encrypted: Boolean = false,
        @Serializable(LooseString::class) val saved: String = "",
        val kdf: TextField = "",
        val iterations: IntField = null,
        @Serializable(LooseString::class) val salt: String = "",
        val cipher: TextField = "",
        @Serializable(LooseString::class) val iv: String = "",
        @Serializable(LooseString::class) val ciphertext: String = "",
    )

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun aad(kdf: String, iterations: Int, saltB64: String): ByteArray =
        "visor-backup:$VERSION:$kdf:$iterations:$saltB64".toByteArray(Charsets.UTF_8)

    private fun decodeBase64(text: String, field: String): ByteArray {
        if (text.isEmpty()) throw InvalidBackupException("missing $field")
        return try {
            Base64.getDecoder().decode(text)
        } catch (error: IllegalArgumentException) {
            throw InvalidBackupException("invalid base64 in $field", error)
        }
    }
}
