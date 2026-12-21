package com.macedonga.visor

import com.macedonga.visor.data.storage.DamagedException
import com.macedonga.visor.data.storage.PerPair
import com.macedonga.visor.data.storage.Sealer
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What becomes of the saved settings when the disk or the keystore does not go along. */
class StoreFileTest {
    private val dir = Files.createTempDirectory("stores").toFile()

    /** Turns each byte over, and fails as told. */
    private class Lock(var problem: Exception? = null) : Sealer {
        override fun seal(data: ByteArray): ByteArray = problem?.let { throw it } ?: flip(data)
        override fun unseal(blob: ByteArray): ByteArray = problem?.let { throw it } ?: flip(blob)
        private fun flip(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0xFF).toByte() }
    }

    /** One run of the app over [dir]. */
    private fun <T> run(lock: Sealer = Lock(), body: suspend (Stores) -> T): T = runBlocking {
        val stores = Stores(dir, lock, testScopes())
        try { body(stores) } finally { stores.close() }
    }

    private fun file(shelf: Shelf) = File(dir, shelf.file)

    @Serializable private data class Both(val a: Int = 1, val b: String = "x")

    @Test fun `a change is there at once, in its fields too, and after a restart`() {
        run { s ->
            val part = s.part(Shelf.SETTINGS, "both", Both())
            val a = part.field { it.a }
            part.update { it.copy(a = 2) }
            assertEquals(2, a.value)
            assertEquals(Both(2), part.state.value)
        }
        run { s -> assertEquals(Both(2), s.part(Shelf.SETTINGS, "both", Both()).value) }
    }

    @Test fun `a name has one owner`() = run { s ->
        s.part(Shelf.SETTINGS, "n", 1)
        s.part(Shelf.PAIRS, "n", 1)
        assertThrows(IllegalStateException::class.java) { s.part(Shelf.SETTINGS, "n", 2) }
        Unit
    }

    @Test fun `a part nobody asks for, and one that does not read, cost nothing else`() {
        file(Shelf.SETTINGS).writeText("""{"old":{"k":1},"both":[],"n":3}""")
        run { s ->
            assertEquals(Both(), s.part(Shelf.SETTINGS, "both", Both()).value)
            s.part(Shelf.SETTINGS, "n", 1).let { assertEquals(3, it.value); it.update { 4 } }
            assertEquals(listOf("both was damaged"), s.notes.replayCache)
        }
        assertTrue(file(Shelf.SETTINGS).readText().let { "\"old\":{\"k\":1}" in it && "\"n\":4" in it })
    }

    @Test fun `secrets are sealed on disk`() {
        run { s -> s.part(Shelf.SECRETS, "key", "").commit { "sk-secret" } }
        assertFalse("sk-secret" in file(Shelf.SECRETS).readText(Charsets.ISO_8859_1))
        run { s -> assertEquals("sk-secret", s.part(Shelf.SECRETS, "key", "").value) }
    }

    @Test fun `a damaged file is put aside and begun again`() {
        file(Shelf.SETTINGS).writeText("{\"n\":")
        run { s ->
            val n = s.part(Shelf.SETTINGS, "n", 1)
            assertEquals(1, n.value)
            n.commit { 2 }
            assertTrue(s.notes.replayCache.single().startsWith("settings.json was damaged"))
        }
        assertEquals("{\"n\":", File(dir, "settings.json.bad").readText())
        run { s -> assertEquals(2, s.part(Shelf.SETTINGS, "n", 1).value) }
    }

    @Test fun `secrets that can never open are put aside`() {
        run { s -> s.part(Shelf.SECRETS, "key", "").commit { "a" } }
        val old = file(Shelf.SECRETS).readBytes()
        run(Lock(DamagedException("the key is gone"))) { s -> assertEquals("", s.part(Shelf.SECRETS, "key", "").value) }
        assertArrayEquals(old, File(dir, "secrets.sealed.bad").readBytes())
    }

    @Test fun `a keystore that is only busy never costs the file`() {
        run { s -> s.part(Shelf.SECRETS, "key", "").commit { "a" } }
        val old = file(Shelf.SECRETS).readBytes()
        run(Lock(IllegalStateException("busy"))) { s ->
            val key = s.part(Shelf.SECRETS, "key", "")
            assertEquals("", key.value)
            assertThrows(IOException::class.java) { runBlocking { key.commit { "b" } } }
            // It holds for this run all the same.
            assertEquals("b", key.value)
        }
        assertArrayEquals(old, file(Shelf.SECRETS).readBytes())
        run { s -> assertEquals("a", s.part(Shelf.SECRETS, "key", "").value) }
    }

    @Test fun `flush says when something is not on disk, and only then`() {
        val lock = Lock()
        run(lock) { s ->
            s.flush()
            s.part(Shelf.SECRETS, "key", "").update { "a" }
            lock.problem = IllegalStateException("busy")
            s.part(Shelf.SECRETS, "other", "").update { "b" }
            assertThrows(IOException::class.java) { runBlocking { s.flush() } }
            lock.problem = null
            s.flush()
        }
        run { s -> assertEquals("a" to "b", s.part(Shelf.SECRETS, "key", "").value to s.part(Shelf.SECRETS, "other", "").value) }
    }

    @Test fun `many changes at once all count`() {
        run { s ->
            val n = s.part(Shelf.SETTINGS, "n", 0)
            (1..8).map { Thread { repeat(100) { n.update { it + 1 } } }.apply { start() } }.forEach { it.join() }
            assertEquals(800, n.value)
        }
        run { s -> assertEquals(800, s.part(Shelf.SETTINGS, "n", 0).value) }
    }

    @Test fun `each pair has its own, and the first takes what was kept before any`() {
        run { s ->
            val p = PerPair(s, "p", "none", String.serializer())
            p.update(null) { "before" }
            assertEquals("before", p["A"])
            assertEquals("none", p["B"])
            p.update("B") { "$it, b" }
        }
        run { s ->
            val p = PerPair(s, "p", "none", String.serializer())
            assertEquals(listOf("before", "none, b", "none"), listOf(p["A"], p["B"], p["C"]))
        }
    }
}
