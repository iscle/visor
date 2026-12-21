package com.macedonga.visor

import android.app.Application
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.KeystoreSealer
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What two threads at once must not lose. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RacesTest {
    @Before fun keys() = FakeKeystore.install()

    private fun bundle(serial: String) = IdentityBundle(ByteArray(1), "AA:BB:CC:DD:EE:01", serial, "2026-12-21T00:00:00Z", "test", "unverified", null)

    @Test fun `forgetting a pair while another is saved keeps the one saved`() {
        val store = DefaultOwnedPairsRepository(Files.createTempDirectory("ids").toFile(), KeystoreSealer(), Dispatchers.IO)
        runBlocking { repeat(ROUNDS) { store.save(bundle("OLD$it")) } }
        val pool = Executors.newFixedThreadPool(2)
        val forgets = pool.submit { runBlocking { repeat(ROUNDS) { store.remove("OLD$it") } } }
        val saves = pool.submit { runBlocking { repeat(ROUNDS) { store.save(bundle("NEW$it")) } } }
        forgets.get(); saves.get()
        pool.shutdown(); pool.awaitTermination(5, TimeUnit.SECONDS)
        assertEquals((0 until ROUNDS).map { "NEW$it" }.toSet(), runBlocking { store.pairs() }.map { it.serial }.toSet())
    }

    private companion object {
        const val ROUNDS = 40
    }
}
