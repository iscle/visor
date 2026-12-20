package com.macedonga.visor

import com.macedonga.visor.domain.util.Wire
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** The builder against protobuf's rules written out the slow way, one array per field. */
class WireWriterTest {
    private fun varint(v: Long): ByteArray {
        var left = v.toULong(); var out = ByteArray(0)
        do { val low = (left and 0x7Fu).toInt(); left = left shr 7; out += (if (left != 0uL) low or 0x80 else low).toByte() } while (left != 0uL)
        return out
    }
    private fun tag(field: Int, type: Int) = varint((field.toLong() shl 3) or type.toLong())
    private fun bytes(field: Int, v: ByteArray) = tag(field, 2) + varint(v.size.toLong()) + v

    @Test fun `varints of every length`() {
        val values = listOf(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE) + (0..62).flatMap { listOf((1L shl it) - 1, 1L shl it) }
        for (v in values) {
            assertArrayEquals("$v", varint(v), Wire.encodeVarintUnsigned(v))
            assertArrayEquals("$v", tag(5, 0) + varint(v), Wire.message { varintUnsigned(5, v) })
            if (v < 0) assertThrows(IllegalArgumentException::class.java) { Wire.message { varint(5, v) } }
            else assertArrayEquals(tag(5, 0) + varint(v), Wire.message { varint(5, v) })
        }
        assertEquals(0, Wire.message { varintNonZero(5, 0) }.size)
    }

    @Test fun `messages inside messages, at sizes where the length grows`() {
        for (n in listOf(0, 1, 60, 61, 62, 63, 64, 125, 126, 127, 128, 129, 16381, 16382, 16383, 16384, 16385, 70_000)) {
            val body = Random(n).nextBytes(n)
            val inner = bytes(1, body)
            assertArrayEquals("$n", bytes(7, bytes(300, inner) + tag(2, 0) + varint(9)) + bytes(8, "é".toByteArray()), Wire.message {
                message(7) { message(300) { bytes(1, body) }; varint(2, 9) }
                string(8, "é")
            })
        }
        assertArrayEquals(bytes(4, ByteArray(0)), Wire.message { message(4) {} })
        assertEquals(0, Wire.message { }.size)
    }

    @Test fun `fixed width numbers are little-endian`() {
        assertArrayEquals(tag(3, 5) + byteArrayOf(0, 0, 0xC0.toByte(), 0x3F), Wire.message { float(3, 1.5f) })
        assertArrayEquals(tag(4, 1) + byteArrayOf(0, 0, 0, 0, 0, 0, 0xF8.toByte(), 0xBF.toByte()), Wire.message { double(4, -1.5) })
    }

    @Test fun `what is written parses back, raw fields included`() {
        val f = Wire.parse(Wire.message { raw(Wire.message { string(1, "a"); flag(2, true) }); string(1, "b"); flag(3, false) })
        assertEquals(listOf("a", "b"), f.repeatedBytes(1).map { it.decodeToString() })
        assertEquals(1L, f.varint(2)); assertTrue(f.has(3)); assertEquals(0L, f.varint(3))
    }
}
