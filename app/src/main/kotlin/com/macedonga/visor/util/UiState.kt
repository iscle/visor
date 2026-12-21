package com.macedonga.visor.util

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart

/**
 * Several flows as a screen's one state, as the architecture guide has it. Its value is worked out when it is read, so
 * it is never behind what the ViewModel just did, watched or not; a collector hears each change of its sources.
 */
fun <T> ViewModel.uiState(vararg sources: StateFlow<*>, read: () -> T): StateFlow<T> = Derived(sources.toList(), read)

/** How long a flow shared while watched keeps going after its last watcher, so a rotation does not start it over. */
const val STOP_TIMEOUT_MS = 5_000L

/** A [StateFlow] that is [read] over [sources]: the value now, and again on each change of theirs. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class Derived<T>(private val sources: List<StateFlow<*>>, private val read: () -> T) : StateFlow<T> {
    override val value: T get() = read()

    override val replayCache: List<T> get() = listOf(read())

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        combine(sources) { read() }.onStart { emit(read()) }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
