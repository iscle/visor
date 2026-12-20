package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.repository.assistant.ModelServiceRepository
import javax.inject.Inject

class ModelServices @Inject constructor(private val plan: ChatGptPlan) : ModelServiceRepository {
    override suspend fun models(config: AssistantConfig, withPlan: Boolean): List<ModelInfo> =
        listModels(config, plan.takeIf { withPlan })

    override suspend fun voices(config: AssistantConfig): List<String> = speechVoices(config)

    override suspend fun preview(config: AssistantConfig, line: String) {
        previewSpeech(config, line)
    }
}
