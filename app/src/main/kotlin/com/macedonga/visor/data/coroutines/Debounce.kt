package com.macedonga.visor.data.coroutines

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [action] once [quietMs] has passed since the last [poke], on [scope]. One coroutine owns the wait, so pokes
 * from many threads at once start one run, never two. A poke while [action] runs waits for it, then starts the wait again.
 */
class Debounce(scope: CoroutineScope, private val quietMs: Long, private val action: suspend () -> Unit) {
    private val asks = Channel<Boolean>(Channel.UNLIMITED)

    init {
        scope.launch {
            var waiting = false
            while (true) {
                val poked = if (waiting) withTimeoutOrNull(quietMs) { asks.receive() } else asks.receive()
                when (poked) {
                    null -> {
                        waiting = false
                        action()
                    }
                    else -> waiting = poked
                }
            }
        }
    }

    /** Starts the wait again. */
    fun poke() {
        asks.trySend(true)
    }

    /** Forgets a wait not yet over; a run already going finishes. */
    fun drop() {
        asks.trySend(false)
    }
}
