package com.macedonga.visor.util

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Several flows as one state. The value is worked out from theirs when asked, so a screen's first frame has it. */
fun <T> uiState(vararg sources: StateFlow<*>, read: () -> T): StateFlow<T> = CombinedState(sources.toList(), read)

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class CombinedState<T>(private val sources: List<StateFlow<*>>, private val read: () -> T) : StateFlow<T> {
    override val value: T get() = read()
    override val replayCache: List<T> get() = listOf(read())

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        combine(sources) { read() }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
