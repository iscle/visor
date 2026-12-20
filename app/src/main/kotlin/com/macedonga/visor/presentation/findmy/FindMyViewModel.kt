package com.macedonga.visor.presentation.findmy

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesPlace
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.RingState
import com.macedonga.visor.domain.repository.glasses.FindMyRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the find-my screen shows. */
data class FindMyUiState(val place: GlassesPlace?, val ring: RingState, val connected: Boolean)

@HiltViewModel
class FindMyViewModel @Inject constructor(
    private val findMy: FindMyRepository,
    private val connection: GlassesRepository,
) : ViewModel() {
    val state: StateFlow<FindMyUiState> = uiState(findMy.place, findMy.ring, connection.state) {
        FindMyUiState(findMy.place.value, findMy.ring.value, connection.state.value.link == LinkState.READY)
    }

    fun ring() = findMy.ring()

    fun stop() = findMy.stop()
}
