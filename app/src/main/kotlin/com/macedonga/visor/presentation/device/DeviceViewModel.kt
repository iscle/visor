package com.macedonga.visor.presentation.device

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class DeviceViewModel @Inject constructor(private val connection: GlassesRepository) : ViewModel() {
    val state: StateFlow<GlassesState> = connection.state
}
