package com.macedonga.visor.presentation.live

import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.media.ScreencastPhase
import com.macedonga.visor.domain.model.media.ScreencastState
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.domain.repository.media.ScreencastRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MirrorViewModel @Inject constructor(
    private val screencast: ScreencastRepository,
    private val log: EventLogRepository
) : ViewModel() {
    val state: StateFlow<ScreencastState> = screencast.state

    // The decoder is touched on this one thread only.
    private val decoding =
        CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var decoder: MirrorDecoder? = null

    private val feed = decoding.launch { screencast.frames.collect { decoder?.feed(it) } }

    init {
        viewModelScope.launch {
            screencast.state.collect { s ->
                when (s.phase) {
                    ScreencastPhase.FAILED -> log.add("Mirror failed: ${s.fault} ${s.detail}".trim())
                    ScreencastPhase.LIVE -> log.add("Mirror live")
                    else -> Unit
                }
            }
        }
    }

    /** The surface the picture goes to, or null when it is gone. */
    fun attach(surface: Surface?) {
        decoding.launch {
            decoder?.release()
            decoder = surface?.let { MirrorDecoder(it) }
        }
    }

    fun stop() = screencast.stop()

    fun start() = screencast.start()

    override fun onCleared() {
        feed.cancel()
        // The scope goes with the model, once the decoder is let go.
        decoding.launch { decoder?.release(); decoder = null }
            .invokeOnCompletion { decoding.cancel() }
    }
}
