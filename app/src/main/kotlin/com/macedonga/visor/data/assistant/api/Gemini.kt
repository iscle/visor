package com.macedonga.visor.data.assistant.api

import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
internal data class GeminiRequest(
    val systemInstruction: GeminiTurn,
    val contents: List<JsonElement>,
    val generationConfig: Config,
    val tools: List<GeminiTool>?,
    val toolConfig: ToolConfig?,
) {
    @Serializable
    data class Config(val maxOutputTokens: Int, val thinkingConfig: GeminiThinking? = null)

    @Serializable
    class ToolConfig(val includeServerSideToolInvocations: Boolean?, val functionCallingConfig: Calling = Calling("VALIDATED"))

    @Serializable
    class Calling(val mode: String)
}

@Serializable
internal class GeminiThinking(val thinkingLevel: String)

@Serializable
internal class GeminiTurn(val parts: List<GeminiPart>, val role: String? = null)

/** One of these at a time. */
@Serializable
internal class GeminiPart(val text: String? = null, val inlineData: GeminiData? = null, val functionResponse: GeminiResult? = null)

/** [data] is base64. */
@Serializable
internal class GeminiData(
    @Serializable(LooseString::class) val mimeType: String = "", @Serializable(LooseString::class) val data: String = "",
)

/** What a function gave back: [response] has a "result" or an "error". */
@Serializable
internal class GeminiResult(val name: String, val response: Map<String, String>, val id: String?) {
    constructor(call: GeminiCall, result: ToolResult) :
        this(call.name, mapOf((if (result.isError) "error" else "result") to result.text), call.id.ifEmpty { null })
}

@Serializable
internal class GeminiTool(val functionDeclarations: List<GeminiFunction>? = null, val googleSearch: Empty? = null)

/** [parameters] in the subset of JSON Schema Gemini reads; none for a function without inputs. */
@Serializable
internal class GeminiFunction(val name: String, val description: String, val parameters: JsonObject? = null)

/** {}: something switched on, with nothing to say about it. */
@Serializable
internal class Empty

@Serializable
internal class GeminiAnswer(
    @Serializable(LooseList::class) val candidates: List<Candidate> = emptyList(),
    val promptFeedback: Feedback? = null,
) {
    /** [content] goes back as it came, with its thought signatures; [GeminiSaid] is what Visor reads of it. */
    @Serializable
    class Candidate(val content: JsonObject? = null, @Serializable(LooseString::class) val finishReason: String = "")

    @Serializable
    class Feedback(@Serializable(LooseString::class) val blockReason: String = "")
}

@Serializable
internal class GeminiSaid(@Serializable(LooseList::class) val parts: List<Part> = emptyList()) {
    @Serializable
    class Part(
        @Serializable(LooseString::class) val text: String = "",
        @Serializable(LooseBoolean::class) val thought: Boolean = false,
        val inlineData: GeminiData? = null,
        val functionCall: GeminiCall? = null,
    )
}

@Serializable
internal class GeminiCall(
    @Serializable(LooseString::class) val name: String = "",
    @Serializable(LooseString::class) val id: String = "",
    private val args: JsonElement? = null,
) {
    val arguments: JsonObject get() = args as? JsonObject ?: JsonObject(emptyMap())
}
