package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.Refusal

/** What a refusal with status [code] and error body [body] means, from the providers' own wording. */
internal fun Int.refusal(body: String): Refusal? {
    val t = body.lowercase()
    return when {
        // Anthropic and OpenAI answer 401; Gemini answers 400 "API key not valid".
        this == 401 || "api key" in t && ("invalid" in t || "not valid" in t || "incorrect" in t) -> Refusal.KEY
        // OpenAI: 429 insufficient_quota. Anthropic: 400 "credit balance is too low". OpenRouter: 402. xAI: "any credits".
        this == 402 || "insufficient_quota" in t || "credit balance" in t || "insufficient credits" in t || "any credits" in t -> Refusal.CREDIT
        this == 429 -> Refusal.LIMIT
        this == 404 && "model" in t -> Refusal.MODEL
        else -> null
    }
}
