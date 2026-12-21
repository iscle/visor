package com.macedonga.visor.presentation.features

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.settings.ConfigState
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.FeaturesState
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.domain.repository.settings.GlassesConfigRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the feature section screen shows. */
data class FeatureSectionUiState(
    val features: FeaturesState,
    val hearing: HearingState,
)

/** What the feature details screen shows. */
data class FeatureDetailsUiState(
    val features: FeaturesState,
    val config: ConfigState,
)

@HiltViewModel
class FeaturesViewModel @Inject constructor(
    private val features: FeatureRepository,
    private val config: GlassesConfigRepository,
    private val settings: GlassesSettingsRepository,
    private val hearing: HearingRepository,
) : ViewModel() {
    val section: StateFlow<FeatureSectionUiState> = uiState(features.state, hearing.state) {
        FeatureSectionUiState(features.state.value, hearing.state.value)
    }

    val details: StateFlow<FeatureDetailsUiState> = uiState(features.state, config.state) {
        FeatureDetailsUiState(features.state.value, config.state.value)
    }

    val featuresState: StateFlow<FeaturesState> = features.state
    val hearingState: StateFlow<HearingState> = hearing.state
    val tested: StateFlow<Boolean> = features.tested
    val ready: Boolean get() = features.ready

    fun check() = features.check()

    fun set(feature: Feature, on: Boolean) = features.set(feature, on)

    fun value(key: String) = settings.value(key)

    fun stopHearing() = hearing.stop()

    fun resumeHearing() = hearing.resume()

    fun startFocus() = features.startFocus()

    fun startCorrection(test: Boolean = false) = hearing.startCorrection(test)
}
