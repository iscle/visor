package com.macedonga.visor.domain.util

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

/** A value that does not read is a missing one, where [LooseSerializer] makes it 0 or false. */
abstract class OrNullSerializer<T : Any>(private val loose: LooseSerializer<T>) : KSerializer<T?> {
    override val descriptor = loose.descriptor.nullable
    override fun serialize(encoder: Encoder, value: T?) = if (value == null) encoder.encodeNull() else loose.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): T? = readOrNull(loose, (decoder as JsonDecoder).decodeJsonElement())
}

/** A value that must be there, whatever type it came as: one that does not read fails what it is in, and so does a null. */
abstract class SureSerializer<T : Any>(private val loose: LooseSerializer<T>) : KSerializer<T> {
    // Called nullable so that a null comes here, and does not pass for a missing value.
    override val descriptor = loose.descriptor.nullable
    override fun serialize(encoder: Encoder, value: T) = loose.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): T {
        val json = (decoder as JsonDecoder).decodeJsonElement()
        return readOrNull(loose, json) ?: throw SerializationException("$json does not read")
    }
}

private fun <T : Any> readOrNull(loose: LooseSerializer<T>, json: JsonElement): T? = when (json) {
    is JsonNull -> null
    is JsonPrimitive -> loose.read(json.content)
    else -> loose.read(json.toString())
}

/** Writes a whole number without ".0", as Meta's side and the files before have it. */
object PlainDouble : LooseSerializer<Double>(Double.serializer(), 0.0) {
    override fun read(text: String) = LooseDouble.read(text)
    override fun serialize(encoder: Encoder, value: Double) {
        val whole = value.toLong()
        if (whole.toDouble() == value) encoder.encodeLong(whole) else encoder.encodeDouble(value)
    }
}

/** An object, or an empty one where something else stands: [strict]'s class needs a default for every field. */
abstract class LooseObject<T : Any>(strict: KSerializer<T>) : JsonTransformingSerializer<T>(strict) {
    override fun transformDeserialize(element: JsonElement) = element as? JsonObject ?: JsonObject(emptyMap())
}

object IntOrNull : OrNullSerializer<Int>(LooseInt)
object LongOrNull : OrNullSerializer<Long>(LooseLong)
object DoubleOrNull : OrNullSerializer<Double>(PlainDouble)
object BooleanOrNull : OrNullSerializer<Boolean>(LooseBoolean)

object SureString : SureSerializer<String>(LooseString)
object SureLong : SureSerializer<Long>(LooseLong)
object SureDouble : SureSerializer<Double>(PlainDouble)

// Short names for fields, all null when missing.
typealias TextField = @Serializable(LooseString::class) String?
typealias IntField = @Serializable(IntOrNull::class) Int?
typealias LongField = @Serializable(LongOrNull::class) Long?
typealias DoubleField = @Serializable(DoubleOrNull::class) Double?
typealias BooleanField = @Serializable(BooleanOrNull::class) Boolean?

/** Entries as their text, without nulls. */
typealias TextsField = @Serializable(LooseList::class) List<@Serializable(SureString::class) String>?

/** [json] with every whole number in it written without a fraction: 2.0 as 2. */
fun JsonElement.wholeNumbers(): JsonElement = when (this) {
    is JsonObject -> JsonObject(this.mapValues { it.value.wholeNumbers() })
    is JsonArray -> JsonArray(this.map(JsonElement::wholeNumbers))
    is JsonNull -> this
    is JsonPrimitive -> {
        val whole = this.content.takeIf { !this@wholeNumbers.isString && it.toLongOrNull() == null }?.toDoubleOrNull()?.takeIf { it == it.toLong().toDouble() }
        if (whole == null) this else JsonPrimitive(whole.toLong())
    }
}
