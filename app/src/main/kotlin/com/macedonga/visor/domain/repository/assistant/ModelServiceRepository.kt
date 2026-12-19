package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.ModelInfo

/** What the model and speech services offer. */
interface ModelServiceRepository {
    /** The models [config]'s service lists, which also checks its key. A ChatGPT plan answers only [withPlan]. */
    suspend fun models(config: AssistantConfig, withPlan: Boolean = false): List<ModelInfo>

    /** The voices [config]'s speech service lists. */
    suspend fun voices(config: AssistantConfig): List<String>

    /** Says [line] with [config]'s speech service on the phone. */
    suspend fun preview(config: AssistantConfig, line: String)
}
