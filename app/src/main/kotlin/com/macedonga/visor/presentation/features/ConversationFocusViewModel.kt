package com.macedonga.visor.presentation.features

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.FeaturesState
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the conversation focus screen shows. */
data class ConversationFocusUiState(
    val features: FeaturesState,
    val hearing: HearingState,
    val tuning: Pair<FocusStyle, Int>,
    val onWear: Boolean,
)

@HiltViewModel
class ConversationFocusViewModel @Inject constructor(
    private val features: FeatureRepository,
    private val hearing: HearingRepository,
) : ViewModel(), FocusActions {
    val state: StateFlow<ConversationFocusUiState> = uiState(features.state, hearing.state, features.focus, features.focusOnWear) {
        ConversationFocusUiState(features.state.value, hearing.state.value, features.focus.value, onWear = features.focusOnWear.value)
    }


    override fun check() = features.check()

    fun tuneFocus(style: FocusStyle, volume: Int) = features.tuneFocus(style, volume)

    fun holdStartsFocus(s: SettingsState) = features.holdStartsFocus(s)

    fun setHoldStartsFocus(on: Boolean) = features.setHoldStartsFocus(on)

    fun setFocusOnWear(on: Boolean) = features.setFocusOnWear(on)

    override fun set(feature: Feature, on: Boolean) = features.set(feature, on)

    override fun stop() = hearing.stop()

    override fun resume() = hearing.resume()

    override fun startFocus() = features.startFocus()
}

/** What the focus card can do. */
interface FocusActions {
    fun check()
    fun set(feature: Feature, on: Boolean): Boolean
    fun stop()
    fun resume()
    fun startFocus()
}
