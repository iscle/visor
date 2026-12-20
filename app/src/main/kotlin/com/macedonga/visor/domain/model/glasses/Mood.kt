package com.macedonga.visor.domain.model.glasses

/** What the glasses are doing, as the light tells it. */
enum class Mood {
    ABSENT, FAR, SEARCHING, CONNECTED, CHARGING, RECORDING, LOW_BATTERY, IMPORTING, ASLEEP, IN_CASE, GOING_LIVE;

    /** Not talking to the phone now: out of reach, still looking, asleep or docked. */
    val away: Boolean get() = this == FAR || this == ABSENT || this == SEARCHING || this == ASLEEP || this == IN_CASE
}

/** At or below this the battery counts as low. */
const val CRITICAL_PERCENT = 10

fun moodOf(state: GlassesState, live: Boolean): Mood {
    if (state.target == null) return Mood.ABSENT
    val device = state.device
    return when {
        state.link == LinkState.DISCONNECTED || state.link == LinkState.LOST -> Mood.FAR
        state.link != LinkState.READY -> Mood.SEARCHING
        live || device?.streamingActive == true || device?.camera == CAMERA_VIDEO_STARTED -> Mood.RECORDING
        device?.battery?.charging == true -> Mood.CHARGING
        (device?.battery?.percent ?: 100L) <= CRITICAL_PERCENT -> Mood.LOW_BATTERY
        else -> Mood.CONNECTED
    }
}
