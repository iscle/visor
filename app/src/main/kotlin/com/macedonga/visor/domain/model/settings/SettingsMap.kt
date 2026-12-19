package com.macedonga.visor.domain.model.settings

/** The settings Visor knows of: what the firmware calls each, and how a screen shows it. */
class SettingsMap(val catalogue: Map<String, SettingInfo>, val specs: Map<String, SettingSpec>) {
    /** Every key Visor knows of: the tables, the mapping, and whatever the glasses hold beyond them. */
    fun keys(state: SettingsState): Set<String> = catalogue.keys + specs.keys + state.stored.keys

    /** The mapping for [key], or a read-only stand-in for a key the glasses hold that nothing maps. */
    fun spec(key: String): SettingSpec = specs[key] ?: SettingSpec(
        key = key,
        label = key.replace('_', ' ').replaceFirstChar { it.uppercase() },
        note = null,
        group = OTHER,
        control = Control.ReadOnly,
        invert = false,
        confidence = "low",
    )

    companion object {
        const val OTHER = "Other"
    }
}
