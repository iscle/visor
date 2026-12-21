package com.macedonga.visor.domain.model.assistant

internal const val ANTHROPIC_API = "https://api.anthropic.com/v1"

/** A model the provider offers: its id, the name it gives it, and when it came out (epoch seconds, 0 unknown). */
data class ModelInfo(val id: String, val name: String, val created: Long)

/** Why a list could not be had, with the provider's words. */
class ModelsError(val failure: ModelsFailure, message: String) : Exception(message) {
    /** [refused] for a 401 or 403; [why] when Visor knows what the person can do about it. */
    constructor(refused: Boolean, message: String, why: Refusal? = null) :
        this(if (refused) ModelsFailure.KeyRefused(why) else ModelsFailure.Other(why), message)
}

/** The provider refused the key, or anything else; [why] when Visor knows what the person can do about it. */
sealed interface ModelsFailure {
    val why: Refusal?

    data class KeyRefused(override val why: Refusal?) : ModelsFailure
    data class Other(override val why: Refusal?) : ModelsFailure
}
