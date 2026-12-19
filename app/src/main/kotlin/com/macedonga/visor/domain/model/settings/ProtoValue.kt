package com.macedonga.visor.domain.model.settings

import com.macedonga.visor.domain.util.objects
import org.json.JSONArray
import org.json.JSONObject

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

fun parseSchema(o: JSONObject): ProtoSchema? {
    val root = o.optString("root").ifEmpty { return null }
    val messages = o.optJSONObject("messages") ?: return null
    val enums = o.optJSONObject("enums") ?: JSONObject()
    return ProtoSchema(
        root = root,
        messages = messages.keys().asSequence().associateWith { name ->
            val a: JSONArray = messages.getJSONArray(name)
            a.objects().map {
                ProtoFieldSpec(it.getInt("n"), it.getString("label"), it.getString("type"), it.optString("ref").ifEmpty { null }, it.optBoolean("repeated"))
            }
        },
        enums = enums.keys().asSequence().associateWith { name ->
            val a = enums.getJSONArray(name)
            a.objects().map { Control.Option(it.getString("v"), it.getString("label")) }
        },
        readOnly = o.optBoolean("read_only"),
    )
}
