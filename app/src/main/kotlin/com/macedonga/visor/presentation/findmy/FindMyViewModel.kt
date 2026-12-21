package com.macedonga.visor.presentation.findmy

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesPlace
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.RingPhase
import com.macedonga.visor.domain.repository.glasses.FindMyRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the find-my screen shows. */
data class FindMyUiState(val place: GlassesPlace?, val ring: RingPhase, val connected: Boolean, val soundable: Boolean)

@HiltViewModel
class FindMyViewModel @Inject constructor(
    private val findMy: FindMyRepository,
    private val connection: GlassesRepository,
) : ViewModel() {
    val state: StateFlow<FindMyUiState> = uiState(findMy.place, findMy.ring, findMy.soundable, connection.state) {
        FindMyUiState(findMy.place.value, findMy.ring.value, connection.state.value.link == LinkState.READY, findMy.soundable.value)
    }

    fun ring() = findMy.ring()

    fun stop() = findMy.stop()
}
