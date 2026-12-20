package com.macedonga.visor

import com.macedonga.visor.domain.util.ProtocolFormatException
import com.macedonga.visor.domain.util.Wire
import org.junit.Assert.*
import org.junit.Test

/** Wire against the protobuf encoding spec (protobuf.dev/programming-guides/encoding): every byte here is worked out from it, none from Wire. */
class WireTest {

    private fun assertHex(expected: String, actual: ByteArray) = assertEquals(expected.replace(" ", ""), actual.toHexString())
    private fun bytes(hex: String) = hex.replace(" ", "").hexToByteArray()
    private fun ff(n: Int) = "ff".repeat(n)

    @Test
    fun `varints take seven bits a byte, low bits first`() {
        assertHex("00", Wire.encodeVarint(0))
        assertHex("01", Wire.encodeVarint(1))
        assertHex("7f", Wire.encodeVarint(127))
        assertHex("80 01", Wire.encodeVarint(128))
        assertHex("96 01", Wire.encodeVarint(150))
        assertHex("ff 7f", Wire.encodeVarint(16383))
        assertHex("80 80 01", Wire.encodeVarint(16384))
        assertHex("ff ff ff ff 07", Wire.encodeVarint(Int.MAX_VALUE.toLong()))
        assertHex("80 80 80 80 08", Wire.encodeVarint(1L shl 31))
        assertHex(ff(8) + "7f", Wire.encodeVarint(Long.MAX_VALUE))
    }

    @Test
    fun `an unsigned varint carries the high bit in a tenth byte`() {
        assertHex("80".repeat(9) + "01", Wire.encodeVarintUnsigned(Long.MIN_VALUE))
        assertHex(ff(9) + "01", Wire.encodeVarintUnsigned(-1))
        assertHex("fe" + ff(8) + "01", Wire.encodeVarintUnsigned(-2))
        assertHex("00", Wire.encodeVarintUnsigned(0))
        assertHex("08 " + ff(9) + "01", Wire.message { varintUnsigned(1, -1) })
    }

    @Test
    fun `a negative value is refused unless it is asked for as unsigned`() {
        assertThrows(IllegalArgumentException::class.java) { Wire.encodeVarint(-1) }
        assertThrows(IllegalArgumentException::class.java) { Wire.message { varint(1, -1) } }
        assertThrows(IllegalArgumentException::class.java) { Wire.message { varint(1, Long.MIN_VALUE) } }
        assertThrows(IllegalArgumentException::class.java) { Wire.message { varint(-1, 1) } }
    }

    @Test
    fun `a varint field is written even when 0, and fieldVarintNonZero leaves 0 out`() {
        assertHex("08 96 01", Wire.message { varint(1, 150) })
        assertHex("08 00", Wire.message { varint(1, 0) })
        assertHex("08 00", Wire.message { varintUnsigned(1, 0) })
        assertHex("", Wire.message { varintNonZero(1, 0) })
        assertHex("08 01", Wire.message { varintNonZero(1, 1) })
        assertHex("08 " + ff(9) + "01", Wire.message { varintNonZero(1, -1) })
    }

    @Test
    fun `the tag is the field number shifted by three, itself a varint`() {
        assertHex("78 01", Wire.message { varint(15, 1) })
        assertHex("80 01 01", Wire.message { varint(16, 1) })
        assertHex("f8 7f 01", Wire.message { varint(2047, 1) })
        assertHex("80 80 01 01", Wire.message { varint(2048, 1) })
        // 2^29 - 1, the largest field number there is.
        assertHex("f8 ff ff ff 0f 01", Wire.message { varint(536_870_911, 1) })
        assertHex("fa ff ff ff 0f 01 61", Wire.message { string(536_870_911, "a") })
        assertHex("fd ff ff ff 0f 00 00 80 3f", Wire.message { float(536_870_911, 1f) })
        assertHex("f9 ff ff ff 0f 00 00 00 00 00 00 f0 3f", Wire.message { double(536_870_911, 1.0) })
    }

    @Test
    fun `bytes and strings go out with their length, empty ones too`() {
        assertHex("12 07 74 65 73 74 69 6e 67", Wire.message { string(2, "testing") })
        assertHex("12 00", Wire.message { string(2, "") })
        assertHex("12 00", Wire.message { bytes(2, ByteArray(0)) })
        assertHex("1a 03 00 ff 80", Wire.message { bytes(3, bytes("00 ff 80")) })
        // The length counts UTF-8 bytes: é two, € three, the emoji (a surrogate pair) four.
        assertHex("0a 09 c3a9 e282ac f09f9880", Wire.message { string(1, "\u00e9\u20ac\uD83D\uDE00") })
    }

    @Test
    fun `floats are fixed32 and doubles fixed64, little endian, bits kept`() {
        assertHex("0d 00 00 c0 3f", Wire.message { float(1, 1.5f) })
        assertHex("0d 00 00 00 00", Wire.message { float(1, 0f) })
        assertHex("0d 00 00 00 80", Wire.message { float(1, -0f) })
        assertHex("0d 00 00 c0 7f", Wire.message { float(1, Float.NaN) })
        assertHex("0d 01 00 c0 7f", Wire.message { float(1, Float.fromBits(0x7fc00001)) })
        assertHex("0d 00 00 80 ff", Wire.message { float(1, Float.NEGATIVE_INFINITY) })
        assertHex("09 00 00 00 00 00 00 f8 3f", Wire.message { double(1, 1.5) })
        assertHex("09 00 00 00 00 00 00 00 00", Wire.message { double(1, 0.0) })
        assertHex("09 00 00 00 00 00 00 00 80", Wire.message { double(1, -0.0) })
        assertHex("09 00 00 00 00 00 00 f8 7f", Wire.message { double(1, Double.NaN) })
        assertHex("09 01 00 00 00 00 00 f8 7f", Wire.message { double(1, Double.fromBits(0x7ff8000000000001L)) })
        assertHex("09 ff ff ff ff ff ff ef 7f", Wire.message { double(1, Double.MAX_VALUE) })
    }

    @Test
    fun `a nested message is bytes whose length grows to two and three bytes`() {
        assertHex("1a 03 08 96 01", Wire.message { bytes(3, Wire.message { varint(1, 150) }) })
        // The body is the inner field's tag and length and its filler.
        fun nested(filler: Int) = Wire.message { bytes(3, Wire.message { bytes(1, ByteArray(filler) { 0x55 }) }) }
        fun fill(n: Int) = "55".repeat(n)
        assertHex("1a 7f 0a 7d" + fill(125), nested(125))
        assertHex("1a 80 01 0a 7e" + fill(126), nested(126))
        assertHex("1a ff 7f 0a fc 7f" + fill(16380), nested(16380))
        assertHex("1a 80 80 01 0a fd 7f" + fill(16381), nested(16381))
        // Three deep.
        assertHex("0a 06 12 04 1a 02 08 01", Wire.message { bytes(1, Wire.message { bytes(2, Wire.message { bytes(3, Wire.message { varint(1, 1) }) }) }) })
    }

    @Test
    fun `a varint is read back with the offset after it`() {
        fun read(hex: String, at: Int = 0) = Wire.decodeVarint(bytes(hex), at).let { it.value to it.offset }
        assertEquals(0L to 1, read("00"))
        assertEquals(150L to 2, read("96 01 ff"))
        assertEquals(150L to 3, read("ff 96 01", 1))
        assertEquals(Long.MAX_VALUE to 9, read(ff(8) + "7f"))
        assertEquals(-1L to 10, read(ff(9) + "01"))
        assertEquals(Long.MIN_VALUE to 10, read("80".repeat(9) + "01"))
        // Longer than it needs to be is still that value.
        assertEquals(1L to 3, read("81 80 00"))
    }

    @Test
    fun `a cut off or endless varint is refused`() {
        fun refused(hex: String, at: Int = 0) = assertThrows(ProtocolFormatException::class.java) { Wire.decodeVarint(bytes(hex), at) }.message
        assertEquals("truncated varint", refused(""))
        assertEquals("truncated varint", refused("80"))
        assertEquals("truncated varint", refused("01", 1))
        assertEquals("varint too long", refused("80".repeat(10) + "01"))
    }

    @Test
    fun `parse reads every wire type`() {
        val f = Wire.parse(bytes("08 96 01  12 03 00 ff 80  1d 00 00 c0 3f  21 00 00 00 00 00 00 f8 3f  fa ff ff ff 0f 01 61"))
        assertEquals(150, f.varint(1))
        assertHex("00 ff 80", f.bytes(2))
        assertEquals(1.5f, f.float(3), 0f)
        assertEquals(1.5, f.double(4), 0.0)
        assertEquals("a", f.bytes(536_870_911).decodeToString())
        assertEquals(listOf(1, 2, 3, 4, 536_870_911), f.fieldNumbers())
    }

    @Test
    fun `what is not there reads as the default`() {
        val f = Wire.parse(ByteArray(0))
        assertFalse(f.has(1))
        assertEquals(0, f.varint(1)); assertEquals(7, f.varint(1, 7))
        assertHex("", f.bytes(1)); assertHex("09", f.bytes(1, byteArrayOf(9)))
        assertEquals(0f, f.float(1), 0f); assertEquals(2f, f.float(1, 2f), 0f)
        assertEquals(0.0, f.double(1), 0.0); assertEquals(2.0, f.double(1, 2.0), 0.0)
        assertEquals(emptyList<Long>(), f.repeatedVarints(1))
        assertEquals(0, f.repeatedBytes(1).size)
        assertEquals(emptyList<Int>(), f.fieldNumbers())
    }

    @Test
    fun `a field of another wire type is there but reads as the default`() {
        val f = Wire.parse(bytes("08 05"))
        assertTrue(f.has(1))
        assertHex("", f.bytes(1))
        assertEquals(0f, f.float(1), 0f)
        assertEquals(0.0, f.double(1), 0.0)
    }

    @Test
    fun `repeated fields keep their order, and a single read takes the first`() {
        val f = Wire.parse(bytes("10 02  08 05  0a 01 61  08 06  0a 01 62"))
        assertEquals(listOf(5L, 6L), f.repeatedVarints(1))
        assertEquals(listOf("a", "b"), f.repeatedBytes(1).map { it.decodeToString() })
        // protobuf would take the last of a field that should come once; the first is what Visor has always read.
        assertEquals(5, f.varint(1))
        assertEquals("a", f.bytes(1).decodeToString())
        assertEquals("sorted, not in wire order", listOf(1, 2), f.fieldNumbers())
    }

    @Test
    fun `a length past the end takes what is there`() {
        val f = Wire.parse(bytes("08 01  12 05 61 62"))
        assertEquals("ab", f.bytes(2).decodeToString())
        assertHex("", Wire.parse(bytes("12 05")).bytes(2))
        // 2^64 - 1 reads as a negative length.
        assertEquals("ab", Wire.parse(bytes("12 " + ff(9) + "01 61 62")).bytes(2).decodeToString())
    }

    @Test
    fun `a cut off fixed value is left out, and what came before it stands`() {
        val short32 = Wire.parse(bytes("08 01  15 00 00 c0"))
        assertEquals(1, short32.varint(1)); assertFalse(short32.has(2))
        val short64 = Wire.parse(bytes("08 01  11 00 00 00 00 00 00 f8"))
        assertEquals(1, short64.varint(1)); assertFalse(short64.has(2))
    }

    @Test
    fun `parse refuses a cut off varint, groups, unknown wire types and field numbers out of range`() {
        fun refused(hex: String) = assertThrows(ProtocolFormatException::class.java) { Wire.parse(bytes(hex)) }.message
        assertEquals("truncated varint", refused("08"))
        assertEquals("truncated varint", refused("08 80"))
        assertEquals("truncated varint", refused("12"))
        assertEquals("truncated varint", refused("80"))
        assertEquals("unsupported wire type 3 for field 1", refused("0b"))
        assertEquals("unsupported wire type 4 for field 1", refused("0c"))
        assertEquals("unsupported wire type 6 for field 1", refused("0e 01"))
        assertEquals("field number 2147483648 out of range", refused("80 80 80 80 40 01"))
    }
}
