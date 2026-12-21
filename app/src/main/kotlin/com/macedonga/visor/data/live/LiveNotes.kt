package com.macedonga.visor.data.live

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** The Live's log: every step it takes and every answer, for the event log. */
@Singleton
class LiveNotes @Inject constructor() {
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    fun say(text: String) {
        _notes.tryEmit(text)
    }
}
