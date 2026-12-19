package com.macedonga.visor.domain.repository.log

import kotlinx.coroutines.flow.StateFlow

/** What happened, line by line. */
interface EventLogRepository {
    val lines: StateFlow<List<String>>
    fun add(text: String)
    fun clear()
    fun text(): String
}
