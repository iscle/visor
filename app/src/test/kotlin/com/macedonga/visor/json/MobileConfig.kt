package com.macedonga.visor.json

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Bug reports as the glasses zip them, with only their MobileConfig part. */
object MobileConfig {
    const val SESSION = """{"session_id":"11111111-2222-4333-8444-555555555555","x":1}"""

    /** [names] as the glasses list them, "config:name:param:name:...", and [params] as {config, param, type, slot}, and a 0 after for a sessioned one. */
    fun report(values: String?, names: List<String>, params: List<LongArray>, session: String? = SESSION): File =
        report(values, JsonArray(names.map(::JsonPrimitive)).toString(), params, session)

    fun report(values: String?, names: String, params: List<LongArray>, session: String? = SESSION): File = File.createTempFile("report", ".zip").apply {
        ZipOutputStream(outputStream()).use { z ->
            fun put(path: String, bytes: ByteArray) { z.putNextEntry(ZipEntry("mobileconfig/$path")); z.write(bytes); z.closeEntry() }
            put("params_map_v4_u0.txt", map(params))
            put("params_names_v4_u0.txt", names.toByteArray())
            values?.let { put("current_mc_values.json", it.toByteArray()) }
            session?.let { put("session_info.json", it.toByteArray()) }
        }
    }

    private fun map(params: List<LongArray>): ByteArray {
        val b = ByteBuffer.allocate(62 + 8 * params.size).order(ByteOrder.LITTLE_ENDIAN)
        // Slots per type: bools, longs, doubles, strings.
        repeat(4) { b.putShort(4 + 2 * (3 + it), 4) }
        "0123456789abcdef0123456789abcdef".toByteArray().forEachIndexed { i, c -> b.put(30 + i, c) }
        params.forEachIndexed { i, p ->
            val (config, param, type, slot) = p
            val sessionless = if (p.getOrElse(4) { 1 } != 0L) 0x400L else 0
            b.putLong(62 + 8 * i, (config shl 44) or (param shl 32) or (slot shl 16) or (type shl 11) or sessionless)
        }
        return b.array()
    }
}
