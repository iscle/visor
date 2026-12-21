package com.macedonga.visor

import com.macedonga.visor.data.pairs.BatteryLog
import com.macedonga.visor.data.pairs.DefaultBatteryRepository
import com.macedonga.visor.data.pairs.glassesBattery
import com.macedonga.visor.data.proto.meta.batteryhome.BatteryHomeResponse
import com.macedonga.visor.data.proto.meta.batteryhome.ChargingEventType
import com.macedonga.visor.data.proto.meta.batteryhome.batteryEvent
import com.macedonga.visor.data.proto.meta.batteryhome.batteryEvents
import com.macedonga.visor.data.proto.meta.batteryhome.batteryHomeResponse
import com.macedonga.visor.data.proto.meta.batteryhome.batteryLevelEvent
import com.macedonga.visor.data.proto.meta.batteryhome.chargingEvent
import com.macedonga.visor.domain.model.glasses.BatteryPoint
import com.macedonga.visor.domain.model.glasses.history
import com.macedonga.visor.domain.model.glasses.mergedWith
import com.macedonga.visor.domain.model.glasses.minutesToFull
import com.macedonga.visor.domain.model.glasses.wakeTime
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class BatteryTest {
    private val min = 60_000L
    private val t0 = 1_800_000_000_000L

    /** A charge from [from] to [to] percent, a percent every [each] minutes. */
    private fun charge(start: Long, from: Int, to: Int, each: Double) = (from..to).map { BatteryPoint(start + ((it - from) * each * min).toLong(), it, true) }

    @Test fun `no estimate without a charge seen, or when full or not charging`() {
        assertNull(emptyList<BatteryPoint>().minutesToFull(t0))
        assertNull((listOf(BatteryPoint(t0, 40, true))).minutesToFull(t0))
        assertNull((listOf(BatteryPoint(t0, 100, true))).minutesToFull(t0))
        assertNull((charge(t0, 10, 50, 1.0) + BatteryPoint(t0 + 60 * min, 50, false)).minutesToFull(t0 + 60 * min))
    }

    @Test fun `time to full goes by how long each percent took before`() {
        // Yesterday: a percent a minute to 80, then 2 to 90, then 4 to full.
        val day = t0 - 86_400_000L
        val before = charge(day, 20, 80, 1.0) + charge(day + 60 * min, 80, 90, 2.0).drop(1) + charge(day + 80 * min, 90, 100, 4.0).drop(1) +
            BatteryPoint(day + 200 * min, 100, false)
        val now = listOf(BatteryPoint(t0, 50, false), BatteryPoint(t0 + 1, 50, true))
        val left = (before + now).minutesToFull(t0 + 1)!!
        // 30 + 20 + 40 minutes.
        assertEquals(90.0, left, 1.0)
        // Twice as fast this time, now at 56: (24 + 20 + 40) / 2.
        val fast = before + charge(t0, 50, 56, 0.5)
        assertEquals(42.0, fast.minutesToFull(t0 + 3 * min)!!, 0.5)
    }

    @Test fun `with a short history the slowing near full is assumed`() {
        val points = charge(t0, 30, 40, 1.0)
        val left = points.minutesToFull(t0 + 10 * min)!!
        // 40 below 80 at 1, 10 at 1.4, 10 at 2.4.
        assertEquals(40 + 14 + 24.0, left, 1.0)
    }

    @Test fun `a gap in the readings is no slow charge`() {
        val points = charge(t0, 30, 40, 1.0) + BatteryPoint(t0 + 600 * min, 41, true)
        // At 41: 39 below 80 at a minute each, then 14 and 24.
        assertEquals(39 + 14 + 24.0, points.minutesToFull(t0 + 600 * min)!!, 1.0)
    }

    @Test fun `charges of the week and their length`() {
        val a = charge(t0, 20, 30, 3.0) + BatteryPoint(t0 + 40 * min, 30, false)
        val b = listOf(BatteryPoint(t0 + 100 * min, 25, false), BatteryPoint(t0 + 300 * min, 90, false))
        val h = (a + b).history(t0 + 400 * min)
        // The second was out of reach: only the higher level says it was on charge.
        assertEquals(2, h.charges)
        assertEquals(30 * min, h.chargeMs)
        assertNull(h.fullAt)
        assertEquals(0, a.history(t0 + 8 * 86_400_000L).charges)
    }

    @Test fun `the glasses' history takes the place of Visor's for its time`() {
        val mine = listOf(BatteryPoint(t0, 80, false), BatteryPoint(t0 + 10 * min, 70, false), BatteryPoint(t0 + 100 * min, 50, false))
        val theirs = listOf(BatteryPoint(t0 + 5 * min, 79, false), BatteryPoint(t0 + 50 * min, 79, false), BatteryPoint(t0 + 60 * min, 60, true))
        assertEquals(
            listOf(BatteryPoint(t0, 80, false), BatteryPoint(t0 + 5 * min, 79, false), BatteryPoint(t0 + 60 * min, 60, true), BatteryPoint(t0 + 100 * min, 50, false)),
            mine.mergedWith(theirs),
        )
    }

    @Test fun `the glasses' events become readings`() {
        val r = batteryHomeResponse {
            events = batteryEvents {
                events += batteryEvent { timestampMs = t0 + 2; levelEvent = batteryLevelEvent { levelPercent = 42 } }
                events += batteryEvent { timestampMs = t0; levelEvent = batteryLevelEvent { levelPercent = 40 } }
                events += batteryEvent { timestampMs = t0 + 3; chargingEvent = chargingEvent { type = ChargingEventType.CHARGING_END; levelPercent = 44 } }
                events += batteryEvent { timestampMs = t0 + 4; levelEvent = batteryLevelEvent { levelPercent = 43 } }
                events += batteryEvent { timestampMs = 0; levelEvent = batteryLevelEvent { levelPercent = 1 } }
                // Neither a level nor a charge, and a charge without its level: no 0% in the chart.
                events += batteryEvent { timestampMs = t0 + 5 }
                events += batteryEvent { timestampMs = t0 + 6; levelEvent = batteryLevelEvent { } }
            }
        }
        assertEquals(
            listOf(BatteryPoint(t0, 40, true), BatteryPoint(t0 + 2, 42, true), BatteryPoint(t0 + 3, 44, false), BatteryPoint(t0 + 4, 43, false)),
            (BatteryHomeResponse.parseFrom(r.toByteArray())).glassesBattery(),
        )
        assertEquals(emptyList<BatteryPoint>(), BatteryHomeResponse.getDefaultInstance().glassesBattery())
    }

    @Test fun `the log keeps a week and survives a bad line`() {
        val dir = Files.createTempDirectory("battery").toFile()
        val log = BatteryLog(dir)
        log.add("AB-1", BatteryPoint(t0 - 8 * 86_400_000L, 10, false))
        log.add("AB-1", BatteryPoint(t0, 50, true))
        // A line cut short by a crash, with the next one run into it.
        dir.listFiles()!!.single().appendText("broken\n$t0,4")
        dir.listFiles()!!.single().appendText("${t0 + 1},50,1\n$t0,456,0\n")
        assertEquals(listOf(BatteryPoint(t0, 50, true)), log.read("AB-1", t0 + 1))
        log.merge("AB-1", listOf(BatteryPoint(t0 + 1, 51, true)), t0 + 1)
        assertEquals(2, dir.listFiles()!!.single().readLines().size)
        log.forget("AB-1")
        assertEquals(emptyList<BatteryPoint>(), log.read("AB-1", t0))
    }

    @Test fun `the day starts at the first of the alarm and the usual time, within the night`() {
        val zone = ZoneId.of("Europe/Rome")
        val night = ZonedDateTime.of(2026, 3, 28, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        val seven = DefaultBatteryRepository.nextAt(7 * 60, night, zone)
        // Over the clock change: 7:00 is 6 h 30 away, not 7 h 30.
        assertEquals(ZonedDateTime.of(2026, 3, 29, 7, 0, 0, 0, zone).toInstant().toEpochMilli(), seven)
        assertEquals(seven, night.wakeTime(null, seven))
        assertEquals(seven - 3_600_000, night.wakeTime(seven - 3_600_000, seven))
        assertEquals(seven, night.wakeTime(night + 20 * 3_600_000L, seven))
        assertNull(night.wakeTime(night - 1, null))
        assertEquals(DefaultBatteryRepository.nextAt(0, night, zone), ZonedDateTime.of(2026, 3, 29, 0, 0, 0, 0, zone).toInstant().toEpochMilli())
    }
}
