package com.macedonga.visor

import com.macedonga.visor.data.glasses.protocol.Constellation
import com.macedonga.visor.data.glasses.protocol.Constellation.Geo
import com.macedonga.visor.data.glasses.protocol.Constellation.Stamp
import com.macedonga.visor.data.glasses.protocol.ProtocolFormatException
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

/** The maps messages of svc11004: what goes out against recorded.txt, what comes in built by hand. */
class ConstellationTest {
    private val constellation = Constellation()

    private val clock = 1_700_000_000_123
    private val stamp = Stamp(5, -1)
    private val trip = Stamp(6, 7)
    private val fullFix = Constellation.Fix(45.5, -9.25, 120.5, 1_700_000_000_123_456_789, 270.0, 1.5, 3.0, 4.0, 5.0, 6.0)
    private val bareFix = Constellation.Fix(45.5, -9.25, null, 1)
    private fun turn(street: String?) = Constellation.Maneuver(3, "Turn left", "Turn left onto X", "X", "left", street, 4, 5, 120.5, 60.0, Constellation.WALKING)
    private fun route(turns: List<Constellation.Maneuver>) =
        Constellation.Route("r1", byteArrayOf(1, 2, 3), turns, Geo(45.5, -9.25), Geo(45.6, -9.35), 1234.5, 600.0, "_p~iF", clock)

    @Test
    fun `the init is JSON`() = assertEquals(
        """{"min_version":1,"current_version":26,"channel_options":{"receiveLocation":false,"receiveRouteOptions":true,"receiveRouteResult":false,""" +
            """"receiveNavigationOptions":true,"receiveNavigatorState":false,"receiveActiveRoute":false,"receiveRouteProgress":false,"receiveNotification":false,"receiveDebugOptions":false}}""",
        constellation.init().decodeToString(),
    )

    @Test
    fun `a location, every optional there or none`() {
        pin("constellation location full", constellation.location(clock, stamp, fullFix))
        pin("constellation location bare", constellation.location(clock, stamp, bareFix))
        assertEquals(stamp, constellation.stampOf(constellation.location(clock, stamp, bareFix)))
    }

    @Test
    fun `routes and their absence`() {
        pin("constellation route", constellation.routeResult(clock, stamp, trip, route(listOf(turn("X"), turn(null))), null))
        pin("constellation route, no turns", constellation.routeResult(clock, stamp, trip, route(emptyList()), null))
        pin("constellation no route", constellation.routeResult(clock, stamp, trip, null, "no way \u00e9"))
        pin("constellation active route", constellation.activeRoute(clock, stamp, trip, route(listOf(turn("X")))))
        pin("constellation active route over", constellation.activeRoute(clock, stamp, trip, null))
        // A count over 127 takes a second byte.
        pin("constellation long text", sha256(constellation.routeResult(clock, stamp, trip, route(List(130) { turn("X".repeat(200)) }), null)))
    }

    @Test
    fun `trip messages`() {
        pin("constellation navigator state", constellation.navigatorState(clock, stamp, trip, Constellation.REROUTING))
        val progress = Constellation.Progress("r1", Constellation.Metrics(.25, 1.0, 2.0, 3.0), 2, Constellation.Metrics(.5, 4.0, 5.0, 6.0), bareFix, 9)
        pin("constellation progress", constellation.routeProgress(clock, stamp, trip, progress))
        pin("constellation notice", constellation.maneuverNotice(clock, stamp, trip, turn("X"), "n1"))
        pin("constellation notice, no street", constellation.maneuverNotice(clock, stamp, trip, turn(null), "n1"))
    }

    /** The Display's writer, by hand: little endian, a presence byte before an optional, counts as varints. */
    private class Body {
        val out = ByteArrayOutputStream()
        fun u8(vararg v: Int) = apply { v.forEach(out::write) }
        fun u32(v: Int) = apply { repeat(4) { out.write(v shr (8 * it)) } }
        fun u64(v: Long) = apply { repeat(8) { out.write((v shr (8 * it)).toInt()) } }
        fun f64(v: Double) = u64(v.toRawBits())
        fun str(s: String) = apply { check(s.length < 128); out.write(s.length); out.write(s.toByteArray()) }
        fun head() = u64(99).u64(5).u64(-1)
        fun geo(lat: Double, lng: Double, altitude: Boolean) = f64(lat).f64(lng).apply { if (altitude) u8(1).f64(3.0) else u8(0) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun Body.place(full: Boolean) = apply {
        str("id").str("name")
        if (!full) { u8(0).geo(1.0, 2.0, false).u8(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0); return@apply }
        u8(1).str("address").geo(1.0, 2.0, true)
        u8(1).str("a").str("b").str("c") // attributes
        u8(1).geo(3.0, 4.0, false)
        u8(1).u32(1).str("h").u8(1).u32(2).u8(0)
        u8(1).u32(3)
        u8(1).u8(1).f64(1.0).u8(1).u32(1).u8(0).u8(0) // rating
        u8(2).u32(1).str("x").u8(0).u32(2).str("y").u8(1).u32(3).str("z")
        u8(1).u32(4)
        u8(1).str("phone").u8(0)
        u8(1).str("p").str("q")
        u8(1).u8(1).str("1").u8(0, 0, 0, 0, 0)
    }

    private fun Body.options(full: Boolean) = apply {
        u8(2).geo(45.5, -9.25, full)
        if (full) u8(1).f64(1.0).u8(1).f64(2.0).u32(1).u8(1).str("pid").u8(1).str("n").u8(0) else u8(0, 0).u32(0).u8(0, 0, 0)
        geo(45.6, -9.35, false).u8(0, 0).u32(0).u8(0, 0, 0)
        u32(0).u32(Constellation.BICYCLING)
        if (full) u8(1).str("en").u8(0, 0, 0, 0, 0) else u8(0, 0, 0, 0, 0, 0)
        u32(1).u8(1)
        if (full) u8(1).f64(50.0) else u8(0)
        u64(1).u64(2).u8(1, 1).u32(3).u32(4)
        if (full) u8(1).u32(1).u8(1).u64(8) else u8(0)
        if (full) u8(1).str("s").u8(2).u32(1).u32(2) else u8(0, 0)
    }

    @Test
    fun `a route request, with its options kept as they came`() {
        for (full in listOf(true, false)) {
            val options = Body().options(full).bytes()
            for (place in listOf(null, true, false)) {
                val body = Body().head().apply { if (place == null) u8(0) else u8(1).place(place) }.u8(1).apply { out.write(options) }.bytes()
                val r = constellation.routeRequest(body + byteArrayOf(1, 2, 3))
                assertEquals(stamp, r.stamp)
                assertArrayEquals("full=$full place=$place", options, r.options)
                assertEquals(listOf(45.5 to -9.25, 45.6 to -9.35), r.waypoints.map { it.lat to it.lng })
                assertEquals(Constellation.BICYCLING, r.travelMode)
                // Cut anywhere, it is refused and not half read.
                for (n in 0 until body.size) assertThrows("$n", ProtocolFormatException::class.java) { constellation.routeRequest(body.copyOf(n)) }
            }
        }
        val cleared = constellation.routeRequest(Body().head().u8(0, 0).bytes())
        assertNull(cleared.options); assertEquals(0, cleared.waypoints.size); assertEquals(Constellation.WALKING, cleared.travelMode)
    }

    @Test
    fun `a count larger than the message is refused`() {
        assertThrows(ProtocolFormatException::class.java) { constellation.routeRequest(Body().head().u8(0, 1, 0x7f).bytes()) }
        assertThrows(ProtocolFormatException::class.java) { constellation.routeRequest(Body().head().u8(0, 1, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 1).bytes()) }
    }

    @Test
    fun `a start or a stop of the trip`() {
        fun read(tail: Body.() -> Unit) = constellation.navigationRequest(Body().head().apply(tail).bytes()).run { listOf(stamp, start, routeId) }
        assertEquals(listOf(stamp, false, null), read { u8(0) })
        assertEquals(listOf(stamp, true, null), read { u8(1, 0, 0) })
        assertEquals(listOf(stamp, true, "r1"), read { u8(1, 0, 1).str("r1") })
        assertEquals(listOf(stamp, true, "r1"), read { u8(1, 1); repeat(7) { f64(it.toDouble()) }; u32(1).u8(1).str("q").u8(1).str("r1") })
    }
}
