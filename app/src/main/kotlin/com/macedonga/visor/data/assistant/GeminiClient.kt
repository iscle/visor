package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.GeminiClient.Companion.geminiSchema
import com.macedonga.visor.data.assistant.ModelHttp.Companion.MAX_TOOL_ROUNDS
import com.macedonga.visor.data.assistant.ModelHttp.Companion.REASONING_REFUSED
import com.macedonga.visor.data.assistant.ModelHttp.Companion.THINKING_TOKENS
import com.macedonga.visor.data.assistant.TurnTools.Companion.PHOTO_TOOL
import com.macedonga.visor.data.assistant.api.Empty
import com.macedonga.visor.data.assistant.api.GeminiAnswer
import com.macedonga.visor.data.assistant.api.GeminiData
import com.macedonga.visor.data.assistant.api.GeminiFunction
import com.macedonga.visor.data.assistant.api.GeminiPart
import com.macedonga.visor.data.assistant.api.GeminiRequest
import com.macedonga.visor.data.assistant.api.GeminiResult
import com.macedonga.visor.data.assistant.api.GeminiSaid
import com.macedonga.visor.data.assistant.api.GeminiThinking
import com.macedonga.visor.data.assistant.api.GeminiTool
import com.macedonga.visor.data.assistant.api.GeminiTurn
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Gemini's own API, the one with Google Search and native audio. Search and Visor's tools go together from Gemini 3,
 * the model's turns going back exactly as they came, with their thought signatures; an older model refuses the pair,
 * and answer() then asks without search. What a server refused goes in [refused].
 */
internal class GeminiClient(
    private val http: ModelHttp,
    private val tools: TurnTools,
    private val refused: MutableSet<String>,
) {
    suspend fun ask(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        audio: ByteArray?,
        tokens: Int,
        search: Boolean,
        turn: Turn?,
    ): String {
        val id = model.removePrefix("models/")
        val url = "$GEMINI_API/models/$id:generateContent"
        val headers = mapOf("x-goog-api-key" to c.apiKey)
        val contents = past.flatMapTo(ArrayList<JsonElement>()) {
            listOf(
                (GeminiTurn(listOf(GeminiPart(it.asked())), "user")).toElement(),
                (GeminiTurn(listOf(GeminiPart(it.told())), "model")).toElement()
            )
        }
        contents += (GeminiTurn(
                listOfNotNull(
                    image?.let(::geminiImage),
                    audio?.let { GeminiPart(inlineData = GeminiData("audio/wav", it.base64())) },
                    GeminiPart(question)
                ), "user"
            )).toElement()
        val functions = turn?.let { tools.specs(c, it) }.orEmpty().map(ToolSpec::geminiFunction)
        val offered = listOfNotNull(
            if (search) GeminiTool(googleSearch = Empty()) else null,
            if (functions.isEmpty()) null else GeminiTool(functionDeclarations = functions),
        )
        // Gemini 2 thinks as it sees fit; from Gemini 3 a level keeps a spoken answer quick.
        val thinkingKey = "gemini $id"
        val levels = !id.startsWith("gemini-2") && thinkingKey !in refused
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            val body = GeminiRequest(
                GeminiTurn(listOf(GeminiPart(system))),
                contents,
                GeminiRequest.Config(tokens + THINKING_TOKENS),
                offered.ifEmpty { null },
                if (functions.isEmpty()) null else GeminiRequest.ToolConfig(
                    includeServerSideToolInvocations = if (search) true else null
                ),
            )

            suspend fun ask(b: GeminiRequest) = VisorJson.decodeFromString<GeminiAnswer>(
                http.post(
                    url,
                    headers,
                    VisorJson.encodeToString(b)
                )
            )

            val answer = if (!levels || thinkingKey in refused) ask(body) else try {
                ask(
                    body.copy(
                        generationConfig = body.generationConfig.copy(
                            thinkingConfig = GeminiThinking(
                                "low"
                            )
                        )
                    )
                )
            } catch (error: IllegalStateException) {
                if (!REASONING_REFUSED.containsMatchIn(error.message.orEmpty())) throw error
                refused += thinkingKey
                ask(body)
            }
            val candidate = answer.candidates.firstOrNull()
                ?: error("the model gave no answer" + (answer.promptFeedback?.let { " (${it.blockReason})" }
                    ?: ""))
            val parts =
                candidate.content?.let { VisorJson.decodeFromJsonElement<GeminiSaid>(it) }?.parts.orEmpty()
            val text = parts.filter { !it.thought }.joinToString("") { it.text }
            if (text.isNotBlank()) said = text
            val calls = parts.mapNotNull { it.functionCall }
            check(said.isNotBlank() || calls.isNotEmpty() || candidate.finishReason != "MAX_TOKENS") { "the model used its whole answer thinking" }
            if (calls.isEmpty() || turn == null) return said
            contents += checkNotNull(candidate.content)
            val results = ArrayList<GeminiPart>()
            var photo: ByteArray? = null
            for (call in calls) {
                val out = tools.run(call.name, call.arguments, turn)
                results += GeminiPart(functionResponse = GeminiResult(call, out))
                if (call.name == PHOTO_TOOL && !out.isError) photo = turn.photo
            }
            photo?.let { results += geminiImage(it) }
            contents += GeminiTurn(results, "user").toElement()
        }
        return said
    }

    private fun geminiImage(image: ByteArray) =
        GeminiPart(inlineData = GeminiData("image/jpeg", image.base64()))

    companion object {
        private const val GEMINI_API = "https://generativelanguage.googleapis.com/v1beta"

        private val GEMINI_KEYS = setOf(
            "type",
            "format",
            "description",
            "nullable",
            "enum",
            "properties",
            "required",
            "items",
            "anyOf",
            "minimum",
            "maximum",
            "minItems",
            "maxItems",
            "minLength",
            "maxLength",
            "pattern",
        )

        /**
         * A tool's JSON Schema in the OpenAPI subset Gemini reads: unknown keywords go, a ["x", "null"] type becomes
         * nullable x, a const an enum. Null for a tool without inputs, which Gemini wants with no parameters at all.
         */
        fun geminiSchema(schema: JsonObject, top: Boolean = true): JsonObject? {
            val out = LinkedHashMap<String, JsonElement>()
            val type = schema["type"]
            if (type is JsonArray) {
                val kinds = type.map(::textOf)
                kinds.firstOrNull { it != "null" }?.let { out["type"] = JsonPrimitive(it) }
                if ("null" in kinds) out["nullable"] = JsonPrimitive(true)
            } else if (type is JsonPrimitive && type.isString) out["type"] = type
            schema["const"]?.let { out["enum"] = JsonArray(listOf(JsonPrimitive(textOf(it)))) }
            for ((key, value) in schema) {
                if (key !in GEMINI_KEYS || key == "type") continue
                when (key) {
                    "properties" -> (value as? JsonObject).orEmpty()
                        .mapNotNull { (name, p) ->
                            (p as? JsonObject)?.let {
                                geminiSchema(
                                    it,
                                    false
                                )
                            }?.let { name to it }
                        }
                        .takeIf { it.isNotEmpty() }
                        ?.let { out["properties"] = JsonObject(it.toMap()) }

                    "items" -> (value as? JsonObject)?.let { geminiSchema(it, false) }
                        ?.let { out["items"] = it }

                    "anyOf" -> (value as? JsonArray).orEmpty()
                        .mapNotNull { one -> (one as? JsonObject)?.let { geminiSchema(it, false) } }
                        .takeIf { it.isNotEmpty() }?.let { out["anyOf"] = JsonArray(it) }
                    // Gemini's enums are strings.
                    "enum" -> (value as? JsonArray)?.let { a ->
                        out["enum"] = JsonArray(a.map { JsonPrimitive(textOf(it)) })
                    }

                    else -> out[key] = value
                }
            }
            val props = out["properties"] as? JsonObject
            (out["required"] as? JsonArray)?.let { r ->
                val kept = r.filter { props != null && textOf(it) in props }
                if (kept.isNotEmpty()) out["required"] = JsonArray(kept) else out.remove("required")
            }
            if (top && props == null) return null
            if (props == null && out["type"] == JsonPrimitive("object")) out.remove("required")
            return JsonObject(out)
        }

        private fun textOf(value: JsonElement) =
            if (value is JsonPrimitive) value.content else value.toString()
    }
}

internal fun ToolSpec.geminiFunction() = GeminiFunction(name, help, geminiSchema(schema))
