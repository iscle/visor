package com.macedonga.visor.domain.util

import kotlin.coroutines.cancellation.CancellationException

/**
 * [runCatching] for code that suspends: a cancellation is thrown on, not caught, so the coroutine still ends when
 * its scope does. Anything else is a failure, as with runCatching.
 */
inline fun <T, R> T.runSuspendCatching(block: T.() -> R): Result<R> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
