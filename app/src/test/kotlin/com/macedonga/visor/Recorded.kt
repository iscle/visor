package com.macedonga.visor

import org.junit.Assert.assertEquals

/**
 * Messages as the app built them when recorded.txt was written. The file is a record, not a specification: a line there
 * may only change when a message is meant to change on the wire.
 */
object Recorded {
    private val lines: Map<String, String> by lazy {
        Recorded::class.java.getResourceAsStream("/recorded.txt")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.substringBefore(" = ") to it.substringAfter(" = ", "") }
            .also { all -> check(all.distinctBy { it.first }.size == all.size) { "a name twice in recorded.txt" } }.toMap()
    }

    fun pin(name: String, bytes: ByteArray) {
        val now = bytes.toHexString()
        assertEquals(name, lines[name] ?: throw AssertionError("not in recorded.txt: $name = $now"), now)
    }
}

fun pin(name: String, bytes: ByteArray) = Recorded.pin(name, bytes)

/**
 * [message] with one random or clock value put to 0x11s, so the rest can be pinned. [path] names the field, "4.11" is
 * field 11 of the message in field 4, all of them if repeated. The value is checked first, and its length stays.
 */
fun still(message: ByteArray, path: String, check: (ByteArray) -> Boolean): ByteArray {
    val out = message.copyOf()
    var found = 0
    fun walk(from: Int, to: Int, fields: List<Int>) {
        var at = from
        fun varint(): Long { var v = 0L; var s = 0; while (true) { val x = out[at++].toInt(); v = v or ((x and 0x7F).toLong() shl s); s += 7; if (x >= 0) return v } }
        while (at < to) {
            val key = varint().toInt(); val here = key ushr 3 == fields[0]
            val start: Int
            when (key and 7) {
                0 -> { start = at; varint() }
                1 -> { start = at; at += 8 }
                5 -> { start = at; at += 4 }
                2 -> { val n = varint().toInt(); start = at; at += n }
                else -> error("wire type ${key and 7}")
            }
            if (!here) continue
            if (fields.size > 1) { walk(start, at, fields.drop(1)); continue }
            found++
            assertEquals("$path reads as expected", true, check(out.copyOfRange(start, at)))
            // A varint keeps its continuation bits.
            for (i in start until at) out[i] = if (key and 7 == 0) ((out[i].toInt() and 0x80) or 0x11).toByte() else 0x11
        }
    }
    walk(0, out.size, path.split('.').map(String::toInt))
    assertEquals("$path is there", true, found > 0)
    return out
}

private val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

/** A random v4 uuid as text, and as 16 bytes. */
fun isUuidText(b: ByteArray) = UUID_TEXT.matches(b.decodeToString())
fun isUuidBytes(b: ByteArray) = b.size == 16 && (b[6].toInt() and 0xF0) == 0x40 && (b[8].toInt() and 0xC0) == 0x80

/** A varint of the clock, [unit] units to the second, within a minute of now. */
fun isNow(unit: Long): (ByteArray) -> Boolean = { b ->
    val v = b.foldIndexed(0L) { i, out, x -> out or ((x.toLong() and 0x7F) shl (7 * i)) }
    val now = System.currentTimeMillis() / 1000
    v / unit in now - 60..now + 60
}
