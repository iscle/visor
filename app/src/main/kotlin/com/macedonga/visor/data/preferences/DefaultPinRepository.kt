package com.macedonga.visor.data.preferences

import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.settings.PinRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/** The quick tiles, in order: "g:<key>" for a glasses setting, "v:<id>" for one of Visor's own, "f:<id>" for a feature. */
@Singleton
class DefaultPinRepository @Inject constructor(stores: Stores) : PinRepository {
    private val saved = stores.part(Shelf.SETTINGS, "pins", DEFAULT)
    override val ids: StateFlow<List<String>> get() = saved.state

    override fun has(id: String): Boolean = id in saved.value

    override fun toggle(id: String) = saved.update { if (id in it) it - id else it + id }

    override fun move(from: Int, to: Int) = saved.update { ids ->
        if (from !in ids.indices || to !in ids.indices) ids else ids.toMutableList()
            .apply { add(to, removeAt(from)) }
    }

    fun set(ids: List<String>) = saved.update { ids }

    companion object {
        val DEFAULT = listOf(
            "g:sg_do_not_disturb",
            "g:wakeword_enabled",
            "v:notifications",
            "g:battery_saver_mode_enabled",
            "g:wear_detection_enabled"
        )
    }
}
