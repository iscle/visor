package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.Refusal

/** What a refusal with status [code] and error body [body] means, from the providers' own wording. */
internal fun refusalOf(code: Int, body: String): Refusal? {
    val t = body.lowercase()
    return when {
        // Anthropic and OpenAI answer 401; Gemini answers 400 "API key not valid".
        code == 401 || "api key" in t && ("invalid" in t || "not valid" in t || "incorrect" in t) -> Refusal.KEY
        // OpenAI: 429 insufficient_quota. Anthropic: 400 "credit balance is too low". OpenRouter: 402. xAI: "any credits".
        code == 402 || "insufficient_quota" in t || "credit balance" in t || "insufficient credits" in t || "any credits" in t -> Refusal.CREDIT
        code == 429 -> Refusal.LIMIT
        code == 404 && "model" in t -> Refusal.MODEL
        else -> null
    }
}
