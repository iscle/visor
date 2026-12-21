package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement

/*
 * What the model services read and write. Lists that mix kinds (messages, content, tools) are JSON elements, each made
 * from its class by [element]: the model's own turns go back among them exactly as they came.
 */

internal inline fun <reified T> T.toElement(): JsonElement = VisorJson.encodeToJsonElement(this)

@Serializable
internal class TextMessage(val role: String, val content: String)

@Serializable
internal class PartsMessage(val role: String, val content: List<JsonElement>)

@Serializable
internal class TextPart(val text: String) {
    val type = "text"
}

/** What its type alone says: a tool the service runs itself, an event without content. */
@Serializable
internal class Typed(val type: String)

@Serializable
private class Refused(val error: Detail) {
    @Serializable
    class Detail(@Serializable(LooseString::class) val message: String? = null)
}

/** What a refusal says, when it is worded as these services word theirs: {"error": {"message"}}. */
internal fun String.errorMessage(): String? = runCatching { VisorJson.decodeFromString<Refused>(this@errorMessage).error.message }.getOrNull()

/** A tool's arguments from the text a model wrote them as; none when that is no object. */
internal fun String.toArguments(): JsonObject =
    runCatching { VisorJson.parseToJsonElement(this@toArguments) as JsonObject }.getOrDefault(JsonObject(emptyMap()))
