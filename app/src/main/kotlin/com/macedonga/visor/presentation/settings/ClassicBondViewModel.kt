package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.BondAction
import com.macedonga.visor.domain.model.glasses.BondStatus
import com.macedonga.visor.domain.repository.glasses.ClassicBondRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the classic bond rows show. */
data class ClassicBondUiState(
    val status: BondStatus,
    val undoable: Boolean,
)

@HiltViewModel
class ClassicBondViewModel @Inject constructor(private val bond: ClassicBondRepository) : ViewModel() {
    val state: StateFlow<ClassicBondUiState> = uiState(bond.status, bond.undoable) {
        ClassicBondUiState(bond.status.value, bond.undoable.value)
    }

    fun start(action: BondAction) = bond.start(action)
}
