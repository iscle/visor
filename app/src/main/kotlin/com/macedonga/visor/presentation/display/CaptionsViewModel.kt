package com.macedonga.visor.presentation.display

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.display.CaptionsChoice
import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.model.display.CaptionsPhase
import com.macedonga.visor.domain.model.display.CaptionsState
import com.macedonga.visor.domain.model.display.PackWork
import com.macedonga.visor.domain.model.display.SavedCaptions
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.PackOffer
import com.macedonga.visor.domain.repository.display.CaptionPackRepository
import com.macedonga.visor.domain.repository.display.CaptionsChoiceRepository
import com.macedonga.visor.domain.repository.display.CaptionsRepository
import com.macedonga.visor.domain.repository.display.TranscriptRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What the captions screen shows. */
data class CaptionsUiState(
    val choice: CaptionsChoice,
    val captions: CaptionsState,
    val glasses: GlassesState,
    val installed: Set<String>,
    val offers: Map<String, PackOffer>,
    val work: PackWork,
    val saved: List<SavedCaptions>,
)

@HiltViewModel
class CaptionsViewModel @Inject constructor(
    private val choices: CaptionsChoiceRepository,
    private val captions: CaptionsRepository,
    private val connection: GlassesRepository,
    private val packs: CaptionPackRepository,
    private val transcripts: TranscriptRepository,
) : ViewModel() {
    val state: StateFlow<CaptionsUiState> = uiState(
        choices.choice,
        captions.state,
        connection.state,
        packs.installed,
        packs.offers,
        packs.work,
        transcripts.saved,
    ) {
        CaptionsUiState(
            choice = choices.choice.value,
            captions = captions.state.value,
            glasses = connection.state.value,
            installed = packs.installed.value,
            offers = packs.offers.value,
            work = packs.work.value,
            saved = transcripts.saved.value,
        )
    }

    private var restart: Job? = null

    /** Keep [choice]; while the glasses caption, they stop and start again with the latest one. */
    fun choose(choice: CaptionsChoice) {
        choices.choose(choice)
        if (restart?.isActive == true || captions.state.value.phase != CaptionsPhase.LIVE) return
        restart = viewModelScope.launch {
            captions.stop()
            captions.state.first { it.phase == CaptionsPhase.IDLE }
            val now = choices.choice.value
            captions.start(now.mode, now.self, now.heard)
        }
    }

    fun lookForPacks(feature: String) = packs.look(feature)

    fun install(feature: String) = packs.install(feature)

    fun cancelInstall() = packs.cancel()

    fun start(mode: CaptionsMode, self: String, other: String) = captions.start(mode, self, other)

    fun stop() = captions.stop()
}
