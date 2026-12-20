package com.macedonga.visor.domain.util

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * JSON as Visor reads and writes it. Reading forgives what servers, models and older files do: unknown names, comments,
 * a null where a value has a default. Writing leaves out nulls, and keeps defaults, as the other side does not know them.
 */
val VisorJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
    allowTrailingComma = true
    allowComments = true
}

/** Reads a value some servers and models write as another type. Null when [read] cannot make one of it. */
abstract class LooseSerializer<T : Any>(
    private val strict: KSerializer<T>,
    private val fallback: T
) : KSerializer<T> {
    abstract fun read(text: String): T?

    override val descriptor = strict.descriptor
    override fun serialize(encoder: Encoder, value: T) = strict.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): T =
        when (val e = (decoder as JsonDecoder).decodeJsonElement()) {
            is JsonNull -> fallback
            is JsonPrimitive -> read(e.content) ?: fallback
            else -> read(e.toString()) ?: fallback
        }
}

/** Text, or any other value as its text. */
object LooseString : LooseSerializer<String>(String.serializer(), "") {
    override fun read(text: String) = text
}

/** A whole number, also from "12" or 1.9. */
object LooseLong : LooseSerializer<Long>(Long.serializer(), 0) {
    override fun read(text: String) = text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong()
}

object LooseInt : LooseSerializer<Int>(Int.serializer(), 0) {
    override fun read(text: String) = LooseLong.read(text)?.toInt()
}

object LooseDouble : LooseSerializer<Double>(Double.serializer(), 0.0) {
    override fun read(text: String) = text.toDoubleOrNull()
}

/** True or false, also as text. A 1 is neither. */
object LooseBoolean : LooseSerializer<Boolean>(Boolean.serializer(), false) {
    override fun read(text: String) = text.lowercase().toBooleanStrictOrNull()
}

/** A list that loses only the entries that do not read, and is empty when it is no list. */
class LooseList<T>(private val entry: KSerializer<T>) : KSerializer<List<T>> {
    private val strict = ListSerializer(entry)
    override val descriptor = strict.descriptor
    override fun serialize(encoder: Encoder, value: List<T>) = strict.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): List<T> {
        val json = decoder as JsonDecoder
        return (json.decodeJsonElement() as? JsonArray).orEmpty()
            .mapNotNull { runCatching { json.json.decodeFromJsonElement(entry, it) }.getOrNull() }
    }
}

/** Values by name that lose only the ones that do not read, and are empty when they are no object. */
class LooseMap<V>(key: KSerializer<String>, private val value: KSerializer<V>) :
    KSerializer<Map<String, V>> {
    private val strict = MapSerializer(key, value)
    override val descriptor = strict.descriptor
    override fun serialize(encoder: Encoder, value: Map<String, V>) =
        strict.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): Map<String, V> {
        val json = decoder as JsonDecoder
        return (json.decodeJsonElement() as? JsonObject).orEmpty().mapNotNull { (name, e) ->
            runCatching { name to json.json.decodeFromJsonElement(value, e) }.getOrNull()
        }.toMap()
    }
}
