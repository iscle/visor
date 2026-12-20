package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.NoteAsk
import com.macedonga.visor.domain.model.assistant.VoiceNote
import kotlinx.coroutines.flow.StateFlow

/** The glasses' voice notes, written down on the phone and summed up by the wearer's own model. */
interface VoiceNoteRepository {
    /** Newest first; the one being recorded among them. */
    val notes: StateFlow<List<VoiceNote>>
    val ask: StateFlow<NoteAsk>

    /** Ask the glasses to start a note, or end the one they record. */
    fun start()
    fun stop()
    fun pause(paused: Boolean)

    /** Ask the model again, as for a note whose summary failed. */
    fun summarize(id: String)
    fun rename(id: String, title: String)
    fun delete(id: String)
}
