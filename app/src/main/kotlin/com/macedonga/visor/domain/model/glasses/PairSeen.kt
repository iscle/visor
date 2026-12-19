package com.macedonga.visor.domain.model.glasses

/** The glasses' batteries as last read, for when they are out of reach. */
data class LastBattery(val glasses: Int, val case: Int?, val at: Long)

/** How the glasses were the last time they said: folded, docked in the case. Their sleep looks like silence. */
data class LastPosture(val folded: Boolean, val inCase: Boolean)

/** What the glasses report besides their battery, live or as last read. */
data class GlassesFacts(val freeMb: Long? = null, val volume: Int? = null, val temperatureC: Double? = null)

/** The case's charge in percent, from its level on the glasses' own scale when no percent came; known with the case away too. */
fun CaseBattery.levelPercent(): Int? = when {
    !known || scale <= 0 -> null
    else -> percent ?: (level * 100L / scale).toInt()
}

/** One pair as last heard from: batteries, how it sat, the home's numbers, and the name it gave itself. */
data class PairSeen(
    val glasses: Int? = null,
    val case: Int? = null,
    // The case was on its charger at that reading.
    val caseCharging: Boolean = false,
    val at: Long = 0,
    val folded: Boolean = false,
    val inCase: Boolean = false,
    val freeMb: Long? = null,
    val volume: Int? = null,
    val temperatureC: Double? = null,
    val name: String? = null,
    // Named here while away: the glasses take the name when they are next connected.
    val nameToSend: Boolean = false,
    // The model, from the build the glasses last gave: what the app shows for this pair while it is away.
    val product: Int? = null,
) {
    val battery: LastBattery? get() = glasses?.let { LastBattery(it, case, at) }
    val posture: LastPosture get() = LastPosture(folded, inCase)
    val facts: GlassesFacts get() = GlassesFacts(freeMb, volume, temperatureC)
}

/** The glasses' setting that holds their name. */
const val PAIR_NAME_KEY = "device_custom_name"
const val PAIR_NAME_MAX = 40
