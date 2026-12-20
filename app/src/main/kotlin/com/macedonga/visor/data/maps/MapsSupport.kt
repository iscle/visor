package com.macedonga.visor.data.maps

import android.content.Context
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.text.format.DateFormat
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.maps.SetMapsSettings
import com.macedonga.visor.data.proto.maps.mapsFeatures
import com.macedonga.visor.data.proto.maps.mapsSettings
import com.macedonga.visor.data.proto.maps.mapsSupportResponse
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable

/** svc11020, maps_support: every request gets an empty answer with result 0, so the Display never waits. */
@Singleton
class MapsSupport @Inject constructor() : Responder {
    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        val type = message.info.messageType
        // Requests are the even types 2..18, each answered on type + 1; 0 and 1 are notes.
        if (type !in 2..18 || type % 2 != 0) return
        // Route details (4 -> 5) have no decoded reply, so theirs is empty.
        val payload = if (type == REQUEST_ROUTE_DETAILS) ByteArray(0) else EMPTY_RESULT
        connection.send(DataXConnection.mirror(message.info.channelId), payload, messageType = type + 1)
    }

    companion object {
        const val SVC = 11020
        private val EMPTY_RESULT = mapsSupportResponse { result = 0 }.toByteArray()
        private const val REQUEST_ROUTE_DETAILS = 4
    }
}

/** svc87, the Display's maps settings: Visor keeps mute, map view and nav2; units and the clock follow the phone. */
@Singleton
class MapsStore @Inject constructor(@ApplicationContext private val context: Context, stores: Stores) : Responder {
    private val saved = stores.part(Shelf.SETTINGS, "maps_store", Choices())

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        val type = message.info.messageType
        when (type) {
            REQUEST -> {}
            SET -> keep(message.payload)
            else -> return
        }
        connection.send(DataXConnection.mirror(message.info.channelId), values(all = type == REQUEST), messageType = type)
    }

    private fun keep(payload: ByteArray) {
        val v = runCatching { SetMapsSettings.parseFrom(payload).settings }.getOrNull() ?: return
        saved.update { before ->
            Choices(
                muted = when (v.muted) {
                    MUTE_ON -> true
                    MUTE_OFF -> false
                    else -> before.muted
                },
                mapMode = v.mapMode.takeIf { it == PERSPECTIVE || it == NORTH_UP } ?: before.mapMode,
                nav2 = if (v.hasFeatures()) v.features.nav2 else before.nav2,
            )
        }
    }

    /** What the wearer set in the Display's Maps app. */
    @Serializable
    private class Choices(val muted: Boolean = false, val mapMode: Int = PERSPECTIVE, val nav2: Boolean = true)

    // Routing is always REAL: SIMULATED would replay a fake trip.
    private fun values(all: Boolean): ByteArray {
        val choices = saved.value
        val metric = LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.SI
        return mapsSettings {
            muted = if (choices.muted) MUTE_ON else MUTE_OFF
            units = if (metric) UNITS_METRIC else UNITS_IMPERIAL
            mapMode = choices.mapMode
            features = mapsFeatures { nav2 = choices.nav2 }
            if (all) {
                homeMapMode = PERSPECTIVE
                routingMode = ROUTING_REAL
                timeFormat = if (DateFormat.is24HourFormat(context)) CLOCK_24H else CLOCK_12H
                maneuverDisplay = ENABLED
            }
        }.toByteArray()
    }

    companion object {
        const val SVC = 87
        private const val REQUEST = 0
        private const val SET = 1
        private const val MUTE_ON = 1
        private const val MUTE_OFF = 2
        private const val UNITS_IMPERIAL = 1
        private const val UNITS_METRIC = 2
        private const val CLOCK_12H = 1
        private const val CLOCK_24H = 2
        private const val PERSPECTIVE = 1
        private const val NORTH_UP = 2
        private const val ROUTING_REAL = 1
        private const val ENABLED = 2
    }
}
