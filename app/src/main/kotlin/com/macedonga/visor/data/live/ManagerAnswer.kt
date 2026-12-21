package com.macedonga.visor.data.live

import com.macedonga.visor.domain.model.media.ScreencastFault

/** What the screencast manager (svc23464) said to an open or to the encoder settings. */
sealed interface ManagerAnswer {
    data object Started : ManagerAnswer

    /** A 0xC001: the switch is on, but the glasses have not started the service since it was set. */
    data object NotRunning : ManagerAnswer
    data object Asleep : ManagerAnswer
    data object GlassesTimeout : ManagerAnswer

    /** A no with a reason not known here. */
    data class Refused(val code: Int) : ManagerAnswer
    data object NoAnswer : ManagerAnswer

    /** Why the mirror cannot go on, or null when it can. */
    val fault: ScreencastFault?
        get() = when (this) {
            Started -> null
            NotRunning -> ScreencastFault.NEEDS_RESTART
            Asleep -> ScreencastFault.ASLEEP
            GlassesTimeout -> ScreencastFault.GLASSES_TIMEOUT
            is Refused -> ScreencastFault.UNKNOWN
            NoAnswer -> ScreencastFault.NO_ANSWER
        }

    companion object {
        /** ScreencastResponseData's success and failure code; a success says nothing more. */
        fun of(success: Boolean, code: Int): ManagerAnswer = when {
            success -> Started
            code == ASLEEP -> Asleep
            code == TIMEOUT -> GlassesTimeout
            else -> Refused(code)
        }

        private const val ASLEEP = 2
        private const val TIMEOUT = 3
    }
}
