package com.macedonga.visor.data.notifications

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * Whether the phone's notifications go to the glasses at all, on unless the person turns it off,
 * and whether only while the phone is locked.
 */
@Singleton
class DefaultNotifyChoiceRepository @Inject constructor(stores: Stores) : NotifyChoiceRepository {
    private val saved = stores.part(Shelf.SETTINGS, "notify", Choice())
    override val enabled: StateFlow<Boolean> = saved.field { it.mirror }
    val onlyLocked: StateFlow<Boolean> = saved.field { it.onlyLocked }

    override fun set(on: Boolean) = saved.update { it.copy(mirror = on) }

    fun setOnlyLocked(on: Boolean) = saved.update { it.copy(onlyLocked = on) }

    // Only while locked is off unless asked: someone using the phone already sees what came in.
    @Serializable
    private data class Choice(val mirror: Boolean = true, val onlyLocked: Boolean = false)
}
