package com.macedonga.visor.data.identity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.macedonga.visor.data.storage.DamagedException
import com.macedonga.visor.data.storage.Sealer
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The keystore did not open a blob that may well be good. */
class SealingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Seals data with an AES-GCM key kept in the Android Keystore. */
class KeystoreSealer(private val alias: String = DEFAULT_ALIAS) : Sealer {

    override fun seal(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key() ?: generate())
        cipher.updateAAD(MAGIC)
        // The keystore picks the IV and refuses one we pick.
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "the keystore chose a ${iv.size} byte IV" }
        return MAGIC + iv + cipher.doFinal(data)
    }

    /**
     * @throws DamagedException if the blob is not ours, or damaged, or its key is gone for good.
     * @throws SealingException if the keystore would not open it this time.
     */
    override fun unseal(blob: ByteArray): ByteArray {
        if (blob.size < MAGIC.size || MAGIC.indices.any { blob[it] != MAGIC[it] }) throw DamagedException(
            "not a sealed blob"
        )
        if (blob.size < MAGIC.size + IV_BYTES + TAG_BITS / 8) throw DamagedException("the store is damaged")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                // A new key would take the old one's place, and opens nothing.
                key() ?: throw DamagedException("the store's key is gone"),
                GCMParameterSpec(TAG_BITS, blob, MAGIC.size, IV_BYTES),
            )
            cipher.updateAAD(MAGIC)
            cipher.doFinal(blob, MAGIC.size + IV_BYTES, blob.size - MAGIC.size - IV_BYTES)
        } catch (error: AEADBadTagException) {
            throw DamagedException("the store will not open", error)
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw DamagedException("the store's key is gone", error)
        } catch (error: UnrecoverableKeyException) {
            // With a cause it is the keystore's own trouble, and the key may be there the next time.
            if (error.cause != null) throw SealingException("the store will not open", error)
            throw DamagedException("the store's key is gone", error)
        } catch (error: GeneralSecurityException) {
            throw SealingException("the store will not open", error)
        }
    }

    /** Null only when there is none: getEntry() says null for a keystore that fails too. */
    private fun key(): SecretKey? =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as SecretKey?

    private fun generate(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val DEFAULT_ALIAS = "visor.identity.store"

        /** Marks a sealed blob; also the GCM associated data. */
        private val MAGIC: ByteArray = "VKS1".toByteArray(Charsets.US_ASCII)

        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
