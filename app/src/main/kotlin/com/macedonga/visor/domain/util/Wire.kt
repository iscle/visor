package com.macedonga.visor.domain.util

/** Thrown when bytes that came off the link cannot be read as the format claims. */
class ProtocolFormatException(message: String) : Exception(message)

/**
 * Minimal protobuf-lite primitives: enough to build and parse the link-setup and service messages
 * without a generated stub.
 */
object Wire {

    private val EMPTY = ByteArray(0)

    // --- encode ------------------------------------------------------------

    fun encodeVarint(value: Long): ByteArray {
        require(value >= 0) { "varint must be non-negative, got $value" }
        return encodeVarintUnsigned(value)
    }

    /**
     * A varint whose [value] is read as UNSIGNED, so a `Long` with the high bit set means 2^63 or
     * more rather than a negative number.
     */
    fun encodeVarintUnsigned(value: Long): ByteArray =
        ByteArray(varintSize(value)).also { writeVarint(value, it, 0) }

    private const val MAX_VARINT = 10

    private fun varintSize(value: Long): Int = (64 - (value or 1).countLeadingZeroBits() + 6) / 7

    /** Writes [value] into [out] at [at], and returns the offset just past it. */
    private fun writeVarint(value: Long, out: ByteArray, at: Int): Int {
        var n = at
        var remaining = value
        while (remaining and 0x7FL.inv() != 0L) {
            out[n++] = (remaining.toInt() or 0x80).toByte()
            remaining = remaining ushr 7
        }
        out[n++] = remaining.toByte()
        return n
    }

    /** The message whose fields [build] writes, in the order it writes them. */
    inline fun message(build: Writer.() -> Unit): ByteArray = Writer().apply(build).toByteArray()

    /** Writes fields into one growing buffer. */
    class Writer {
        private var buffer = ByteArray(64)
        private var size = 0

        fun varint(field: Int, value: Long) {
            require(value >= 0) { "varint must be non-negative, got $value" }
            varintUnsigned(field, value)
        }

        fun flag(field: Int, value: Boolean) = varintUnsigned(field, if (value) 1 else 0)

        /** As [varint], but [value] is read as unsigned. See [encodeVarintUnsigned]. */
        fun varintUnsigned(field: Int, value: Long) {
            tag(field, 0)
            put(value)
        }

        /** As [varintUnsigned], but nothing for 0, as the firmware writes it. */
        fun varintNonZero(field: Int, value: Long) {
            if (value != 0L) varintUnsigned(field, value)
        }

        fun bytes(field: Int, value: ByteArray) {
            tag(field, 2)
            put(value.size.toLong())
            raw(value)
        }

        /** A string field, UTF-8. */
        fun string(field: Int, value: String) = bytes(field, value.encodeToByteArray())

        /** A float as protobuf writes it: fixed32, little-endian. */
        fun float(field: Int, value: Float) {
            tag(field, 5)
            littleEndian(value.toRawBits().toLong(), 4)
        }

        /** A double as protobuf writes it: fixed64, little-endian. */
        fun double(field: Int, value: Double) {
            tag(field, 1)
            littleEndian(value.toRawBits(), 8)
        }

        /** A message inside this one. */
        inline fun message(field: Int, build: Writer.() -> Unit) {
            val start = open(field)
            build()
            close(start)
        }

        /** Fields already encoded, as they are. */
        fun raw(fields: ByteArray) {
            reserve(fields.size)
            fields.copyInto(buffer, size)
            size += fields.size
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)

        @PublishedApi
        internal fun open(field: Int): Int {
            tag(field, 2)
            return size
        }

        // The length goes in front once it is known, and most take one byte.
        @PublishedApi
        internal fun close(start: Int) {
            val length = size - start
            val width = varintSize(length.toLong())
            reserve(width)
            buffer.copyInto(buffer, start + width, start, size)
            size = start
            put(length.toLong())
            size += length
        }

        private fun tag(field: Int, wireType: Int) {
            val key = (field.toLong() shl 3) or wireType.toLong()
            require(key >= 0) { "field number must be non-negative, got $field" }
            put(key)
        }

        private fun put(value: Long) {
            reserve(MAX_VARINT)
            size = writeVarint(value, buffer, size)
        }

        private fun littleEndian(bits: Long, bytes: Int) {
            reserve(bytes)
            repeat(bytes) { i -> buffer[size++] = (bits ushr (8 * i)).toByte() }
        }

        private fun reserve(more: Int) {
            if (size + more > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + more))
        }
    }

    // --- decode ------------------------------------------------------------

    /** A varint and the offset just past it. */
    data class VarintResult(val value: Long, val offset: Int)

    /** A varint and the offset just past it; at most 64 bits. */
    fun decodeVarint(data: ByteArray, offset: Int): VarintResult {
        var result = 0L
        var shift = 0
        var at = offset
        while (true) {
            if (at >= data.size) throw ProtocolFormatException("truncated varint")
            val b = data[at].toInt() and 0xFF
            at += 1
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return VarintResult(result, at)
            shift += 7
            if (shift >= 64) throw ProtocolFormatException("varint too long")
        }
    }

    /** A parsed protobuf message: field number to the list of values read for it, in wire order. */
    class Fields internal constructor() {

        private val byField = LinkedHashMap<Int, MutableList<Pair<Int, Any>>>()

        internal fun add(fieldNumber: Int, wireType: Int, value: Any) {
            byField.getOrPut(fieldNumber) { mutableListOf() }.add(wireType to value)
        }

        /** The first length-delimited value for [fn], or [default]. */
        fun bytes(fn: Int, default: ByteArray = EMPTY): ByteArray {
            byField[fn]?.forEach { (wireType, value) ->
                if (wireType == 2) return value as ByteArray
            }
            return default
        }

        /** The first varint value for [fn], or [default]. */
        fun varint(fn: Int, default: Long = 0): Long {
            byField[fn]?.forEach { (wireType, value) ->
                if (wireType == 0) return value as Long
            }
            return default
        }

        /** The first fixed32 value for [fn] as a float, or [default]. */
        fun float(fn: Int, default: Float = 0f): Float {
            byField[fn]?.forEach { (wireType, value) ->
                if (wireType == 5) return Float.fromBits(value as Int)
            }
            return default
        }

        /** The first fixed64 value for [fn] as a double, or [default]. */
        fun double(fn: Int, default: Double = 0.0): Double {
            byField[fn]?.forEach { (wireType, value) ->
                if (wireType == 1) return Double.fromBits(value as Long)
            }
            return default
        }

        fun repeatedBytes(fn: Int): List<ByteArray> =
            byField[fn].orEmpty().filter { it.first == 2 }.map { it.second as ByteArray }

        fun repeatedVarints(fn: Int): List<Long> =
            byField[fn].orEmpty().filter { it.first == 0 }.map { it.second as Long }

        fun has(fn: Int): Boolean = byField.containsKey(fn)

        /** Field numbers, sorted. */
        fun fieldNumbers(): List<Int> = byField.keys.sorted()
    }

    private fun littleEndian(data: ByteArray, at: Int, size: Int): Long {
        var v = 0L
        for (i in size - 1 downTo 0) v = (v shl 8) or (data[at + i].toLong() and 0xFF)
        return v
    }

    /** Parse a flat protobuf message: varint, fixed and length-delimited fields. */
    fun parse(data: ByteArray): Fields {
        val fields = Fields()
        var offset = 0
        val n = data.size
        while (offset < n) {
            val key = decodeVarint(data, offset)
            offset = key.offset
            val fieldNumberLong = key.value ushr 3
            if (fieldNumberLong > Int.MAX_VALUE) {
                throw ProtocolFormatException("field number $fieldNumberLong out of range")
            }
            val fieldNumber = fieldNumberLong.toInt()
            when ((key.value and 0x07L).toInt()) {
                0 -> {
                    val value = decodeVarint(data, offset)
                    offset = value.offset
                    fields.add(fieldNumber, 0, value.value)
                }

                2 -> {
                    val length = decodeVarint(data, offset)
                    offset = length.offset
                    // A length past the end takes what is there and ends the parse.
                    val remaining = (n - offset).toLong()
                    val fits = length.value in 0..remaining
                    val take = if (fits) length.value.toInt() else remaining.toInt()
                    fields.add(fieldNumber, 2, data.copyOfRange(offset, offset + take))
                    offset = if (fits) offset + take else n
                }

                5 -> {   // fixed32, little-endian
                    if (offset + 4 <= n) fields.add(fieldNumber, 5, littleEndian(data, offset, 4).toInt())
                    offset += 4
                }
                1 -> {   // fixed64, little-endian
                    if (offset + 8 <= n) fields.add(fieldNumber, 1, littleEndian(data, offset, 8))
                    offset += 8
                }
                else -> throw ProtocolFormatException(
                    "unsupported wire type ${key.value and 0x07L} for field $fieldNumber"
                )
            }
        }
        return fields
    }
}
