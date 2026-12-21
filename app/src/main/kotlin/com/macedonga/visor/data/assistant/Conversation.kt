package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.api.FunctionTool
import com.macedonga.visor.data.assistant.api.GeminiFunction
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import kotlinx.serialization.json.JsonObject

/** One question, its answer and what the tools did for it: the conversation behind the next question. */
data class Exchange(
    val question: String,
    val answer: String,
    val actions: List<ToolAction> = emptyList()
) {
    /** The question as the model reads it later: a turn sent as audio has no transcript. */
    fun asked(): String = question.ifBlank { "(spoken question)" }

    /** The answer as the model reads it later: with Visor's note of what the tools did, so words alone never pass for an action. */
    fun told(): String = if (actions.isEmpty()) answer else
        answer + " [Visor: " + actions.joinToString("; ") { "${it.server.ifEmpty { "Phone" }} · ${it.what}, " + if (it.ok) "done" else "failed" } + "]"
}

/**
 * An answer, what the model chose to remember while giving it, and what it did with the person's tools. [ends]: the
 * model ended the conversation, so the glasses should stop listening after the answer. [heardAudio]: the model answered
 * from the recorded question rather than a transcript.
 */
data class Reply(
    val text: String,
    val remembered: List<String> = emptyList(),
    val actions: List<ToolAction> = emptyList(),
    val ends: Boolean = false,
    val heardAudio: Boolean = false,
)

/** Who the answer is for: spoken by the glasses, or read on the phone. */
enum class Audience { GLASSES, PHONE }

internal class LiveToolOutcome(
    val result: ToolResult,
    val photo: ByteArray?,
    val remembered: List<String>,
    val actions: List<ToolAction>,
)

internal class LiveToolset(
    val instructions: String,
    val functions: List<FunctionTool>,
    val geminiFunctions: List<GeminiFunction>,
    val call: suspend (name: String, input: JsonObject, latestFrame: ByteArray?) -> LiveToolOutcome,
)
