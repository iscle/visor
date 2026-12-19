package com.macedonga.visor.data.glasses.settings

import com.macedonga.visor.data.glasses.protocol.Wire
import com.macedonga.visor.domain.model.settings.ProtoField
import com.macedonga.visor.domain.model.settings.number
import java.io.ByteArrayOutputStream

/** A message read in field order, so whatever an edit does not touch is written back as it was. Null if malformed. */
fun parseProto(data: ByteArray): List<ProtoField>? {
    val out = ArrayList<ProtoField>()
    var at = 0
    try {
        while (at < data.size) {
            val tag = Wire.decodeVarint(data, at)
            at = tag.offset
            val number = (tag.value ushr 3).toInt()
            val type = (tag.value and 7).toInt()
            if (number <= 0) return null
            when (type) {
                0 -> Wire.decodeVarint(data, at).let { out += ProtoField(number, 0, varint = it.value); at = it.offset }
                1, 5 -> {
                    val size = if (type == 1) 8 else 4
                    if (at + size > data.size) return null
                    out += ProtoField(number, type, bytes = data.copyOfRange(at, at + size))
                    at += size
                }
                2 -> {
                    val len = Wire.decodeVarint(data, at)
                    at = len.offset
                    if (len.value < 0 || len.value > data.size - at) return null
                    val end = at + len.value.toInt()
                    out += ProtoField(number, 2, bytes = data.copyOfRange(at, end))
                    at = end
                }
                else -> return null
            }
        }
    } catch (_: Exception) {
        return null
    }
    return out
}

fun encodeProto(fields: List<ProtoField>): ByteArray {
    val out = ByteArrayOutputStream()
    for (f in fields) {
        out.write(Wire.encodeVarint((f.number.toLong() shl 3) or f.wireType.toLong()))
        when (f.wireType) {
            0 -> out.write(Wire.encodeVarintUnsigned(f.varint))
            2 -> {
                out.write(Wire.encodeVarint(f.bytes.size.toLong()))
                out.write(f.bytes)
            }
            else -> out.write(f.bytes)
        }
    }
    return out.toByteArray()
}
