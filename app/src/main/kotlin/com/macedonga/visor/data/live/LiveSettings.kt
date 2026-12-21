package com.macedonga.visor.data.live

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.repository.media.LiveSettingsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

@Singleton
class DefaultLiveSettingsRepository @Inject constructor(stores: Stores) : LiveSettingsRepository {
    private val saved = stores.part(Shelf.SECRETS, "live", LiveSettings())
    override val settings: StateFlow<LiveSettings> get() = saved.state

    override fun update(change: (LiveSettings) -> LiveSettings) = saved.update(change)
}
