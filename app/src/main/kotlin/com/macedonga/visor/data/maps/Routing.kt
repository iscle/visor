package com.macedonga.visor.data.maps

import android.content.Context
import com.macedonga.visor.R
import com.macedonga.visor.data.http.fetchText
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.Maneuver.Direction
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

data class LatLng(val lat: Double, val lng: Double)

/**
 * One maneuver. [metres] and [seconds] are the leg that leads into it; [along] is where it starts, in metres, and
 * [index] the point of the line it starts at. [action] is [text] without the street.
 */
class Step(
    /** A [Direction] value: the Display's maneuver arrow. */
    val direction: Int,
    val street: String,
    val metres: Int,
    val seconds: Int,
    val along: Double,
    val text: String,
    val action: String,
    val index: Int,
)

/** A snapped point on the line: where it is, the index of its segment, and metres from the start. */
class Snap(val at: LatLng, val index: Int, val along: Double, val off: Double) {
    val offRoute: Boolean get() = off > OFF_ROUTE_M
}

/** A route from OSRM. [encoded] is the polyline as OSRM gives it (precision 5), passed on unchanged. */
class Route(
    val encoded: String,
    val line: List<LatLng>,
    val steps: List<Step>,
    val metres: Double,
    val seconds: Double
) {
    /** Metres from the start to each point of [line], scaled to the route total OSRM gives. */
    private val along = DoubleArray(line.size).also { a ->
        for (i in 1 until line.size) a[i] = a[i - 1] + line[i - 1].distanceTo(line[i])
        val total = a.lastOrNull() ?: 0.0
        if (total > 0) for (i in a.indices) a[i] *= metres / total
    }

    val secondsPerMetre: Double get() = if (metres > 0) seconds / metres else 0.0

    val km: Double get() = (metres / 100).roundToLong() / 10.0

    fun arrived(at: Double): Boolean = metres - at < ARRIVE_M

    /** The maneuver ahead of [at] metres along, else the last. */
    fun nextStep(at: Double): Int =
        steps.indexOfFirst { at < it.along + PASSED_M }.takeIf { it >= 0 } ?: steps.lastIndex

    /** The point of the line nearest [p], on a flat map around [p], which is exact enough at route scale. */
    fun snap(p: LatLng): Snap {
        val kx = cos(Math.toRadians(p.lat)) * METRES_PER_DEGREE
        var best = Snap(line[0], 0, 0.0, Double.MAX_VALUE)
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            val ax = (a.lng - p.lng) * kx
            val ay = (a.lat - p.lat) * METRES_PER_DEGREE
            val dx = (b.lng - p.lng) * kx - ax
            val dy = (b.lat - p.lat) * METRES_PER_DEGREE - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val off = hypot(ax + t * dx, ay + t * dy)
            if (off < best.off) {
                best = Snap(
                    LatLng(a.lat + t * (b.lat - a.lat), a.lng + t * (b.lng - a.lng)),
                    i,
                    along[i] + t * (along[i + 1] - along[i]),
                    off,
                )
            }
        }
        return best
    }
}

enum class Mode(val path: String, val profile: String) {
    WALK("foot", "foot"),
    BIKE("bike", "bike"),
    CAR("car", "driving"),
}

/** Routes from the OpenStreetMap community's public OSRM server. */
@Singleton
class OsrmRouter @Inject constructor(@ApplicationContext private val context: Context, private val http: HttpClient) {
    /** Throws when the network fails or the server finds no route. */
    suspend fun route(from: LatLng, to: LatLng, mode: Mode = Mode.WALK): Route = parse(
        http.fetchText(
            "https://routing.openstreetmap.de/routed-${mode.path}/route/v1/${mode.profile}/" +
                    "${from.lng},${from.lat};${to.lng},${to.lat}?steps=true&overview=full&geometries=polyline",
            TIMEOUT_MS,
            NOMINATIM_AGENT,
        ),
    )

    @Serializable
    private class Answer(
        @Serializable(LooseString::class) val code: String = "no route",
        val routes: List<Found> = emptyList()
    )

    @Serializable
    private class Found(
        val geometry: String,
        val distance: Double,
        val duration: Double,
        val legs: List<Leg>
    )

    @Serializable
    private class Leg(val steps: List<LegStep>)

    @Serializable
    private class LegStep(
        @Serializable(LooseString::class) val name: String = "",
        val distance: Double,
        val duration: Double,
        val maneuver: Maneuver
    )

    /** [location] is longitude, then latitude. */
    @Serializable
    private class Maneuver(
        @Serializable(LooseString::class) val type: String = "",
        @Serializable(LooseString::class) val modifier: String = "",
        val location: List<Double>? = null,
    )

    private fun parse(body: String): Route {
        val answer = VisorJson.decodeFromString<Answer>(body)
        if (answer.code != "Ok") throw IOException(answer.code)
        val r = answer.routes.firstOrNull() ?: throw IOException("no route")
        val line = decodePolyline(r.geometry)
        val out = ArrayList<Step>()
        var along = 0.0
        var legMetres = 0.0
        var legSeconds = 0.0
        var index = 0
        for (s in r.legs.first().steps) {
            val dir = direction(s.maneuver.type, s.maneuver.modifier)
            s.maneuver.location?.let { (lng, lat) ->
                index = nearest(line, LatLng(lat, lng), index, legMetres)
            }
            out += Step(
                dir,
                s.name,
                legMetres.roundToInt(),
                legSeconds.roundToInt(),
                along,
                words(dir, s.name),
                words(dir, ""),
                index
            )
            legMetres = s.distance
            legSeconds = s.duration
            along += legMetres
        }
        return Route(r.geometry, line, out, r.distance, r.duration)
    }

    // The point of [line] nearest [p], from [from] over about [metres] of line, so a route that comes back is not matched early.
    private fun nearest(line: List<LatLng>, p: LatLng, from: Int, metres: Double): Int {
        var best = from
        var bestOff = Double.MAX_VALUE
        var walked = 0.0
        for (j in from until line.size) {
            if (j > from) walked += line[j - 1].distanceTo(line[j])
            if (walked > metres * 1.1 + 50) break
            val off = line[j].distanceTo(p)
            if (off < bestOff) {
                bestOff = off
                best = j
            }
        }
        return best
    }

    private fun direction(type: String, modifier: String): Int {
        val side = when (modifier) {
            "sharp left" -> Direction.SHARP_LEFT_TURN_VALUE
            "left" -> Direction.LEFT_TURN_VALUE
            "slight left" -> Direction.SLIGHT_LEFT_TURN_VALUE
            "slight right" -> Direction.SLIGHT_RIGHT_TURN_VALUE
            "right" -> Direction.RIGHT_TURN_VALUE
            "sharp right" -> Direction.SHARP_RIGHT_TURN_VALUE
            "uturn" -> Direction.U_TURN_VALUE
            else -> Direction.CONTINUE_ON_VALUE
        }
        val leftish = modifier.contains("left")
        val rightish = modifier.contains("right")
        return when (type) {
            "depart" -> Direction.DEPART_VALUE
            "arrive" -> when {
                leftish -> Direction.ARRIVE_LEFT_VALUE
                rightish -> Direction.ARRIVE_RIGHT_VALUE
                else -> Direction.ARRIVE_VALUE
            }

            "fork", "end of road" -> when {
                leftish -> Direction.LEFT_FORK_VALUE
                rightish -> Direction.RIGHT_FORK_VALUE
                else -> if (type == "fork") Direction.MIDDLE_FORK_VALUE else side
            }

            "merge", "roundabout", "rotary", "roundabout turn", "exit roundabout", "exit rotary" -> Direction.MIDDLE_FORK_VALUE
            "on ramp", "off ramp" -> when {
                leftish -> Direction.LEFT_FORK_VALUE
                rightish -> Direction.RIGHT_FORK_VALUE
                else -> Direction.CONTINUE_ON_VALUE
            }

            else -> side
        }
    }

    private fun words(dir: Int, street: String): String {
        val (bare, named) = when (dir) {
            Direction.DEPART_VALUE -> R.string.nav_start to R.string.nav_start_on
            Direction.ARRIVE_VALUE -> return context.getString(R.string.nav_arrived)
            Direction.ARRIVE_LEFT_VALUE -> return context.getString(R.string.nav_arrived_left)
            Direction.ARRIVE_RIGHT_VALUE -> return context.getString(R.string.nav_arrived_right)
            Direction.SHARP_LEFT_TURN_VALUE -> R.string.nav_sharp_left to R.string.nav_sharp_left_onto
            Direction.LEFT_TURN_VALUE -> R.string.nav_left to R.string.nav_left_onto
            Direction.SLIGHT_LEFT_TURN_VALUE -> R.string.nav_slight_left to R.string.nav_slight_left_onto
            Direction.SLIGHT_RIGHT_TURN_VALUE -> R.string.nav_slight_right to R.string.nav_slight_right_onto
            Direction.RIGHT_TURN_VALUE -> R.string.nav_right to R.string.nav_right_onto
            Direction.SHARP_RIGHT_TURN_VALUE -> R.string.nav_sharp_right to R.string.nav_sharp_right_onto
            Direction.U_TURN_VALUE -> return context.getString(R.string.nav_u_turn)
            Direction.LEFT_FORK_VALUE -> R.string.nav_keep_left to R.string.nav_keep_left_onto
            Direction.RIGHT_FORK_VALUE -> R.string.nav_keep_right to R.string.nav_keep_right_onto
            Direction.MIDDLE_FORK_VALUE -> R.string.nav_junction to R.string.nav_junction_onto
            else -> R.string.nav_continue to R.string.nav_continue_on
        }
        return if (street.isBlank()) context.getString(bare) else context.getString(named, street)
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}

/** Google's encoded polyline, precision 5. */
private fun decodePolyline(s: String): List<LatLng> {
    val out = ArrayList<LatLng>()
    var i = 0
    var lat = 0
    var lng = 0
    fun value(): Int {
        var result = 0
        var shift = 0
        var b: Int
        do {
            b = s[i++].code - 63
            result = result or ((b and 0x1f) shl shift)
            shift += 5
        } while (b >= 0x20)
        return if ((result and 1) != 0) (result shr 1).inv() else result shr 1
    }
    while (i < s.length) {
        lat += value()
        lng += value()
        out += LatLng(lat / 1e5, lng / 1e5)
    }
    return out
}

/** Google's encoded polyline at [precision], 1e5 or 1e6. */
fun List<LatLng>.encodePolyline(precision: Double): String {
    val out = StringBuilder()
    var lastLat = 0L
    var lastLng = 0L
    fun put(delta: Long) {
        var v = if (delta < 0) (delta shl 1).inv() else delta shl 1
        while (v >= 0x20) {
            out.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
            v = v ushr 5
        }
        out.append((v.toInt() + 63).toChar())
    }
    for (p in this) {
        val lat = Math.round(p.lat * precision)
        val lng = Math.round(p.lng * precision)
        put(lat - lastLat)
        put(lng - lastLng)
        lastLat = lat
        lastLng = lng
    }
    return out.toString()
}

fun LatLng.distanceTo(b: LatLng): Double {
    val dLat = Math.toRadians(b.lat - this.lat)
    val dLng = Math.toRadians(b.lng - this.lng)
    val h =
        sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(this.lat)) * cos(Math.toRadians(b.lat)) * sin(
            dLng / 2
        ) * sin(dLng / 2)
    return 2 * EARTH_RADIUS_M * asin(sqrt(h))
}

// Nominatim's policy asks for a user agent that names the app.
internal val NOMINATIM_AGENT = mapOf("User-Agent" to "Visor (https://github.com/macedonga/visor)")

private const val OFF_ROUTE_M = 50.0
private const val PASSED_M = 15.0
private const val ARRIVE_M = 25.0
private const val EARTH_RADIUS_M = 6_371_000.0
internal const val METRES_PER_DEGREE = 111_320.0
