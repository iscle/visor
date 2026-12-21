package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.ChatGptSignIn
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.model.assistant.ModelsError
import com.macedonga.visor.domain.model.assistant.ModelsFailure
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.Refusal
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.assistant.ChatGptRepository
import com.macedonga.visor.domain.repository.assistant.ModelServiceRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import com.macedonga.visor.presentation.settings.components.words
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** What the assistant settings screen shows. */
data class AssistantSettingsUiState(
    val config: AssistantConfig,
    val settings: SettingsState,
    val sessionVoices: Set<String>,
    val phase: AssistantPhase,
    val signIn: ChatGptSignIn,
    val limited: Boolean,
    val notShared: Boolean,
    val noteShown: Boolean,
    val noSearch: Set<String>,
    val noAudio: Set<String>,
)

@HiltViewModel
class AssistantSettingsViewModel @Inject constructor(
    private val assistant: AssistantRepository,
    private val store: AssistantConfigRepository,
    private val toggles: ToggleRepository,
    private val settings: GlassesSettingsRepository,
    private val chatGpt: ChatGptRepository,
    private val services: ModelServiceRepository,
) : ViewModel() {
    val state: StateFlow<AssistantSettingsUiState> = uiState(
        store.config,
        settings.state,
        store.sessionVoices,
        assistant.phase,
        chatGpt.signIn,
        chatGpt.limited,
        chatGpt.notShared,
        chatGpt.noteShown,
        store.noSearch,
        store.noAudio,
    ) {
        AssistantSettingsUiState(
            config = store.config.value,
            settings = settings.state.value,
            sessionVoices = store.sessionVoices.value,
            phase = assistant.phase.value,
            signIn = chatGpt.signIn.value,
            limited = chatGpt.limited.value,
            notShared = chatGpt.notShared.value,
            noteShown = chatGpt.noteShown.value,
            noSearch = store.noSearch.value,
            noAudio = store.noAudio.value,
        )
    }

    val specs: Map<String, SettingSpec> get() = settings.specs

    /**
     * Asks [config]'s provider for its models, which is also the test of the key; [explain] keeps why it refused.
     * With the plan, a first model is chosen when none is.
     */
    suspend fun check(config: AssistantConfig, explain: Boolean = false, withPlan: Boolean = false): KeyCheck = try {
        val models = services.models(config, withPlan)
        // The plan lists only models it answers with, in its own order: the first is the one to start from.
        if (withPlan && config.provider == Provider.CHATGPT && config.model.isBlank()) {
            models.firstOrNull()?.let { m -> store.update { it.copy(model = m.id) } }
        }
        KeyCheck.Works(models)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val failure = (e as? ModelsError)?.failure
        val why = failure?.why?.takeIf { explain }
        // Gemini refuses a wrong key with 400, not 401.
        if (failure is ModelsFailure.KeyRefused || why == Refusal.KEY) KeyCheck.Refused(e.message.orEmpty(), why)
        else KeyCheck.Failed(e.message ?: e.javaClass.simpleName, why)
    }

    fun value(key: String) = settings.value(key)

    fun pageOpened(url: String) = chatGpt.pageOpened(url)

    fun leftBrowser() = chatGpt.leftBrowser()

    fun toggle(id: String) = toggles.byId(id)

    fun startSignIn() = chatGpt.start()

    suspend fun ask(question: String) = assistant.ask(question)

    fun update(change: (AssistantConfig) -> AssistantConfig) = store.update(change)

    suspend fun preview(config: AssistantConfig, line: String) = services.preview(config, line)

    fun switchProvider(to: Provider) = store.switchProvider(to)

    fun signOut() = chatGpt.signOut()

    fun noteSeen() = chatGpt.noteSeen()

    suspend fun voices(config: AssistantConfig) = services.voices(config)

    fun switchLiveProvider(to: Provider?) = store.switchLiveProvider(to)
}

/** What came of asking the provider for its models, which is also the test of the key. */
sealed interface KeyCheck {
    data object None : KeyCheck
    data object Checking : KeyCheck
    data class Works(val models: List<ModelInfo>) : KeyCheck
    data class Refused(val words: String, val why: Refusal? = null) : KeyCheck
    data class Failed(val words: String, val why: Refusal? = null) : KeyCheck
}
