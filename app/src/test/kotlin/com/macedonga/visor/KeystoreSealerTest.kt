package com.macedonga.visor

import android.app.Application
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.identity.SealingException
import com.macedonga.visor.data.storage.DamagedException
import java.security.UnrecoverableKeyException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class KeystoreSealerTest {
    @Before
    fun keystore() = FakeKeystore.install()

    private val sealer = KeystoreSealer()

    @Test
    fun `a sealed blob is VKS1, the IV, then the ciphertext and tag`() {
        val blob = sealer.seal("secret".toByteArray())
        assertEquals("VKS1", blob.copyOf(4).decodeToString())
        assertEquals(4 + 12 + 6 + 16, blob.size)
        assertEquals("secret", sealer.unseal(blob).decodeToString())
        assertEquals("", sealer.unseal(sealer.seal(ByteArray(0))).decodeToString())
        assertEquals(setOf("visor.identity.store"), FakeKeystore.keys.keys)
    }

    @Test
    fun `a blob that is not ours, cut off or changed is named as such`() {
        val blob = sealer.seal("secret".toByteArray())
        fun why(b: ByteArray) = assertThrows(DamagedException::class.java) { sealer.unseal(b) }.message
        assertEquals("not a sealed blob", why(ByteArray(0)))
        assertEquals("not a sealed blob", why("VKS".toByteArray()))
        assertEquals("not a sealed blob", why("VKS2".toByteArray() + blob.drop(4)))
        assertEquals("the store is damaged", why(blob.copyOf(15)))
        assertEquals("the store is damaged", why(blob.copyOf(16)))
        assertEquals("the store will not open", why(blob.copyOf().also { it[20] = (it[20] + 1).toByte() }))
        assertEquals("the store's key is gone", assertThrows(DamagedException::class.java) { KeystoreSealer("another").unseal(blob) }.message)
        assertEquals("opening makes no key", setOf("visor.identity.store"), FakeKeystore.keys.keys)
    }

    @Test
    fun `a keystore in trouble costs neither the key nor the blob`() {
        val blob = sealer.seal("secret".toByteArray())
        FakeKeystore.trouble = UnrecoverableKeyException("busy").apply { initCause(IllegalStateException("system error")) }
        assertThrows(SealingException::class.java) { sealer.unseal(blob) }
        assertThrows(UnrecoverableKeyException::class.java) { sealer.seal(ByteArray(1)) }
        FakeKeystore.trouble = null
        assertEquals("secret", sealer.unseal(blob).decodeToString())
        FakeKeystore.trouble = UnrecoverableKeyException("gone")
        assertThrows(DamagedException::class.java) { sealer.unseal(blob) }
    }
}
