package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** What went wrong with a turn. Kept in the diary as its [text]: empty for none, the sentinels, or the error. */
@Serializable(TurnProblem.Stored::class)
sealed interface TurnProblem {
    /** Answered, or still waiting for its answer. */
    data object None : TurnProblem

    /** The answer came after the glasses had closed its turn: kept, never spoken. */
    data object TooLate : TurnProblem

    /** The glasses did the turn themselves, with no answer from Visor. */
    data object OnGlasses : TurnProblem

    data class Failed(val why: String) : TurnProblem

    /** The words the diary keeps, and the kit tells other apps. */
    val text: String
        get() = when (this) {
            None -> ""
            TooLate -> TOO_LATE
            OnGlasses -> ON_GLASSES
            is Failed -> why
        }

    /** As a plain string, the way the diary has always kept it. */
    object Stored : KSerializer<TurnProblem> {
        override val descriptor = PrimitiveSerialDescriptor("TurnProblem", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: TurnProblem) = encoder.encodeString(value.text)
        override fun deserialize(decoder: Decoder) = of(decoder.decodeString())
    }

    companion object {
        private const val TOO_LATE = "too late for the glasses"
        private const val ON_GLASSES = "done on the glasses"

        fun of(text: String): TurnProblem = when (text) {
            "" -> None
            TOO_LATE -> TooLate
            ON_GLASSES -> OnGlasses
            else -> Failed(text)
        }
    }
}
