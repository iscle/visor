package com.macedonga.visor.presentation.display

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.band.BandState
import com.macedonga.visor.domain.model.display.CaptionsChoice
import com.macedonga.visor.domain.model.display.CaptionsState
import com.macedonga.visor.domain.model.display.PrompterState
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.media.ScreencastState
import com.macedonga.visor.domain.repository.band.BandRepository
import com.macedonga.visor.domain.repository.display.CaptionsChoiceRepository
import com.macedonga.visor.domain.repository.display.CaptionsRepository
import com.macedonga.visor.domain.repository.display.PrompterScriptRepository
import com.macedonga.visor.domain.repository.display.TeleprompterRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.media.ScreencastRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** What the shelf of Display tools shows. */
data class DisplayShelfUiState(
    val text: String,
    val prompter: PrompterState,
    val band: BandState,
    val glasses: GlassesState,
)

@HiltViewModel
class DisplayShelfViewModel @Inject constructor(
    private val script: PrompterScriptRepository,
    private val prompterRepository: TeleprompterRepository,
    private val bandRepository: BandRepository,
    private val connection: GlassesRepository,
    private val captionsRepository: CaptionsRepository,
    private val captionsChoices: CaptionsChoiceRepository,
    private val screencast: ScreencastRepository,
) : ViewModel() {
    val state: StateFlow<DisplayShelfUiState> =
        uiState(script.text, prompterRepository.state, bandRepository.state, connection.state) {
            DisplayShelfUiState(
                script.text.value,
                prompterRepository.state.value,
                bandRepository.state.value,
                connection.state.value
            )
        }

    val captions: StateFlow<CaptionsState> = captionsRepository.state
    val choice: StateFlow<CaptionsChoice> = captionsChoices.choice
    val mirror: StateFlow<ScreencastState> = screencast.state
}
