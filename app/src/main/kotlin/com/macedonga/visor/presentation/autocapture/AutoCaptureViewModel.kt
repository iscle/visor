package com.macedonga.visor.presentation.autocapture

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.media.AutoCaptureMode
import com.macedonga.visor.domain.model.media.AutoCaptureState
import com.macedonga.visor.domain.repository.media.AutoCaptureRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class AutoCaptureViewModel @Inject constructor(private val capture: AutoCaptureRepository) : ViewModel() {
    val state: StateFlow<AutoCaptureState> = capture.state

    fun start(mode: AutoCaptureMode) = capture.start(mode)

    fun stop() = capture.stop()

    fun pause(paused: Boolean) = capture.pause(paused)
}
