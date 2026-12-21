package com.macedonga.visor.data.identity

import com.macedonga.visor.domain.model.glasses.KnownPair
import com.macedonga.visor.domain.repository.glasses.OwnedPairsRepository
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Where bundles live. Main-safe: every call reads and writes on [ioDispatcher], and one [lock] keeps a
 * read-modify-write whole, so two writers never race over the temporary file.
 */
class DefaultOwnedPairsRepository(
    directory: File,
    private val sealer: KeystoreSealer,
    private val ioDispatcher: CoroutineDispatcher,
) : OwnedPairsRepository {

    private val directory: File = directory.absoluteFile
    private val lock = Mutex()

    private val path: File get() = File(directory, STORE_FILE)

    private suspend fun <T> locked(work: () -> T): T = withContext(ioDispatcher) { lock.withLock { work() } }

    suspend fun all(): List<IdentityBundle> = locked { read() }

    /** The bundle for [serial]. */
    suspend fun load(serial: String): IdentityBundle? = all().firstOrNull { it.serial == serial }

    /** The pair last chosen, else the newest set up. */
    suspend fun chosen(): IdentityBundle? = locked {
        val bundles = read()
        val current = readCurrent()
        bundles.firstOrNull { it.serial == current } ?: bundles.maxByOrNull { it.createdAt }
    }

    /** The serial last chosen, kept beside the store and unsealed: it is no secret, and reading it needs no key. */
    suspend fun currentSerial(): String? = withContext(ioDispatcher) { readCurrent() }

    /**
     * [currentSerial] for the one reader that needs it before any coroutine runs, as the app starts: a few bytes in one
     * unsealed file, which nothing writes yet.
     */
    fun currentSerialAtStart(): String? = readCurrent()

    suspend fun choose(serial: String) = locked { writeCurrent(serial) }

    private val currentPath: File get() = File(directory, CURRENT_FILE)

    /** The one owner key this account uses, or null before the first setup. */
    suspend fun ownerKeyPem(): ByteArray? = all().firstOrNull()?.privateKeyPem

    /** Add or replace by serial, then reseal the whole file. */
    suspend fun save(bundle: IdentityBundle) = locked {
        write(read().filter { it.serial != bundle.serial } + bundle)
    }

    /** Change the bundle for [serial] in place; false when it is gone or unchanged. */
    suspend fun update(serial: String, change: (IdentityBundle) -> IdentityBundle): Boolean = locked {
        val bundles = read()
        val old = bundles.firstOrNull { it.serial == serial } ?: return@locked false
        val new = change(old)
        if (new == old) return@locked false
        write(bundles.map { if (it.serial == serial) new else it })
        true
    }

    override suspend fun pairs(): List<KnownPair> = all().map { KnownPair(it.serial, it.glassesAddress) }

    /** Forget the glasses with [serial]: their bundle goes, the others stay. */
    override suspend fun remove(serial: String) = locked {
        write(read().filter { it.serial != serial })
        if (readCurrent() == serial) currentPath.delete()
        Unit
    }

    /** Merge [bundles] by serial and reseal under this phone's keystore; an unreadable store is replaced. */
    suspend fun importAll(bundles: List<IdentityBundle>, current: String? = null) {
        if (bundles.isEmpty()) return
        locked {
            val existing = runCatching { read() }.getOrDefault(emptyList())
            val incoming = bundles.map { it.serial }.toSet()
            write(existing.filter { it.serial !in incoming } + bundles)
            val serial = current?.takeIf { it.isNotEmpty() } ?: bundles.lastOrNull()?.serial
            if (serial != null) writeCurrent(serial)
        }
    }

    // The unlocked parts, for use under [lock] only.
    private fun read(): List<IdentityBundle> {
        if (!path.exists()) return emptyList()
        return (String(sealer.unseal(path.readBytes()), Charsets.UTF_8)).toBundles()
    }

    private fun readCurrent(): String? = currentPath.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    private fun writeCurrent(serial: String) {
        if (serial == readCurrent()) return
        directory.mkdirs()
        currentPath.writeText(serial)
    }

    private fun write(bundles: List<IdentityBundle>) {
        directory.mkdirs()
        writeAtomically(sealer.seal(bundles.toBundleJson().toByteArray(Charsets.UTF_8)))
    }

    /** Write to a temporary file, then rename it over the store. */
    private fun writeAtomically(blob: ByteArray) {
        val temporary = File(directory, "$STORE_FILE.new")
        temporary.writeBytes(blob)
        if (!temporary.renameTo(path)) throw IOException("could not replace $path")
    }

    companion object {
        /** The store's folder under the app's files. */
        const val DIRECTORY = "identity"
        private const val STORE_FILE = "identities.sealed"
        private const val CURRENT_FILE = "current"
    }
}
