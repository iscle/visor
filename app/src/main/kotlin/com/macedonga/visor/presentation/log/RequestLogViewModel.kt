package com.macedonga.visor.presentation.log

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.repository.log.RequestLogRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class RequestLogViewModel @Inject constructor(private val log: RequestLogRepository) : ViewModel() {
    val items: StateFlow<List<GlassesRequest>> = log.items

    fun clear() = log.clear()
}
