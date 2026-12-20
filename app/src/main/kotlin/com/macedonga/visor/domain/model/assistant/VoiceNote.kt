package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.Serializable

/**
 * A voice note the glasses recorded: [id] is the glasses' session id. The phone's recogniser writes [transcript] as it
 * comes; the wearer's own model gives the [title], [summary] and [actions] once it ends.
 */
@Serializable
data class VoiceNote(
    val id: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val title: String = "",
    val transcript: String = "",
    val summary: String = "",
    val actions: List<String> = emptyList(),
    val state: NoteState = NoteState.RECORDING,
    /** The language the glasses recorded it in, a BCP 47 tag; the summary is written in it. */
    val language: String = "",
    /** Why the summary failed, as the model's provider said it. */
    val problem: String? = null,
)

@Serializable
enum class NoteState { RECORDING, PAUSED, SUMMARIZING, DONE, FAILED }

/** Asking the glasses for a note from the phone: what came of it. */
enum class NoteAsk { IDLE, STARTING, STOPPING, NO_ANSWER, NOT_CONNECTED }

/** What the model made of a transcript. */
data class NoteSummary(val title: String, val summary: String, val actions: List<String>)
