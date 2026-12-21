package com.macedonga.visor.data.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One coroutine on [scope] that runs what it is given one at a time, in the order given, from any thread: state only
 * it touches needs no lock. After [close] it runs what it already has, then [onEnd]; [onEnd] runs too if [scope] ends
 * first. What it is given must not block: it holds up everything behind it.
 */
class Owner(scope: CoroutineScope, private val onEnd: () -> Unit = {}) {
    private class Work(val run: () -> Unit, val drop: () -> Unit)

    private val inbox = Channel<Work>(Channel.UNLIMITED) { it.drop() }

    val job: Job = scope.launch {
        try {
            for (work in inbox) {
                // A receive that need not wait does not see a cancel: this does.
                if (!isActive) {
                    work.drop()
                    break
                }
                work.run()
            }
        } finally {
            // After a failure or a cancel: what was left is dropped, and no more is taken.
            inbox.cancel()
            onEnd()
        }
    }

    /** Runs [block] later, after everything given before it; false once closed. A throw from it ends the owner. */
    fun post(block: () -> Unit): Boolean = inbox.trySend(Work(block) {}).isSuccess

    /** Runs [block] after everything given before it and returns what it gave; a cancellation once closed. */
    suspend fun <T> ask(block: () -> T): T {
        val answer = CompletableDeferred<T>()
        val work = Work({ answer.completeWith(runCatching(block)) }) { answer.cancel() }
        if (!inbox.trySend(work).isSuccess) throw CancellationException("the owner has ended")
        return answer.await()
    }

    /** Takes nothing more; what it has still runs. */
    fun close() {
        inbox.close()
    }
}
