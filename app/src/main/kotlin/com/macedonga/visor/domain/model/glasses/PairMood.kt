package com.macedonga.visor.domain.model.glasses

/** The batteries a status line shows; [here] when they are live. */
class ShownBattery(val here: Boolean, val glasses: Int?, val case: Int?)

fun Mood.shownBattery(live: Battery?, liveCase: Int?, remembered: LastBattery?): ShownBattery {
    val here = live != null && !this.away
    // Asleep or docked, the last percentage is still close to true; out of reach or still looking, it would mislead.
    val keep = this == Mood.ASLEEP || this == Mood.IN_CASE || !this.away
    return ShownBattery(
        here = here,
        glasses = if (here) live.percent.toInt() else remembered?.glasses?.takeIf { keep },
        case = if (here) liveCase ?: remembered?.case else remembered?.case?.takeIf { keep },
    )
}

/** The word for a pair that has gone quiet, from how it last was. */
fun LastPosture.restingMood(nearby: Boolean): Mood = when {
    this.inCase -> Mood.IN_CASE
    this.folded || nearby -> Mood.ASLEEP
    else -> Mood.FAR
}
