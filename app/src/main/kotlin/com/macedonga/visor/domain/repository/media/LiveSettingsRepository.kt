package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.LiveSettings
import kotlinx.coroutines.flow.StateFlow

/** How a Live is set up. */
interface LiveSettingsRepository {
    val settings: StateFlow<LiveSettings>
    fun update(change: (LiveSettings) -> LiveSettings)
}
