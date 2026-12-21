package com.macedonga.visor.domain.model.settings

enum class SettingKind { BOOL, INT, STR, FLOAT, OTHER }

/** One setting from the tables: svc31 field number, kind, firmware default and RLDrive namespace. */
data class SettingInfo(
    val key: String,
    val field: Int?,
    val kind: SettingKind,
    val default: String?,
    val namespace: String?,
    // This firmware's settingsservice names it.
    val parsed: Boolean,
) {
    // No svc31 field, or one this firmware acks and drops: written into RLDrive, where every key lives.
    val viaDrive: Boolean get() = this.field == null || !parsed

    /** The RLDrive namespace a write goes to: the schema's, else the one the glasses file unknown keys under. */
    val driveNamespace: String get() = namespace ?: "individual_device_settings"
    val writable: Boolean get() = kind in WRITABLE && key !in PROTECTED
}

private val WRITABLE = setOf(SettingKind.BOOL, SettingKind.INT, SettingKind.STR, SettingKind.FLOAT)

// The one key Visor never writes: the skin-temperature controller uses it to shut hot glasses down.
internal val PROTECTED = setOf("sg_disable_thermal_shutdown")

/** Visor will not write [key]. */
fun String.isProtectedSetting(): Boolean = this in PROTECTED

data class SettingsState(
    // Key to raw text, for every setting someone has set. Anything else is at its default.
    val stored: Map<String, String> = emptyMap(),
    val reading: Boolean = false,
    val readAt: Long? = null,
    // Written and not yet seen on a read, key to the value asked for.
    val pending: Map<String, String> = emptyMap(),
    // Written, read back, and still the old value.
    val kept: Set<String> = emptySet(),
    // Written by writeQuietly: how the glasses answer is not shown.
    val quiet: Set<String> = emptySet(),
    // The Meta product id of the glasses last connected (266 for Ray-Ban Meta Gen 2), for what the catalogue offers.
    val product: Int? = null,
    // The serial of the pair these are, so a reader never takes them for another's.
    val pair: String? = null,
    // RLDrive refused before any read: no store for this pair until the app restarts.
    val unserved: Boolean = false,
) {
    /** The value in force: being written, else stored, else the firmware default once read (or once there is no store). */
    fun valueOf(key: String, info: SettingInfo?): String? =
        pending[key] ?: stored[key] ?: info?.default?.takeIf { readAt != null || unserved }

    /** Set on the glasses to something other than the default. */
    fun changed(key: String, info: SettingInfo?): Boolean {
        val have = stored[key] ?: return false
        val default = info?.default ?: return true
        return !info.kind.same(have, default)
    }
}

/** True when the stored text [have] means the same as [want]. RLDrive keeps every value as text. */
fun SettingKind?.same(have: String?, want: String): Boolean = when {
    have == null -> false
    this == SettingKind.BOOL -> have.asBool() == want.asBool()
    this == SettingKind.INT -> have.trim().toLongOrNull() == want.trim().toLongOrNull()
    this == SettingKind.FLOAT -> have.trim().toDoubleOrNull() == want.trim().toDoubleOrNull()
    else -> have == want
}

fun String?.asBool(): Boolean = this?.trim()?.lowercase() in setOf("true", "1")
