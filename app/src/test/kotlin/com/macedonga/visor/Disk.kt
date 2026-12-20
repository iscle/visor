package com.macedonga.visor

import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.storage.Sealer
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The saved settings from outside: what their files hold, what a run finds in files someone else wrote. */
abstract class Disk(private val sealer: Sealer) {
    protected abstract val dir: File
    abstract var stores: Stores
        protected set

    /** As when the process died and another reads the files. */
    fun reopen(): Stores {
        runBlocking { stores.close() }
        return open()
    }

    private fun open() = Stores(dir, sealer).also { stores = it }

    /** The part [name] as it is in its file. */
    fun saved(shelf: Shelf, name: String): String {
        runBlocking { stores.flush() }
        return all(shelf).getValue(name).toString()
    }

    /** [json] as what an earlier run left in the part [name]. */
    fun leave(shelf: Shelf, name: String, json: String): Stores {
        runBlocking { stores.close() }
        val all = JsonObject(all(shelf) + (name to Json.parseToJsonElement(json))).toString().toByteArray()
        File(dir, shelf.file).writeBytes(if (shelf == Shelf.SECRETS) sealer.seal(all) else all)
        return open()
    }

    private fun all(shelf: Shelf): JsonObject {
        val file = File(dir, shelf.file)
        if (!file.exists()) return JsonObject(emptyMap())
        val bytes = file.readBytes()
        return Json.parseToJsonElement((if (shelf == Shelf.SECRETS) sealer.unseal(bytes) else bytes).decodeToString()).jsonObject
    }
}

/** The app's own. Its graph keeps what it read until it is made again. */
object AppDisk : Disk(KeystoreSealer(alias = "visor.settings")) {
    override val dir: File get() = visor.filesDir
    override var stores: Stores
        get() = visor.stores
        set(value) { visor.stores = value }
}

/** One of its own, for a class built outside the graph. */
class OwnDisk : Disk(Open) {
    override val dir: File = Files.createTempDirectory("stores").toFile()
    override var stores = Stores(dir, Open)

    private object Open : Sealer {
        override fun seal(data: ByteArray) = data
        override fun unseal(blob: ByteArray) = blob
    }
}
