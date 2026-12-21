package com.macedonga.visor.data.media

import android.content.Context
import com.macedonga.visor.domain.model.media.LocationFix
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.SureDouble
import com.macedonga.visor.domain.util.VisorJson
import java.io.File
import kotlin.math.abs
import kotlinx.serialization.builtins.ListSerializer

/**
 * The phone's position, noted each time the glasses capture while connected (files/places.json). An import
 * looks a capture up here by its time, since by then the phone may be somewhere else.
 */
class PlaceLog(context: Context) {
    private val file = File(context.filesDir, "places.json")
    private var places: List<LocationFix> = read()

    @Synchronized
    fun record(place: LocationFix) {
        places = (places + place).takeLast(MAX)
        file.writeText(
            VisorJson.encodeToString(
                ROWS,
                places.map { listOf(it.at.toDouble(), it.lat, it.lng, it.accuracyM.toDouble()) })
        )
    }

    /** The note nearest [at], if one was taken within [WINDOW_MS] of it. */
    @Synchronized
    fun near(at: Long): LocationFix? =
        places.minByOrNull { abs(it.at - at) }?.takeIf { abs(it.at - at) <= WINDOW_MS }

    private fun read(): List<LocationFix> = runCatching {
        VisorJson.decodeFromString(ROWS, file.readText()).filter { it.size >= 4 }
            .map { (at, lat, lon, accuracy) -> LocationFix(at.toLong(), lat, lon, accuracy.toFloat()) }
    }.getOrDefault(emptyList())

    private companion object {
        /** A place is a list: when, latitude, longitude, accuracy. */
        val ROWS = LooseList(ListSerializer(SureDouble))
        const val MAX = 5000

        /** A video can run long after its start was noted. */
        const val WINDOW_MS = 15 * 60_000L
    }
}
