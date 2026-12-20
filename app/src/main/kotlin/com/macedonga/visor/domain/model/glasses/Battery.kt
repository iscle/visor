package com.macedonga.visor.domain.model.glasses

/** The glasses' battery at one moment. */
data class BatteryPoint(val at: Long, val percent: Int, val charging: Boolean)

/** A week of one pair's battery: the readings in order, and what they come to. */
data class BatteryHistory(
    val points: List<BatteryPoint> = emptyList(),
    /** How often they were put on charge in the last week, and how long a charge took on average. */
    val charges: Int = 0,
    val chargeMs: Long? = null,
    /** When they will be full, while they charge and enough charging was seen to tell. */
    val fullAt: Long? = null,
)

/** A charge as the readings show it, from the first to the last one taken on the charger. */
private fun charges(points: List<BatteryPoint>): List<List<BatteryPoint>> {
    val out = mutableListOf<MutableList<BatteryPoint>>()
    var last: BatteryPoint? = null
    for (p in points) {
        val before = last
        when {
            p.charging && before?.charging == true && p.percent >= before.percent - 1 -> out.last() += p
            p.charging -> out += mutableListOf(p)
            // Charged out of the phone's reach: only the higher level tells.
            before != null && !before.charging && p.percent >= before.percent + UNSEEN_RISE -> out += mutableListOf(p)
        }
        last = p
    }
    return out
}

/** What [points] say, as of [now]. */
fun batteryHistory(points: List<BatteryPoint>, now: Long): BatteryHistory {
    val week = charges(points.filter { it.at >= now - BATTERY_KEPT_MS })
    val long = week.map { it.last().at - it.first().at }.filter { it >= MINUTE_MS }
    return BatteryHistory(
        points = points,
        charges = week.size,
        chargeMs = if (long.isEmpty()) null else long.average().toLong(),
        fullAt = minutesToFull(points, now)?.let { now + (it * MINUTE_MS).toLong() },
    )
}

/**
 * How many minutes until the glasses are full; null when they do not charge, are full, or no charge of theirs was seen.
 * Worked out from how long each percent took them before, and how fast this charge goes compared with that.
 */
fun minutesToFull(points: List<BatteryPoint>, now: Long): Double? {
    val last = points.lastOrNull()?.takeIf { it.charging && it.percent < FULL } ?: return null
    val sessions = charges(points).map(::minutesPerPercent)
    val seen = sessions.flatten()
    if (seen.isEmpty()) return null
    val usual = median(seen.map { (level, minutes) -> minutes / SLOWING[band(level)] })
    val pace = SLOWING.indices.map { b ->
        val own = seen.filter { band(it.first) == b }.map { it.second }
        if (own.size >= ENOUGH) median(own) else usual * SLOWING[b]
    }
    val here = sessions.last()
    val speed = if (here.size >= ENOUGH) median(here.map { (level, minutes) -> minutes / pace[band(level)] }) else 1.0
    val left = (last.percent until FULL).sumOf { pace[band(it)] } * speed.coerceIn(0.4, 2.5)
    // The level may have been reached a while ago, but this percent is not done yet.
    val since = points.takeLastWhile { it.charging && it.percent == last.percent }.first().at
    val waited = ((now - since).coerceAtLeast(0) / MINUTE_MS.toDouble()).coerceAtMost(pace[band(last.percent)] * speed)
    return (left - waited).coerceAtLeast(1.0)
}

/** Each percent gained in [session], with the minutes it took. A long wait is a gap in the readings, or charging held back. */
private fun minutesPerPercent(session: List<BatteryPoint>): List<Pair<Int, Double>> {
    val rises = session.filterIndexed { i, p -> i == 0 || p.percent > session[i - 1].percent }
    return rises.zipWithNext().flatMap { (a, b) ->
        val gained = b.percent - a.percent
        if (gained <= 0) return@flatMap emptyList()
        val each = (b.at - a.at) / MINUTE_MS.toDouble() / gained
        if (each <= 0 || each > TOO_SLOW) emptyList() else (a.percent until b.percent).map { it to each }
    }
}

private fun median(of: List<Double>): Double = of.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

private fun band(level: Int): Int = if (level < 80) 0 else if (level < 90) 1 else 2

/** [older] with [newer] in place of what it says about the same time, without the readings that say nothing new. */
fun mergeBattery(older: List<BatteryPoint>, newer: List<BatteryPoint>): List<BatteryPoint> {
    if (newer.isEmpty()) return older
    val span = newer.first().at..newer.last().at
    val all = (older.filter { it.at !in span } + newer).sortedBy { it.at }
    return all.filterIndexed { i, p -> i == 0 || all[i - 1].let { it.percent != p.percent || it.charging != p.charging } }
}

/** The level at [at], as the last reading before it has it; null before the first. */
fun List<BatteryPoint>.levelAt(at: Long): BatteryPoint? = lastOrNull { it.at <= at }

/** When the day starts: at the next [alarm] or the [usual] time, whichever is first; null when neither is within the night. */
fun wakeTime(now: Long, alarm: Long?, usual: Long?): Long? =
    listOfNotNull(alarm, usual).filter { it > now && it - now <= NIGHT_MS }.minOrNull()

/** How long readings are kept. */
const val BATTERY_KEPT_MS = 7 * 24 * 3_600_000L

private const val MINUTE_MS = 60_000L
private const val NIGHT_MS = 14 * 3_600_000L
private const val FULL = 100
private const val UNSEEN_RISE = 4
private const val ENOUGH = 3
private const val TOO_SLOW = 12.0

// A lithium cell takes less the fuller it is: how much longer a percent takes below 80, up to 90, and above.
private val SLOWING = listOf(1.0, 1.4, 2.4)
