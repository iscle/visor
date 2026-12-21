package com.macedonga.visor.data.media

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.Capture
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The rare case: captures asked for over Bluetooth when Wi-Fi Direct failed. The glasses stop a big file at once and
 * offer it again about five minutes later, so the wait is long; glasses gone for [GONE_MILLIS] (asleep in the closed
 * case, out of reach) end it.
 */
@Singleton
class BluetoothImport @Inject constructor(
    private val connection: DefaultGlassesRepository,
    private val notes: MediaNotes,
) {
    private val _active = MutableStateFlow(false)

    /** Captures are coming the slow way. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** The import that fell back is over. */
    fun end() {
        _active.value = false
    }

    /** Ask for [captures] and stay until none of them is in [inFlight]. True when everything came. */
    suspend fun fetch(captures: List<Capture>, inFlight: Flow<Set<String>>): Boolean {
        withTimeoutOrNull(BLUETOOTH_BACK_MILLIS) { connection.state.first { it.link == LinkState.READY } }
            ?: return false
        _active.value = true
        val handles = captures.map { it.handle }.toSet()
        connection.submit { link ->
            for (capture in captures) link.requestCapture(capture.handle,
                LINK_BLUETOOTH
            )
        }
        val came = inFlight.filter { (it intersect handles).isEmpty() }.map { true }
        val gone = flow {
            awayFor(GONE_MILLIS)
            notes.say("The glasses are gone: stopped waiting for them over Bluetooth")
            emit(false)
        }
        return withTimeoutOrNull(BLUETOOTH_DELIVERY_MILLIS) { merge(came, gone).first() } == true
    }

    /** Returns once Bluetooth has been down for [millis] in a row. */
    private suspend fun awayFor(millis: Long) {
        while (true) {
            connection.state.first { it.link != LinkState.READY }
            withTimeoutOrNull(millis) { connection.state.first { it.link == LinkState.READY } }
                ?: return
        }
    }

    private companion object {
        const val BLUETOOTH_BACK_MILLIS = 60_000L
        const val BLUETOOTH_DELIVERY_MILLIS = 9 * 60_000L
        const val GONE_MILLIS = 30_000L
    }
}
