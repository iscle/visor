package com.macedonga.visor.domain.model.media

/** What the glasses capture by themselves: everyday moments, or a workout's. */
enum class AutoCaptureMode(val wire: String) { LIFESTYLE("lifestyle"), WORKOUT("workout") }

enum class AutoCapturePhase { OFF, ON, PAUSED }

enum class AutoCaptureProblem { NOT_CONNECTED, NO_ANSWER, REFUSED }

/** Autocapture as the phone last heard it. [refusal] is the glasses' reason, in their words. */
data class AutoCaptureState(
    val phase: AutoCapturePhase = AutoCapturePhase.OFF,
    val mode: AutoCaptureMode? = null,
    val busy: Boolean = false,
    val problem: AutoCaptureProblem? = null,
    val refusal: String? = null,
)
