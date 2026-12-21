package com.macedonga.visor.presentation.stage

import com.macedonga.visor.domain.model.glasses.GlassesStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow

/** Overrides the debug receiver sets to look at every light without the glasses: null follows the glasses. */
@Singleton
class StageDebug @Inject constructor() {
    val mood = MutableStateFlow<GlassesStatus?>(null)
    val variant = MutableStateFlow<String?>(null)

    /** The setup held on a page, and its pairing story held at a second. */
    val onboardingPage = MutableStateFlow<String?>(null)
    val demoAt = MutableStateFlow<Float?>(null)
}
