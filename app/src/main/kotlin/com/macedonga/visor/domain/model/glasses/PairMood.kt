package com.macedonga.visor.domain.model.glasses

/** The batteries a status line shows; [here] when they are live. */
class ShownBattery(val here: Boolean, val glasses: Int?, val case: Int?)

fun shownBattery(mood: Mood, live: Battery?, liveCase: Int?, remembered: LastBattery?): ShownBattery {
    val here = live != null && !mood.away
    // Asleep or docked, the last percentage is still close to true; out of reach or still looking, it would mislead.
    val keep = mood == Mood.ASLEEP || mood == Mood.IN_CASE || !mood.away
    return ShownBattery(
        here = here,
        glasses = if (here) live.percent.toInt() else remembered?.glasses?.takeIf { keep },
        case = if (here) liveCase ?: remembered?.case else remembered?.case?.takeIf { keep },
    )
}

/** The word for a pair that has gone quiet, from how it last was. */
fun restingMood(posture: LastPosture, nearby: Boolean): Mood = when {
    posture.inCase -> Mood.IN_CASE
    posture.folded || nearby -> Mood.ASLEEP
    else -> Mood.FAR
}
