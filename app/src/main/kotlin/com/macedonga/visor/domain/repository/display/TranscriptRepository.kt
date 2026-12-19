package com.macedonga.visor.domain.repository.display

import com.macedonga.visor.domain.model.display.SavedCaptions
import kotlinx.coroutines.flow.StateFlow

/** Captions kept after they ended. */
interface TranscriptRepository {
    val saved: StateFlow<List<SavedCaptions>>
}
