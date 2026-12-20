package com.macedonga.visor.presentation.features

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.FeaturesState
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the hearing correction screen shows. */
data class HearingCorrectionUiState(
    val features: FeaturesState,
    val hearing: HearingState,
    val tested: Boolean,
)

@HiltViewModel
class HearingCorrectionViewModel @Inject constructor(
    private val features: FeatureRepository,
    private val hearing: HearingRepository,
) : ViewModel(), CorrectionActions {
    val state: StateFlow<HearingCorrectionUiState> = uiState(features.state, hearing.state, features.tested) {
        HearingCorrectionUiState(features.state.value, hearing.state.value, features.tested.value)
    }

    override fun check() = features.check()

    fun tuneCorrection(tone: CorrectionTone) = hearing.tuneCorrection(tone)

    override fun set(feature: Feature, on: Boolean) = features.set(feature, on)

    override fun stop() = hearing.stop()

    override fun resume() = hearing.resume()

    fun start(test: Boolean = false) = hearing.startCorrection(test)

    override fun startCorrection() = start()
}

/** What the correction card can do. */
interface CorrectionActions {
    fun check()
    fun set(feature: Feature, on: Boolean): Boolean
    fun stop()
    fun resume()
    fun startCorrection()
}
