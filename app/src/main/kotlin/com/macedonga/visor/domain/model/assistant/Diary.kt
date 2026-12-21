package com.macedonga.visor.domain.model.assistant

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where a question came from: "Hey Meta" and its follow-ups, the app's composer, or a Live AI session. */
enum class TurnSource { GLASSES, PHONE, LIVE_AI }

/** One "Hey Meta" turn, for the screen and for the diary's files: a field renamed is lost from those. */
@Serializable
data class TurnRecord(
    @SerialName("id") val interactionId: String,
    val at: Long,
    val question: String = "",
    val answer: String = "",
    val problem: TurnProblem = TurnProblem.None,
    val modelMs: Long = 0,
    val sentMs: Long = 0,
    // What the glasses report having played, from their 5005; -1 until it arrives.
    val playedMs: Long = -1,
    // The photo the answer was given, as sent to the model.
    val image: String = "",
    // The recorded question, as WAV sent straight to the model.
    val audio: String = "",
    // The conversation it belongs to: questions within the memory window of each other, or a Live AI session.
    val conversation: String = "",
    val source: TurnSource = TurnSource.GLASSES,
    // The Live AI session it was asked in.
    val session: String = "",
    // What the model chose to remember while answering.
    val remembered: List<String> = emptyList(),
    // What it did with the person's tools.
    val actions: List<ToolAction> = emptyList(),
) {
    /** The day a turn was asked, on this phone's clock. */
    val date: LocalDate get() = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()

    /** A turn whose diary answer is only its actions' names. */
    val onlyActed: Boolean get() = actions.isNotEmpty() && answer == actions.asAnswer()
}

/** A day's lines, written by the model from that day's exchanges, and when. */
data class DayLines(val text: String, val writtenAt: Long)

/** Something lasting the assistant keeps about the wearer. */
@Serializable
data class Memory(val id: String, val text: String, val at: Long = 0)
