package com.macedonga.visor.data.glasses.protocol

/** Thrown when bytes that came off the link cannot be read as the format claims. */
class ProtocolFormatException(message: String) : Exception(message)

/** A base 128 varint, low bits first, as Thrift's compact protocol writes its numbers: its [value] and the offset just past it. */
data class Varint(val value: Long, val offset: Int)

/** The varint at [offset]; at most 64 bits. */
fun ByteArray.varintAt(offset: Int): Varint {
    var result = 0L
    var shift = 0
    var at = offset
    while (true) {
        if (at >= size) throw ProtocolFormatException("truncated varint")
        val b = this[at].toInt() and 0xFF
        at += 1
        result = result or ((b and 0x7F).toLong() shl shift)
        if (b and 0x80 == 0) return Varint(result, at)
        shift += 7
        if (shift >= 64) throw ProtocolFormatException("varint too long")
    }
}

/** This value as an unsigned varint, so a negative one takes ten bytes. */
fun Long.toVarint(): ByteArray {
    val out = ByteArray((64 - (this or 1).countLeadingZeroBits() + 6) / 7)
    var rest = this
    for (i in out.indices) {
        out[i] = ((rest.toInt() and 0x7F) or (if (i < out.lastIndex) 0x80 else 0)).toByte()
        rest = rest ushr 7
    }
    return out
}
