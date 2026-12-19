package com.macedonga.visor.domain.repository.settings

import com.macedonga.visor.domain.model.settings.SettingInfo
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.model.settings.SettingsState
import kotlinx.coroutines.flow.StateFlow

/** The glasses' own settings. */
interface SettingsRepository {
    val catalogue: Map<String, SettingInfo>

    /** Label, group and control for each key, from settings_ui.json. */
    val specs: Map<String, SettingSpec>

    /** Both of the above, for the screens. */
    val map: SettingsMap
    val state: StateFlow<SettingsState>

    /** The value in force: what is stored, else the firmware default. Null when neither is known. */
    fun value(key: String): String?
    fun read(full: Boolean = false)

    /** Write [value] as text: "true"/"false", a number, or a string. False when it cannot be sent. */
    fun write(key: String, value: String): Boolean

    /** A write whose outcome the screens do not show. */
    fun writeQuietly(key: String, value: String): Boolean
}
