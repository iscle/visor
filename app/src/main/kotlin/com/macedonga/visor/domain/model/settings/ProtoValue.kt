package com.macedonga.visor.domain.model.settings

import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** One field as it sits in the message: varints in [varint], everything else as raw [bytes]. */
class ProtoField(val number: Int, val wireType: Int, val varint: Long = 0, val bytes: ByteArray = ByteArray(0))

/** The layout of an encoded setting: its messages and enums, from the mapping. */
class ProtoSchema(
    val root: String,
    val messages: Map<String, List<ProtoFieldSpec>>,
    val enums: Map<String, List<Control.Option>>,
    // Status the phone or the glasses keep; shown, not edited.
    val readOnly: Boolean,
)

/** [type] is bool, int, enum, string or message; [ref] names the enum or message. */
class ProtoFieldSpec(val number: Int, val label: String, val type: String, val ref: String?, val repeated: Boolean)

/** The layout [o] holds, or null when it maps nothing. */
fun JsonObject.toProtoSchema(): ProtoSchema? {
    if (this["messages"] !is JsonObject) return null
    val schema = VisorJson.decodeFromJsonElement<SchemaJson>(this)
    return ProtoSchema(
        root = schema.root.ifEmpty { return null },
        messages = schema.messages.mapValues { (_, fields) -> fields.map { ProtoFieldSpec(it.number, it.label, it.type, it.ref.ifEmpty { null }, it.repeated) } },
        enums = schema.enums.mapValues { (_, values) -> values.map { Control.Option(it.value, it.label) } },
        readOnly = schema.readOnly,
    )
}

@Serializable
private class SchemaJson(
    val root: String = "",
    val messages: Map<String, List<FieldJson>>,
    val enums: Map<String, List<EnumJson>> = emptyMap(),
    @SerialName("read_only") val readOnly: Boolean = false,
)

@Serializable
private class FieldJson(@SerialName("n") val number: Int, val label: String, val type: String, val ref: String = "", val repeated: Boolean = false)

@Serializable
private class EnumJson(@SerialName("v") val value: String, val label: String)
