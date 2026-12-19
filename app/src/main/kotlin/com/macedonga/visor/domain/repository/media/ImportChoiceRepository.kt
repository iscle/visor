package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.AutoImport
import kotlinx.coroutines.flow.StateFlow

/** When captures are brought to the phone. */
interface ImportChoiceRepository {
    val mode: StateFlow<AutoImport>
    fun set(mode: AutoImport)
}
