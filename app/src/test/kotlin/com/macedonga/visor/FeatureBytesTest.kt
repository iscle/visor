package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.pairs.DefaultBatteryRepository
import com.macedonga.visor.data.pairs.FindMySound
import com.macedonga.visor.data.proto.meta.batteryhome.batteryEvent
import com.macedonga.visor.data.proto.meta.batteryhome.batteryEvents
import com.macedonga.visor.data.proto.meta.batteryhome.batteryHomeResponse
import com.macedonga.visor.data.proto.meta.batteryhome.batteryLevelEvent
import com.macedonga.visor.domain.model.glasses.BatteryPoint
import com.macedonga.visor.domain.model.glasses.RingPhase
import java.util.TimeZone
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The glasses' find-my and battery services, as the phone speaks them, against recorded.txt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class FeatureBytesTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }
    private fun bound(feature: Int) = Pb.int(1, feature.toLong()) + Pb.int(2, 1)

    @Test
    fun `a sound to find the glasses by, and its stop`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val sound = FindMySound(glasses, log)
        val start = async { sound.play(start = true) }
        line.pinNext("find my lease")
        session.say(56, 3, bound(28))
        val ask = line.pinNext("find my start", "1" to ::isUuidText)
        val id = String(Pb.read(ask.payload).getValue(1).single() as ByteArray)
        // Another request's answer is not this one's.
        session.say(11029, 2, Pb.text(1, PAIR_UUID) + Pb.int(2, 3))
        session.say(11029, 2, Pb.text(1, id) + Pb.int(2, 1))
        assertEquals(RingPhase.RINGING, start.await())
        line.pinNext("find my release")

        val stop = async { sound.play(start = false) }
        line.next()
        session.say(56, 3, bound(28))
        val ended = line.next()
        assertEquals("the stop names the start", id, String(Pb.read(ended.payload).getValue(1).single() as ByteArray))
        ended.pinned("find my stop", "1" to ::isUuidText)
        session.say(11029, 2, Pb.text(1, id) + Pb.int(2, 2))
        assertEquals(RingPhase.IDLE, stop.await())
    }

    @Test
    fun `glasses without the service refuse the lease`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val start = async { FindMySound(glasses, log).play(start = true) }
        line.next()
        // A bind of another feature is no answer to this lease.
        session.say(56, 3, bound(18))
        session.say(56, 4, ByteArray(0))
        assertEquals(RingPhase.UNSUPPORTED, start.await())
        val release = line.next()
        assertEquals(2, release.type)
    }

    @Test
    fun `the glasses' battery history is asked for and kept, and the night answered`() = lineTest { line ->
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            val (glasses, session) = connected(line)
            val battery = DefaultBatteryRepository(app, glasses, log, OwnDisk().stores, testScopes())
            battery.refresh()
            line.pinNext("battery history request")
            val now = System.currentTimeMillis()
            val answer = batteryHomeResponse {
                events = batteryEvents {
                    events += batteryEvent { timestampMs = now - 3_600_000; levelEvent = batteryLevelEvent { levelPercent = 80 } }
                    events += batteryEvent { timestampMs = now - 60_000; levelEvent = batteryLevelEvent { levelPercent = 70 } }
                }
            }
            session.say(69, 2, answer.toByteArray())
            val h = withTimeout(5_000) { battery.history.first { it.points.size == 2 } }
            assertEquals(listOf(80, 70), h.points.map(BatteryPoint::percent))

            // No alarm in Robolectric: the usual time answers, if it is within the night.
            battery.setWakeAt(null)
            line.ask(battery.adaptive, 11038, 1)
            val notTonight = line.next()
            assertEquals(2, notTonight.type)
            assertEquals(2L, Pb.read(notTonight.payload).getValue(1).single())
            val soon = ((now / 60_000 + 120) % 1440).toInt()
            battery.setWakeAt(soon)
            line.ask(battery.adaptive, 11038, 1)
            val wake = Pb.read(line.next().payload)
            assertEquals(1L, wake.getValue(1).single())
            val at = wake.getValue(2).single() as Long
            assertTrue("about two hours on", at - now in 60 * 60_000L..121 * 60_000L)
            assertTrue((wake.getValue(3).single() as Long) >= now)

            // Turned off, the glasses hear DISABLED and no time.
            battery.setAdaptiveCharging(false)
            line.ask(battery.adaptive, 11038, 1)
            val off = Pb.read(line.next().payload)
            assertEquals(3L, off.getValue(1).single())
            assertFalse(2 in off)
            assertFalse(battery.adaptiveCharging.value)
        } finally {
            TimeZone.setDefault(zone)
        }
    }
}
