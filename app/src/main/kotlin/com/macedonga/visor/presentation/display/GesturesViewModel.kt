package com.macedonga.visor.presentation.display

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.band.BandGesture
import com.macedonga.visor.domain.model.band.BandRecord
import com.macedonga.visor.domain.model.band.BandState
import com.macedonga.visor.domain.repository.band.BandRecordRepository
import com.macedonga.visor.domain.repository.band.BandRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** What the gestures screen shows. */
data class GesturesUiState(
    val band: BandState,
    val bands: List<BandRecord>,
    val pair: String?,
)

@HiltViewModel
class GesturesViewModel @Inject constructor(private val bandRepository: BandRepository, private val bands: BandRecordRepository, private val connection: GlassesRepository) : ViewModel() {
    val state: StateFlow<GesturesUiState> = uiState(bandRepository.state, bands.all, connection.pair) {
        GesturesUiState(bandRepository.state.value, bands.all.value, connection.pair.value)
    }

    val gestures: SharedFlow<BandGesture> = bandRepository.gestures

    fun startLesson() = bandRepository.startLesson()

    fun endLesson() = bandRepository.endLesson()
}
