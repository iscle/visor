package com.macedonga.visor.domain.repository.log

import com.macedonga.visor.domain.model.log.GlassesRequest
import kotlinx.coroutines.flow.StateFlow

/** What the glasses asked the internet for. */
interface RequestLogRepository {
    val items: StateFlow<List<GlassesRequest>>
    fun clear()
}
