package com.macedonga.visor.data.glasses.protocol

/** Thrown when bytes that came off the link cannot be read as the format claims. */
class ProtocolFormatException(message: String) : Exception(message)

/** Base 128 varints, low bits first: how Thrift's compact protocol writes its numbers. */
object Varint {

    /** A varint and the offset just past it. */
    data class Read(val value: Long, val offset: Int)

    /** The varint at [offset]; at most 64 bits. */
    fun decode(data: ByteArray, offset: Int): Read {
        var result = 0L
        var shift = 0
        var at = offset
        while (true) {
            if (at >= data.size) throw ProtocolFormatException("truncated varint")
            val b = data[at].toInt() and 0xFF
            at += 1
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return Read(result, at)
            shift += 7
            if (shift >= 64) throw ProtocolFormatException("varint too long")
        }
    }

    /** [value] as unsigned, so a negative one takes ten bytes. */
    fun encode(value: Long): ByteArray {
        val out = ByteArray((64 - (value or 1).countLeadingZeroBits() + 6) / 7)
        var rest = value
        for (i in out.indices) {
            out[i] = ((rest.toInt() and 0x7F) or (if (i < out.lastIndex) 0x80 else 0)).toByte()
            rest = rest ushr 7
        }
        return out
    }
}
