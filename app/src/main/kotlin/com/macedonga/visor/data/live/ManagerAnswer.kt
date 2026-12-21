package com.macedonga.visor.data.live

import com.macedonga.visor.data.proto.meta.wearable.screencast.ScreencastResponseData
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

        /** A svc23464 message as an answer: only type 1 is one, as the Meta app reads it. Null for anything else. */
        fun read(type: Int, payload: ByteArray): ManagerAnswer? {
            if (type != MT_RESPONSE) return null
            val reply = runCatching { ScreencastResponseData.parseFrom(payload) }.getOrNull() ?: return null
            return of(reply.success, reply.failureResponseValue)
        }

        private const val MT_RESPONSE = 1
        private const val ASLEEP = 2
        private const val TIMEOUT = 3
    }
}
