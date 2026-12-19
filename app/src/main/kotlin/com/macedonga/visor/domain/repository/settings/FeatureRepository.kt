package com.macedonga.visor.domain.repository.settings

import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.FeaturesState
import com.macedonga.visor.domain.model.settings.SettingsState
import kotlinx.coroutines.flow.StateFlow

/** The glasses' features and whether each can run. */
interface FeatureRepository {
    /** Conversation focus's style and how much louder the voice is, as last chosen here. */
    val focus: StateFlow<Pair<FocusStyle, Int>>

    /** Whether putting the glasses on starts conversation focus (#137). */
    val focusOnWear: StateFlow<Boolean>

    /** Whether a hearing test made hearing correction's profile, kept here as the Meta app keeps it. */
    val tested: StateFlow<Boolean>
    val state: StateFlow<FeaturesState>
    val ready: Boolean

    /** Turn [feature] on or off. False when the glasses are not there to take it. */
    fun set(feature: Feature, on: Boolean): Boolean

    /** Start conversation focus now, in the chosen style. */
    fun startFocus()

    /** Choose the style and volume; the glasses take them at once, or keep them for the next start. */
    fun tuneFocus(style: FocusStyle, volume: Int)
    fun setFocusOnWear(on: Boolean)
    fun hearingTested()

    /** Whether tap and hold on the touchpad starts conversation focus. */
    fun holdStartsFocus(s: SettingsState): Boolean

    /** Make tap and hold start conversation focus, or give it back what it did before. */
    fun setHoldStartsFocus(on: Boolean): Boolean

    /** Read the glasses' configuration again, to see where every feature stands. */
    fun check()
}
