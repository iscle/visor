package com.macedonga.visor.domain.model.assistant

internal const val ANTHROPIC_API = "https://api.anthropic.com/v1"

/** A model the provider offers: its id, the name it gives it, and when it came out (epoch seconds, 0 unknown). */
data class ModelInfo(val id: String, val name: String, val created: Long)

/** Why a list could not be had: the key was refused, or anything else, with the provider's words. */
class ModelsError(val refused: Boolean, message: String, val why: Refusal? = null) : Exception(message)
