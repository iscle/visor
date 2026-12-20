package com.macedonga.visor.data.preferences

import android.content.Context
import com.macedonga.visor.domain.repository.settings.PinRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The quick tiles, in order: "g:<key>" for a glasses setting, "v:<id>" for one of Visor's own, "f:<id>" for a feature. */
@Singleton
class Pins @Inject constructor(@ApplicationContext context: Context) : PinRepository {
    private val prefs = context.getSharedPreferences("pins", Context.MODE_PRIVATE)
    private val _ids = MutableStateFlow(prefs.getString(KEY, null)?.split(',')?.filter { it.isNotEmpty() } ?: DEFAULT)
    override val ids: StateFlow<List<String>> = _ids.asStateFlow()

    override fun has(id: String): Boolean = id in _ids.value

    override fun toggle(id: String) = save(if (has(id)) _ids.value - id else _ids.value + id)

    override fun move(from: Int, to: Int) {
        val list = _ids.value.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        list.add(to, list.removeAt(from))
        save(list)
    }

    fun set(ids: List<String>) = save(ids)

    private fun save(ids: List<String>) {
        _ids.value = ids
        prefs.edit().putString(KEY, ids.joinToString(",")).apply()
    }

    companion object {
        private const val KEY = "ids"
        val DEFAULT = listOf("g:sg_do_not_disturb", "g:wakeword_enabled", "v:notifications", "g:battery_saver_mode_enabled", "g:wear_detection_enabled")
    }
}
