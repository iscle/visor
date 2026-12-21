package com.macedonga.visor.presentation.language

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.GlassesLanguage
import com.macedonga.visor.domain.model.settings.GlassesVoice
import com.macedonga.visor.domain.model.settings.LanguageWork
import com.macedonga.visor.domain.model.settings.PackOffer
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.repository.settings.LanguageRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the language screen shows. */
data class LanguageUiState(
    val glasses: GlassesState,
    val settings: SettingsState,
    val work: LanguageWork,
    val installed: Set<String>,
    val offers: Map<String, PackOffer>,
    val offersProblem: String,
    val assistantConfig: AssistantConfig,
)

@HiltViewModel
class LanguageViewModel @Inject constructor(
    private val installer: LanguageRepository,
    private val settings: GlassesSettingsRepository,
    private val connection: GlassesRepository,
    private val assistant: AssistantConfigRepository,
) : ViewModel() {
    val state: StateFlow<LanguageUiState> = uiState(
        connection.state,
        settings.state,
        installer.work,
        installer.installed,
        installer.offers,
        installer.offersProblem, assistant.config,) {
        LanguageUiState(
            glasses = connection.state.value,
            settings = settings.state.value,
            work = installer.work.value,
            installed = installer.installed.value,
            offers = installer.offers.value,
            offersProblem = installer.offersProblem.value,
            assistantConfig = assistant.config.value,
        )
    }

    val specs: Map<String, SettingSpec> get() = settings.specs

    fun refreshOffers() = installer.refreshOffers()

    fun value(key: String) = settings.value(key)

    fun cancelWork() = installer.cancel()

    fun dismissWork() = installer.dismiss()

    fun use(voice: GlassesVoice) = installer.use(voice)

    fun updateAssistant(change: (AssistantConfig) -> AssistantConfig) = assistant.update(change)

    fun install(language: GlassesLanguage) = installer.install(language)
}
