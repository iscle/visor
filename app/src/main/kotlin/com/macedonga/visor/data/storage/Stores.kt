package com.macedonga.visor.data.storage

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.util.derivedState
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer

/** Closes and opens the bytes of a file that holds keys. [unseal] throws [DamagedException] for a blob that can never open. */
interface Sealer {
    fun seal(data: ByteArray): ByteArray
    fun unseal(blob: ByteArray): ByteArray
}

/** The bytes are not what was written. Anything else that goes wrong only means: not now. */
open class DamagedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The files settings live in: what holds for the app, what belongs to a pair, and what nobody else may read. */
enum class Shelf(val file: String) { SETTINGS("settings.json"), PAIRS("pairs.json"), SECRETS("secrets.sealed") }

/** The app's saved settings: a few files for the whole process, each holding named parts. Reading starts at once. */
class Stores(dir: File, sealer: Sealer, scopes: CoroutineScopes) {
    private val scope = scopes.io("Stores")

    // Replayed, as the files are read before anyone listens.
    private val _notes = MutableSharedFlow<String>(replay = 16, extraBufferCapacity = 16)
    /** What went wrong with the files, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private val files = Shelf.entries.associateWith { StoreFile(File(dir, it.file), sealer.takeIf { _ -> it == Shelf.SECRETS }, scope, _notes::tryEmit) }
    private val owned = HashSet<String>()

    /** The part [name], whose one owner is the caller: a second one would overwrite what the first wrote. */
    inline fun <reified T : Any> part(shelf: Shelf, name: String, default: T): Part<T> = part(shelf, name, default, serializer<T>())

    fun <T : Any> part(shelf: Shelf, name: String, default: T, type: KSerializer<T>): Part<T> {
        synchronized(owned) { check(owned.add("$shelf/$name")) { "$name has an owner already" } }
        return Part(files.getValue(shelf), name, type, default, scope, _notes::tryEmit)
    }

    /** Back once every change so far is on disk. */
    @Throws(IOException::class)
    suspend fun flush() = files.values.forEach { it.save() }

    /** Writes what is still in memory only, then lets go of the files. */
    suspend fun close() {
        for (file in files.values) try { file.save() } catch (e: IOException) { _notes.tryEmit("not saved: ${e.message}") }
        scope.coroutineContext.job.cancelAndJoin()
    }
}

/** One owner's part of a file. [state] is in memory and always current; a change is on disk a moment later. */
class Part<T : Any> internal constructor(
    private val file: StoreFile,
    private val name: String,
    private val type: KSerializer<T>,
    default: T,
    private val scope: CoroutineScope,
    private val note: (String) -> Unit,
) {
    // A part that does not read falls back alone; the rest of the file stays.
    private val _state = MutableStateFlow(
        file.parts[name]?.let { saved ->
            runCatching { VisorJson.decodeFromJsonElement(type, saved) }.onFailure { note("$name was damaged") }.getOrNull()
        } ?: default,
    )
    val state: StateFlow<T> = _state.asStateFlow()
    val value: T get() = _state.value

    /** One thing in the part as a flow of its own, right as soon as [update] returns: `map` and `stateIn` would lag behind it. */
    fun <R> field(read: (T) -> R): StateFlow<R> = derivedState(_state) { read(value) }

    fun update(change: (T) -> T) {
        put(change)
        scope.launch { try { file.save() } catch (e: IOException) { note("$name not saved: ${e.message}") } }
    }

    /** [update], back once it is on disk. */
    @Throws(IOException::class)
    suspend fun commit(change: (T) -> T) {
        put(change)
        file.save()
    }

    private fun put(change: (T) -> T) = synchronized(file) {
        val next = change(_state.value)
        file.put(name, VisorJson.encodeToJsonElement(type, next))
        _state.value = next
    }
}

internal class StoreFile(private val file: File, sealer: Sealer?, scope: CoroutineScope, note: (String) -> Unit) {
    private val disk = DataStoreFactory.create(
        serializer = JsonFile(sealer),
        corruptionHandler = ReplaceFileCorruptionHandler {
            note("${file.name} was damaged: ${it.message}")
            // Kept beside, in case it can be mended by hand.
            runCatching { file.copyTo(File(file.path + ".bad"), overwrite = true) }
            JsonObject(emptyMap())
        },
        scope = scope,
    ) { file }

    @Volatile private var unread = false
    @Volatile private var changed = false

    private val read = scope.async {
        repeat(TRIES - 1) {
            runSuspendCatching { return@async disk.data.first() }
            delay(RETRY_MS)
        }
        try {
            disk.data.first()
        } catch (e: IOException) {
            note("${file.name} not read: ${e.message}")
            unread = true
            JsonObject(emptyMap())
        }
    }

    // The first to ask waits for the file.
    private val first: Map<String, JsonElement> by lazy { runBlocking { read.await() } }
    private var newest: Map<String, JsonElement>? = null
    val parts: Map<String, JsonElement> get() = synchronized(this) { newest ?: first }

    fun put(name: String, part: JsonElement) = synchronized(this) {
        newest = parts + (name to part)
        changed = true
    }

    // Always the newest parts, so saves that overtake each other still end right.
    suspend fun save() {
        if (!changed) return
        // What could not be read is still good: defaults must not replace it.
        if (unread) throw IOException("${file.name} was not read in this run")
        disk.updateData { JsonObject(parts) }
    }

    private companion object {
        const val TRIES = 3
        const val RETRY_MS = 50L
    }
}

private class JsonFile(private val sealer: Sealer?) : Serializer<JsonObject> {
    override val defaultValue = JsonObject(emptyMap())

    override suspend fun readFrom(input: InputStream): JsonObject {
        val blob = input.readBytes()
        val bytes = try {
            sealer?.unseal(blob) ?: blob
        } catch (e: DamagedException) {
            throw CorruptionException(e.message.orEmpty(), e)
        } catch (e: Exception) {
            // A keystore that is busy or broken throws checked and unchecked exceptions alike.
            throw IOException("the phone's keystore refused", e)
        }
        return try {
            VisorJson.decodeFromString(JsonObject.serializer(), bytes.decodeToString())
        } catch (e: Exception) {
            throw CorruptionException(e.message.orEmpty(), e)
        }
    }

    override suspend fun writeTo(t: JsonObject, output: OutputStream) {
        val bytes = VisorJson.encodeToString(JsonObject.serializer(), t).encodeToByteArray()
        output.write(
            try {
                sealer?.seal(bytes) ?: bytes
            } catch (e: Exception) {
                throw IOException("the phone's keystore refused", e)
            },
        )
    }
}
