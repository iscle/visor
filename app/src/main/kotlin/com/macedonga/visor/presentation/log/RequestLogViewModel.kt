package com.macedonga.visor.presentation.log

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.repository.log.RequestLogRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the request log shows. */
data class RequestLogUiState(val items: List<GlassesRequest>)

@HiltViewModel
class RequestLogViewModel @Inject constructor(private val log: RequestLogRepository) : ViewModel() {
    val state: StateFlow<RequestLogUiState> = uiState(log.items) { RequestLogUiState(log.items.value) }

    fun clear() = log.clear()
}
