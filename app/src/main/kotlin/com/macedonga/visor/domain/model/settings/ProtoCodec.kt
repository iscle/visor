package com.macedonga.visor.domain.model.settings

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.WireFormat
import java.io.ByteArrayOutputStream

/** A message read in field order, so whatever an edit does not touch is written back as it was. Null if malformed. */
fun parseProto(data: ByteArray): List<ProtoField>? {
    val input = CodedInputStream.newInstance(data)
    val out = ArrayList<ProtoField>()
    try {
        while (!input.isAtEnd) {
            val tag = input.readTag()
            val number = WireFormat.getTagFieldNumber(tag)
            out += when (val type = WireFormat.getTagWireType(tag)) {
                WireFormat.WIRETYPE_VARINT -> ProtoField(number, type, varint = input.readUInt64())
                WireFormat.WIRETYPE_FIXED64 -> ProtoField(number, type, bytes = input.readRawBytes(8))
                WireFormat.WIRETYPE_FIXED32 -> ProtoField(number, type, bytes = input.readRawBytes(4))
                WireFormat.WIRETYPE_LENGTH_DELIMITED -> ProtoField(number, type, bytes = input.readByteArray())
                else -> return null
            }
        }
    } catch (_: InvalidProtocolBufferException) {
        return null
    }
    return out
}

fun encodeProto(fields: List<ProtoField>): ByteArray {
    val bytes = ByteArrayOutputStream()
    val out = CodedOutputStream.newInstance(bytes)
    for (f in fields) {
        out.writeTag(f.number, f.wireType)
        when (f.wireType) {
            WireFormat.WIRETYPE_VARINT -> out.writeUInt64NoTag(f.varint)
            WireFormat.WIRETYPE_LENGTH_DELIMITED -> out.writeByteArrayNoTag(f.bytes)
            else -> out.writeRawBytes(f.bytes)
        }
    }
    out.flush()
    return bytes.toByteArray()
}
