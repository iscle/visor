package com.macedonga.visor

import com.macedonga.visor.domain.util.runSuspendCatching
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A failure is caught, a cancellation is not. */
class RunSuspendCatchingTest {
    @Test fun `a failure comes back as one, and a value as itself`() {
        assertEquals(3, runSuspendCatching { 3 }.getOrNull())
        assertTrue(runSuspendCatching { throw IOException("gone") }.exceptionOrNull() is IOException)
    }

    @Test fun `a cancelled coroutine ends instead of carrying on`() = runBlocking {
        val carriedOn = CompletableDeferred<Boolean>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                runSuspendCatching { awaitCancellation() }
                carriedOn.complete(true)
            } catch (e: CancellationException) {
                carriedOn.complete(false)
                throw e
            }
        }
        job.cancel()
        assertEquals(false, carriedOn.await())
    }
}
