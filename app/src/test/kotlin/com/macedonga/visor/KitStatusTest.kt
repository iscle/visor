package com.macedonga.visor

import com.macedonga.visor.data.kit.rereadOn
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** The kit's glasses.status reads the stored name, not only the link: a rename alone tells. */
class KitStatusTest {
    @Test fun `a rename in the store alone reads the status again, and once`() = runBlocking {
        val link = MutableStateFlow(1)
        val names = MutableStateFlow(mapOf("pair" to "Old"))
        val reads = Channel<String>(Channel.UNLIMITED)
        val job = launch {
            link.rereadOn(names) { "$it ${names.value.getValue("pair")}" }.collect { reads.send(it) }
        }
        suspend fun next() = withTimeout(5_000) { reads.receive() }
        assertEquals("1 Old", next())
        names.value = mapOf("pair" to "New")
        assertEquals("1 New", next())
        // Another pair renamed reads the same, so nothing new is told; the link moving still is.
        names.value = mapOf("pair" to "New", "other" to "X")
        link.value = 2
        assertEquals("2 New", next())
        job.cancel()
    }
}
