package com.macedonga.visor.util

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Flows as one, its value worked out from theirs when asked: right as soon as they change, with no scope to run in.
 * For the data layer's own derived values; a ViewModel's UI state is [uiState].
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
class DerivedState<T>(vararg sources: StateFlow<*>, private val read: () -> T) : StateFlow<T> {
    private val sources = sources.toList()

    override val value: T get() = read()
    override val replayCache: List<T> get() = listOf(read())

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        combine(sources) { read() }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
