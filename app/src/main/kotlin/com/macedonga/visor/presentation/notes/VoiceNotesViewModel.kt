package com.macedonga.visor.presentation.notes

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.NoteAsk
import com.macedonga.visor.domain.model.assistant.VoiceNote
import com.macedonga.visor.domain.repository.assistant.VoiceNoteRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the voice notes screen shows. */
data class VoiceNotesUiState(val notes: List<VoiceNote>, val ask: NoteAsk)

@HiltViewModel
class VoiceNotesViewModel @Inject constructor(private val notes: VoiceNoteRepository) : ViewModel() {
    val state: StateFlow<VoiceNotesUiState> = uiState(notes.notes, notes.ask) { VoiceNotesUiState(notes.notes.value, notes.ask.value) }

    fun start() = notes.start()

    fun stop() = notes.stop()

    fun pause(paused: Boolean) = notes.pause(paused)

    fun summarize(id: String) = notes.summarize(id)

    fun rename(id: String, title: String) = notes.rename(id, title)

    fun delete(id: String) = notes.delete(id)
}
