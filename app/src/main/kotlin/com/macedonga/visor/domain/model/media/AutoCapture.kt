package com.macedonga.visor.domain.model.media

/** What the glasses capture by themselves: everyday moments, or a workout's. */
enum class AutoCaptureMode(val wire: String) { LIFESTYLE("lifestyle"), WORKOUT("workout") }

/** Autocapture as the phone last heard it. [mode] is what the phone asked for; null when the glasses started it. */
sealed interface AutoCapture {
    val mode: AutoCaptureMode?

    data object Off : AutoCapture {
        override val mode: AutoCaptureMode? get() = null
    }

    data class On(override val mode: AutoCaptureMode?) : AutoCapture
    data class Paused(override val mode: AutoCaptureMode?) : AutoCapture
}

/** Why the phone's last ask did not go through. */
sealed interface AutoCaptureProblem {
    data object NotConnected : AutoCaptureProblem
    data object NoAnswer : AutoCaptureProblem

    /** [why] is the glasses' reason, in their words. */
    data class Refused(val why: String) : AutoCaptureProblem
}

/** The phone's last ask: under way, or how it went wrong. */
sealed interface AutoCaptureRequest {
    data object Idle : AutoCaptureRequest
    data object Busy : AutoCaptureRequest
    data class Failed(val problem: AutoCaptureProblem) : AutoCaptureRequest
}

data class AutoCaptureState(
    val session: AutoCapture = AutoCapture.Off,
    val request: AutoCaptureRequest = AutoCaptureRequest.Idle,
) {
    val busy: Boolean get() = request == AutoCaptureRequest.Busy
}
