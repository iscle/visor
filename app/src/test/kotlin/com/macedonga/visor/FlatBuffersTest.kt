package com.macedonga.visor

import com.google.flatbuffers.FlatBufferBuilder
import com.macedonga.visor.data.flat.MobileConfigTable
import com.macedonga.visor.data.media.McTable
import com.macedonga.visor.data.media.parseCapture
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** The glasses' flatbuffers, built and read here by slot, as the format lays them out. */
class FlatBuffersTest {
    private val mcTable = McTable()

    private fun FlatBufferBuilder.table(slots: Int, fill: FlatBufferBuilder.() -> Unit): Int { startTable(slots); fill(); return endTable() }

    private fun capture(id: String = "a1", timestamp: Long = 1_700_000_000_123, assets: Int = 2, meta: Boolean = true, handle: String? = "h é", videoAsNumber: Boolean = false): ByteArray =
        FlatBufferBuilder().run {
            val items = (0 until assets).map { i ->
                val name = if (i == 0) createString(id) else createString("id$i")
                table(5) { addOffset(0, name, 0); addInt(1, 3 + i, 0); addInt(4, if (i == 0) -1 else 77, 0) }
            }
            startVector(4, items.size, 4); items.reversed().forEach(::addOffset); val list = endVector()
            val h = handle?.let(::createString)
            val m = if (meta) {
                val video = table(2) { addByte(0, 2, 0); addInt(1, 9, 0) }
                table(16) { addLong(0, timestamp, 0); if (videoAsNumber) addInt(14, 0x7FFFFFF0, 0) else addOffset(14, video, 0); addByte(15, 1, 0) }
            } else 0
            val info = table(5) { h?.let { addOffset(0, it, 0) }; addInt(2, 5, 0); addOffset(3, list, 0); if (meta) addOffset(4, m, 0) }
            finish(table(1) { addOffset(0, info, 0) })
            sizedByteArray()
        }

    @Test fun `a capture, with everything in it and with less`() {
        val c = capture().parseCapture()!!
        assertEquals(listOf("h é", 5L, 1_700_000_000_123, true, 2), listOf(c.handle, c.kindCode, c.timestampNs, c.landscape, c.stabilization))
        assertEquals(listOf(listOf("a1", 3L, 0xFFFFFFFFL), listOf("id1", 4L, 77L)), c.assets.map { listOf(it.id, it.kindCode, it.size) })
        val least = capture(meta = false, assets = 0).parseCapture()!!
        assertEquals(listOf(0L, false, 0, 0), listOf(least.timestampNs, least.landscape, least.stabilization, least.assets.size))
        assertEquals("an asset without an id is left out", listOf("id1"), capture(id = "").parseCapture()!!.assets.map { it.id })
        assertNull("no handle", capture(handle = null).parseCapture())
        assertNull(capture(handle = "").parseCapture())
    }

    @Test fun `a capture whose video settings are something else keeps the rest`() {
        val c = capture(videoAsNumber = true).parseCapture()!!
        assertEquals(listOf("h é", 1_700_000_000_123, true, 0, 2), listOf(c.handle, c.timestampNs, c.landscape, c.stabilization, c.assets.size))
    }

    @Test fun `bytes that are no capture never throw`() {
        val whole = capture()
        for (n in 0..whole.size) (whole.copyOf(n).copyOf(n)).parseCapture()
        for (i in whole.indices) for (v in listOf(0, 1, 0x7f, 0x80, 0xff)) (whole.copyOf().also { it[i] = v.toByte() }).parseCapture()
        assertNull(ByteArray(0).parseCapture()); assertNull(ByteArray(64).parseCapture()); assertNull((ByteArray(64) { -1 }).parseCapture())
    }

    @Test fun `the config table has every field, and a meta of 1 where there is no value`() {
        val b = mcTable.build(
            "hash", intArrayOf(3, 2, 2, 3), bools = mapOf(0 to true, 2 to false), ints = mapOf(1 to -5L), doubles = mapOf(0 to 0.5), strings = mapOf(1 to "é", 2 to ""),
        )
        val buffer = ByteBuffer.wrap(b)
        assertTrue(MobileConfigTable.MobileConfigTableBufferHasIdentifier(buffer))
        val t = MobileConfigTable.getRootAsMobileConfigTable(buffer)
        assertEquals("hash", t.schemaHash()); assertEquals(123456, t.magic())
        // The Meta app's own reader wants it in slot 12 too.
        assertEquals(123456, t.tableMagic())
        assertEquals(listOf(-128, 0, 0), List(t.boolValuesLength()) { t.boolValues(it).toInt() }); assertEquals(listOf(0, 1, 0), List(t.boolMetasLength(), t::boolMetas))
        assertEquals(listOf(0L, -5L), List(t.intValuesLength(), t::intValues)); assertEquals(listOf(1, 0), List(t.intMetasLength(), t::intMetas))
        assertEquals(listOf(0.5, 0.0), List(t.doubleValuesLength(), t::doubleValues)); assertEquals(listOf(0, 1), List(t.doubleMetasLength(), t::doubleMetas))
        assertEquals(listOf("", "é", ""), List(t.stringValuesLength(), t::stringValues)); assertEquals(listOf(1, 0, 0), List(t.stringMetasLength(), t::stringMetas))
        // By the format: every slot but 13 is there, 8-byte values sit on 8 bytes.
        val le = buffer.order(ByteOrder.LITTLE_ENDIAN)
        val root = le.getInt(0); val vt = root - le.getInt(root)
        assertEquals(4 + 2 * 29, le.getShort(vt).toInt())
        val slots = List(29) { le.getShort(vt + 4 + 2 * it).toInt() }
        assertEquals(listOf(13), slots.indices.filter { slots[it] == 0 })
        assertEquals(0, (root + slots[16]) % 8)
        for (slot in listOf(3, 7)) { val at = root + slots[slot]; assertEquals("$slot", 0, (at + le.getInt(at) + 4) % 8) }
        for (slot in listOf(5, 6, 11, 14, 17, 18, 19, 20, 21, 23, 24, 25, 26, 28)) { val at = root + slots[slot]; assertEquals("$slot", 0, le.getInt(at + le.getInt(at))) }
    }
}
