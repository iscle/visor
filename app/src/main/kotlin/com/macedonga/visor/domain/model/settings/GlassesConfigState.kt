package com.macedonga.visor.domain.model.settings

/** One MobileConfig param from the glasses' params map. */
class McParam(val name: String, val type: McType, val slot: Int, val sessionless: Boolean)

enum class ConfigBusy { READING, READING_FULL, SENDING }

/** How the last read or write ended; [why] is a write's failure. */
data class ConfigNote(val kind: Kind, val why: String = "") {
    enum class Kind { NOT_READ, SENT, RESENT, NOT_SENT }
}

data class ConfigState(
    // The glasses' own values by param name, from their last bug report or from the last write.
    val values: Map<String, McValue> = emptyMap(),
    // What the last bug report showed, so a write is only taken as landed once a report says so.
    val reported: Map<String, McValue> = emptyMap(),
    val reportedAt: Long? = null,
    val params: Map<String, McParam> = emptyMap(),
    // The values from before Visor's first write, the way back.
    val baseline: Map<String, McValue>? = null,
    val readAt: Long? = null,
    // The glasses' boot as the last report named it: a new one means they restarted since.
    val boot: String? = null,
    val busy: ConfigBusy? = null,
    val note: ConfigNote? = null,
    // No lite bug report to read the configuration from (svc7006 refused, or AirShield 16), and nothing read before.
    val unserved: Boolean = false,
) {
    /** Whether the glasses' own value of [name] is a bool that is on. */
    fun isOn(name: String): Boolean = values[name] == McValue.Bool(true)
}
