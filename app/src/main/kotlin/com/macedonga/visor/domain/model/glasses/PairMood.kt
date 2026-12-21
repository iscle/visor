package com.macedonga.visor.domain.model.glasses

/** The batteries a status line shows; [here] when they are live. */
class ShownBattery(val here: Boolean, val glasses: Int?, val case: Int?)

fun GlassesStatus.shownBattery(live: GlassesBattery?, liveCase: Int?, remembered: LastBattery?): ShownBattery {
    val here = live != null && !this.away
    // Asleep or docked, the last percentage is still close to true; out of reach or still looking, it would mislead.
    val keep = this == GlassesStatus.ASLEEP || this == GlassesStatus.IN_CASE || !this.away
    return ShownBattery(
        here = here,
        glasses = if (here) live.percent.toInt() else remembered?.glasses?.takeIf { keep },
        case = if (here) liveCase ?: remembered?.case else remembered?.case?.takeIf { keep },
    )
}

/** The word for a pair that has gone quiet, from how it last was. */
fun LastPosture.restingStatus(nearby: Boolean): GlassesStatus = when {
    this.inCase -> GlassesStatus.IN_CASE
    this.folded || nearby -> GlassesStatus.ASLEEP
    else -> GlassesStatus.FAR
}
