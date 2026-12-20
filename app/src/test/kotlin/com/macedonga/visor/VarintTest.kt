package com.macedonga.visor

import com.macedonga.visor.data.glasses.protocol.ProtocolFormatException
import com.macedonga.visor.data.glasses.protocol.Varint
import org.junit.Assert.*
import org.junit.Test

/** Varints against the encoding's rules (protobuf.dev/programming-guides/encoding): every byte here is worked out from them. */
class VarintTest {
    private fun assertHex(expected: String, actual: ByteArray) = assertEquals(expected.replace(" ", ""), actual.toHexString())
    private fun bytes(hex: String) = hex.replace(" ", "").hexToByteArray()
    private fun ff(n: Int) = "ff".repeat(n)

    @Test
    fun `varints take seven bits a byte, low bits first`() {
        assertHex("00", Varint.encode(0))
        assertHex("01", Varint.encode(1))
        assertHex("7f", Varint.encode(127))
        assertHex("80 01", Varint.encode(128))
        assertHex("96 01", Varint.encode(150))
        assertHex("ff 7f", Varint.encode(16383))
        assertHex("80 80 01", Varint.encode(16384))
        assertHex("ff ff ff ff 07", Varint.encode(Int.MAX_VALUE.toLong()))
        assertHex("80 80 80 80 08", Varint.encode(1L shl 31))
        assertHex(ff(8) + "7f", Varint.encode(Long.MAX_VALUE))
    }

    @Test
    fun `an unsigned varint carries the high bit in a tenth byte`() {
        assertHex("80".repeat(9) + "01", Varint.encode(Long.MIN_VALUE))
        assertHex(ff(9) + "01", Varint.encode(-1))
        assertHex("fe" + ff(8) + "01", Varint.encode(-2))
        assertHex("00", Varint.encode(0))
    }

    @Test
    fun `a varint is read back with the offset after it`() {
        fun read(hex: String, at: Int = 0) = Varint.decode(bytes(hex), at).let { it.value to it.offset }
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
        fun refused(hex: String, at: Int = 0) = assertThrows(ProtocolFormatException::class.java) { Varint.decode(bytes(hex), at) }.message
        assertEquals("truncated varint", refused(""))
        assertEquals("truncated varint", refused("80"))
        assertEquals("truncated varint", refused("01", 1))
        assertEquals("varint too long", refused("80".repeat(10) + "01"))
    }
}
