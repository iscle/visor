package com.macedonga.visor.domain.model.glasses

const val CAMERA_PHOTO_STARTED = "CAPTURE_PHOTO_STARTED"
const val CAMERA_VIDEO_STARTED = "CAPTURE_VIDEO_STARTED"
const val HINGE_CLOSED = "CLOSED"

data class GlassesBattery(
    val percent: Long,
    val charging: Boolean,
    val chargeState: String,
    val health: String,
    val volts: Double,
    val temperatureC: Double,
)

/** What the glasses know about their charging case. */
data class CaseBattery(
    val known: Boolean,
    val present: Boolean,
    val level: Int,
    val scale: Long,
    val percent: Int?,
    val charging: Boolean,
    val health: String,
    val serial: String?,
    val firmware: String?,
    val platform: String,
    val incompatibleCharger: Boolean,
    val liquidDetected: Boolean,
) {
    /** The case's charge in percent, from its level on the glasses' own scale when no percent came; known with the case away too. */
    fun levelPercent(): Int? = when {
        !known || scale <= 0 -> null
        else -> percent ?: (level * 100L / scale).toInt()
    }
}

data class Led(
    val ledOk: Boolean,
    val privacyLedOk: Boolean,
    val ledActive: Boolean,
    val privacyLedActive: Boolean,
)

data class Thermal(
    val health: String,
    /** As pushed. The unit has not been pinned down on hardware, so it is not converted. */
    val temperature: Long,
    val throttling: Boolean,
    /** ThrottleReason by name: UNAVAILABLE, BATTERY, HIGH_TEMPERATURE or NONE. */
    val throttleReason: String,
)

data class Storage(val freeMb: Long, val totalMb: Long)

data class Volume(val level: Long, val percent: Long, val stream: String)

/** What Visor reads of a DeviceState message. */
data class DeviceState(
    val battery: GlassesBattery? = null,
    val caseBattery: CaseBattery? = null,
    val camera: String? = null,
    val hinge: String? = null,
    val led: Led? = null,
    val mount: String? = null,
    val deepSleepPending: Boolean? = null,
    val inDeepSleep: Boolean? = null,
    val thermal: Thermal? = null,
    val streamingActive: Boolean? = null,
    val storage: Storage? = null,
    val volume: Volume? = null,
    val assistantAttention: String? = null,
    // The Display's Neural Band, as the Display reports it: battery (23), how tight it sits (30), which way round (34).
    val bandBattery: Int? = null,
    val bandCharging: Boolean? = null,
    val bandFit: String? = null,
    val bandOrientation: String? = null,
) {
    val worn: Boolean? get() = mount?.let { it == "DON" }
}
