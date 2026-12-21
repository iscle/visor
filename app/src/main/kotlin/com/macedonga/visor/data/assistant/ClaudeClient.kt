package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.ModelHttp.Companion.MAX_TOOL_ROUNDS
import com.macedonga.visor.data.assistant.ModelHttp.Companion.THINKING_TOKENS
import com.macedonga.visor.data.assistant.TurnTools.Companion.PHOTO_TOOL
import com.macedonga.visor.data.assistant.api.ClaudeAnswer
import com.macedonga.visor.data.assistant.api.ClaudeBlock
import com.macedonga.visor.data.assistant.api.ClaudeImage
import com.macedonga.visor.data.assistant.api.ClaudeRequest
import com.macedonga.visor.data.assistant.api.ClaudeSearch
import com.macedonga.visor.data.assistant.api.ClaudeTool
import com.macedonga.visor.data.assistant.api.ClaudeToolResult
import com.macedonga.visor.data.assistant.api.PartsMessage
import com.macedonga.visor.data.assistant.api.TextPart
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.domain.model.assistant.ANTHROPIC_API
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/** Anthropic's Messages API, with its web search and Visor's tools. */
internal class ClaudeClient(private val http: ModelHttp, private val tools: TurnTools) {
    suspend fun ask(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        tokens: Int,
        webSearch: Boolean,
        turn: Turn?,
    ): String {
        val messages = past.asMessages()
        messages += (PartsMessage(
                "user",
                listOfNotNull(
                    image?.let { ClaudeImage(it.base64()).toElement() },
                    TextPart(question).toElement()
                )
            )).toElement()
        val offered = buildList {
            if (webSearch) add(ClaudeSearch(maxUses = 2).toElement())
            turn?.let { tools.specs(c, it) }.orEmpty()
                .mapTo(this) { ClaudeTool(it.name, it.help, it.schema).toElement() }
        }
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            // Current models think before they answer, and the thinking counts toward max_tokens.
            val body = ClaudeRequest(
                model,
                tokens + THINKING_TOKENS,
                system,
                messages,
                offered.ifEmpty { null })
            val answer = VisorJson.decodeFromString<ClaudeAnswer>(
                http.post(
                    "$ANTHROPIC_API/messages",
                    c.apiKey.anthropicHeaders(),
                    VisorJson.encodeToString(body)
                )
            )
            val blocks = answer.content.map { VisorJson.decodeFromJsonElement<ClaudeBlock>(it) }
            // With web search the answer is split into several text blocks around the citations.
            val text = blocks.filter { it.type == "text" }.joinToString("") { it.text }
            if (text.isNotBlank()) said = text
            val uses = blocks.filter { it.type == "tool_use" }
            check(said.isNotBlank() || answer.stopReason != "max_tokens") { "the model used its whole answer thinking" }
            if (answer.stopReason != "tool_use" || uses.isEmpty() || turn == null) return said
            messages += PartsMessage("assistant", answer.content).toElement()
            val results = uses.map { use ->
                val out =
                    tools.run(use.name, use.input as? JsonObject ?: JsonObject(emptyMap()), turn)
                val result = if (use.name == PHOTO_TOOL && !out.isError) {
                    JsonArray(
                        listOf(
                            TextPart(out.text).toElement(),
                            (ClaudeImage(checkNotNull(turn.photo).base64())).toElement()
                        )
                    )
                } else JsonPrimitive(out.text)
                (ClaudeToolResult(use.id, result, if (out.isError) true else null)).toElement()
            }
            messages += PartsMessage("user", results).toElement()
        }
        return said
    }
}
