package com.macedonga.visor.domain.model.settings

import com.macedonga.visor.domain.model.glasses.isDisplayProduct

/** The settings Visor knows of: what the firmware calls each, and how a screen shows it. */
class SettingsMap(val catalogue: Map<String, SettingInfo>, val specs: Map<String, SettingSpec>) {
    /** Every key Visor knows of: the tables, the mapping, and whatever the glasses hold beyond them. */
    fun keys(state: SettingsState): Set<String> = catalogue.keys + specs.keys + state.stored.keys

    /** The keys shown for glasses of [product]: those they have and something acts on, without another model's groups. */
    fun shown(state: SettingsState, product: Int?): List<String> = keys(state).filter { shows(it, product) }

    /** Whether [key] is shown for glasses of [product]; see [shown]. */
    fun shows(key: String, product: Int?): Boolean = spec(key).let { s ->
        s.offeredOn(product) && (product == null || product.isDisplayProduct() || s.group !in DISPLAY_GROUPS)
    }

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
