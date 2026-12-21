package com.macedonga.visor.di

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job

/**
 * The scopes classes run their own work in: each a child of the application's, on an injected dispatcher, so a
 * failure ends only the coroutine that failed, is logged rather than taking the app down, and a test can choose
 * where the work runs. A class that ends before the app cancels its own scope; one that lasts as long keeps it.
 */
@Singleton
class CoroutineScopes @Inject constructor(
    @ApplicationScope private val app: CoroutineScope,
    @IoDispatcher val io: CoroutineDispatcher,
    @DefaultDispatcher val default: CoroutineDispatcher,
    @MainDispatcher val main: CoroutineDispatcher,
) {
    /** For blocking work. [name] says in the log whose work failed; [onFailure] hears it too. */
    fun io(name: String, onFailure: (Throwable) -> Unit = {}): CoroutineScope = child(io, name, onFailure)

    /** For processor work. */
    fun default(name: String, onFailure: (Throwable) -> Unit = {}): CoroutineScope = child(default, name, onFailure)

    /** For work the framework wants on the main thread. */
    fun main(name: String, onFailure: (Throwable) -> Unit = {}): CoroutineScope = child(main, name, onFailure)

    /** Blocking work on one thread at a time: state touched only between suspensions needs no lock. */
    fun serialIo(name: String, onFailure: (Throwable) -> Unit = {}): CoroutineScope =
        child(io.limitedParallelism(1), name, onFailure)

    /** Processor work on one thread at a time. */
    fun serialDefault(name: String, onFailure: (Throwable) -> Unit = {}): CoroutineScope =
        child(default.limitedParallelism(1), name, onFailure)

    private fun child(dispatcher: CoroutineDispatcher, name: String, onFailure: (Throwable) -> Unit) =
        CoroutineScope(SupervisorJob(app.coroutineContext.job) + dispatcher + logged(name, onFailure))

    companion object {
        private const val TAG = "Visor"

        /** Logs what no one caught, and hands it to [onFailure]. */
        fun logged(name: String, onFailure: (Throwable) -> Unit = {}) = CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "$name: failed", e)
            onFailure(e)
        }
    }
}
