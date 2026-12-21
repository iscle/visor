package com.macedonga.visor.data.glasses.transport

/** An L2CAP channel to open: [psm], and whether it is the secure (encrypted, bonded) kind. */
data class L2capTarget(val psm: Int, val secure: Boolean)

/**
 * The glasses' PSM characteristic: bytes 0-1 the legacy PSM, opened insecure, and bytes 2-3 the secure one, both
 * little-endian; 0 is none. Meta's app opens the secure one with `createL2capChannel`.
 */
class PsmValues(val legacy: Int?, val secure: Int?, private val picked: Int?) {

    /** Secure first, as Meta's app; then insecure on the legacy PSM; then what Visor opened before it knew the two. */
    val targets: List<L2capTarget>
        get() = listOfNotNull(
            secure?.let { L2capTarget(it, secure = true) },
            legacy?.let { L2capTarget(it, secure = false) },
            picked?.let { L2capTarget(it, secure = false) },
        ).distinct()

    override fun toString(): String = "legacy ${legacy ?: "none"}, secure ${secure ?: "none"}"

    companion object {
        fun parse(value: ByteArray): PsmValues? {
            val words = (0 until value.size / 2).map { (value[it * 2].toInt() and 0xFF) or ((value[it * 2 + 1].toInt() and 0xFF) shl 8) }
            // Visor's old pick: the first word in the LE dynamic range, else a fixed one.
            val picked = words.firstOrNull { it in 0x80..0xFF } ?: words.firstOrNull { it in 0x01..0x7F }
            val legacy = words.getOrNull(0)?.takeIf { it in 0x01..0xFF }
            val secure = words.getOrNull(1)?.takeIf { it in 0x01..0xFF }
            if (legacy == null && secure == null && picked == null) return null
            return PsmValues(legacy, secure, picked)
        }
    }
}

/** In which order to open L2CAP: what opened last time, what the glasses name, then [defaultPsm] insecure, as before. */
class L2capPlan(private val defaultPsm: Int) {
    fun targets(remembered: L2capTarget?, values: PsmValues?): List<L2capTarget> =
        (listOfNotNull(remembered) + values?.targets.orEmpty() + L2capTarget(defaultPsm, secure = false)).distinct()
}
