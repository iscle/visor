package com.macedonga.visor.domain.repository.update

import com.macedonga.visor.domain.model.update.Release
import kotlinx.coroutines.flow.StateFlow

/** Newer releases of Visor. */
interface UpdateRepository {
    val enabled: StateFlow<Boolean>

    /** The latest release, when it is newer than this build. */
    val newer: StateFlow<Release?>
    fun setEnabled(on: Boolean)
}
