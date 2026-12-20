package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.band.BandPairStatus
import com.macedonga.visor.domain.model.band.BandSetupStatus
import com.macedonga.visor.domain.model.band.BandState
import com.macedonga.visor.domain.model.band.KnownBand
import com.macedonga.visor.domain.model.band.PairedBand
import com.macedonga.visor.domain.model.band.ShareState
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.repository.band.BandPairingRepository
import com.macedonga.visor.domain.repository.band.BandRecordRepository
import com.macedonga.visor.domain.repository.band.BandRepository
import com.macedonga.visor.domain.repository.band.BandSetupRepository
import com.macedonga.visor.domain.repository.band.PairedBandsRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.presentation.settings.components.share
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the band part screen shows. */
data class BandUiState(
    val glasses: GlassesState,
    val paired: List<PairedBand>?,
    val pairing: BandPairStatus,
    val setup: BandSetupStatus,
    val all: List<KnownBand>,
    val pair: String?,
    val own: BandState,
    val shared: Boolean,
    val share: ShareState,
)

@HiltViewModel
class BandViewModel @Inject constructor(
    private val connection: GlassesRepository,
    private val bandPeers: PairedBandsRepository,
    private val bandPair: BandPairingRepository,
    private val bandSetup: BandSetupRepository,
    private val bands: BandRecordRepository,
    private val bandRepository: BandRepository,
) : ViewModel() {
    val state: StateFlow<BandUiState> = uiState(
        connection.state,
        bandPeers.bands,
        bandPair.status,
        bandSetup.status,
        bands.known,
        connection.pair,
        bandRepository.state,
        bandRepository.shared,
        bandRepository.shareState,
    ) {
        BandUiState(
            glasses = connection.state.value,
            paired = bandPeers.bands.value,
            pairing = bandPair.status.value,
            setup = bandSetup.status.value,
            all = bands.known.value,
            pair = connection.pair.value,
            own = bandRepository.state.value,
            shared = bandRepository.shared.value,
            share = bandRepository.shareState.value,
        )
    }

    suspend fun askBands() = bandPeers.ask()

    fun pair() = bandPair.start()

    fun setUp() = bandSetup.start()

    suspend fun setWrist(left: Boolean) = bandRepository.setWrist(left)

    fun share(on: Boolean) = bandRepository.share(on)

    suspend fun vibrate() = bandRepository.vibrate()
}
