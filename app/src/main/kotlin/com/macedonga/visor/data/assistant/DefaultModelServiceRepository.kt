package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.repository.assistant.ModelServiceRepository
import javax.inject.Inject

class DefaultModelServiceRepository @Inject constructor(
    private val plan: DefaultChatGptRepository,
    private val models: ModelList,
    private val speech: CloudSpeech,
) : ModelServiceRepository {
    override suspend fun models(config: AssistantConfig, withPlan: Boolean): List<ModelInfo> =
        models.list(config, plan.takeIf { withPlan })

    override suspend fun voices(config: AssistantConfig): List<String> = speech.voices(config)

    override suspend fun preview(config: AssistantConfig, line: String) {
        speech.preview(config, line)
    }
}
