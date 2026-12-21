package com.macedonga.visor.domain.model.glasses

/** What the glasses are doing, as the light tells it. */
enum class GlassesStatus {
    ABSENT, FAR, SEARCHING, CONNECTED, CHARGING, RECORDING, LOW_BATTERY, IMPORTING, ASLEEP, IN_CASE, GOING_LIVE;

    /** Not talking to the phone now: out of reach, still looking, asleep or docked. */
    val away: Boolean get() = this == FAR || this == ABSENT || this == SEARCHING || this == ASLEEP || this == IN_CASE
}

/** At or below this the battery counts as low. */
const val CRITICAL_PERCENT = 10

fun GlassesState.status(live: Boolean): GlassesStatus {
    if (this.target == null) return GlassesStatus.ABSENT
    val device = this.deviceState
    return when {
        this.link == LinkState.DISCONNECTED || this.link == LinkState.LOST -> GlassesStatus.FAR
        this.link != LinkState.READY -> GlassesStatus.SEARCHING
        live || device?.streamingActive == true || device?.camera == CameraState.CaptureVideoStarted -> GlassesStatus.RECORDING
        device?.battery?.charging == true -> GlassesStatus.CHARGING
        (device?.battery?.percent ?: 100L) <= CRITICAL_PERCENT -> GlassesStatus.LOW_BATTERY
        else -> GlassesStatus.CONNECTED
    }
}
