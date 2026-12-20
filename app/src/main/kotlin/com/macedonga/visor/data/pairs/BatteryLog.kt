package com.macedonga.visor.data.pairs

import com.macedonga.visor.domain.model.glasses.BATTERY_KEPT_MS
import com.macedonga.visor.domain.model.glasses.BatteryPoint
import com.macedonga.visor.domain.model.glasses.mergeBattery
import java.io.File
import java.io.IOException

/** Each pair's battery readings, a file of lines per pair: a new one is added at the end, not the whole week written again. */
class BatteryLog(private val dir: File) {

    @Synchronized
    fun read(serial: String, now: Long): List<BatteryPoint> = all(serial).filter { it.at > now - BATTERY_KEPT_MS && it.at <= now + CLOCK_SLIP_MS }

    @Synchronized
    fun add(serial: String, point: BatteryPoint) = write { file(serial).appendText(line(point)) }

    /** Puts [points], the glasses' own history, in place of what is here for that time, and drops what is too old. */
    @Synchronized
    fun merge(serial: String, points: List<BatteryPoint>, now: Long): List<BatteryPoint> =
        mergeBattery(read(serial, now), points).also { merged -> write { file(serial).writeText(merged.joinToString("", transform = ::line)) } }

    @Synchronized
    fun forget(serial: String) {
        file(serial).delete()
    }

    private fun all(serial: String): List<BatteryPoint> = try {
        file(serial).readLines().mapNotNull(::point).sortedBy { it.at }
    } catch (_: IOException) {
        emptyList()
    }

    // A reading lost costs a dent in the chart, nothing more.
    private fun write(work: () -> Unit) {
        try {
            dir.mkdirs()
            work()
        } catch (_: IOException) {
        }
    }

    private fun file(serial: String) = File(dir, serial.filter { it.isLetterOrDigit() } + ".csv")

    private fun line(p: BatteryPoint) = "${p.at},${p.percent},${if (p.charging) 1 else 0}\n"

    private fun point(line: String): BatteryPoint? {
        // A line cut by a crash runs into the next one: it has more parts, or a level no battery has.
        val parts = line.split(',')
        if (parts.size != 3) return null
        val percent = parts[1].toIntOrNull()?.takeIf { it in 0..100 } ?: return null
        return BatteryPoint(parts[0].toLongOrNull() ?: return null, percent, parts[2] == "1")
    }

    private companion object {
        const val CLOCK_SLIP_MS = 600_000L
    }
}
