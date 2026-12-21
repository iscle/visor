package com.macedonga.visor.data.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.location.service.LocationRequest
import com.macedonga.visor.data.proto.meta.location.service.LocationResult
import com.macedonga.visor.data.proto.meta.location.service.location
import com.macedonga.visor.data.proto.meta.location.service.locationResult
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** svc41102, locationservice: the phone's fixes (type 4) from the glasses' request (3) until stop (5), a close or the link's end. */
@Singleton
class LocationShare @Inject constructor(
    @ApplicationContext private val context: Context,
    private val requests: DefaultRequestLogRepository,
    private val glasses: Provider<DefaultGlassesRepository>,
    log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Location") { log.add("Location: failed: $it") }
    private val listening = ConcurrentHashMap<Int, Subscription>()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val channel = message.info.channelId
        if (message.info.flags.isClosed) {
            listening.remove(channel)?.stop()
            return
        }
        when (message.info.messageType) {
            MT_REQUEST -> {
                val display = (glasses.get().state.value.buildInfo?.build).isDisplayBuild()
                // The Display asks again on the same channel when only the accuracy changes; the new request replaces the old.
                if (!display && listening.containsKey(channel)) return
                val precise =
                    runCatching { LocationRequest.parseFrom(message.payload).locationAccuracy }.getOrDefault(
                        ACCURACY_BEST
                    ) == ACCURACY_BEST
                val next = Subscription(connection, channel, precise, display)
                listening.put(channel, next)?.stop()
                next.start()
            }

            MT_STOP -> listening.remove(channel)?.stop()
            MT_REGISTER_PROVIDER, MT_KEEPALIVE -> Unit
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        listening.remove(channelId)?.stop()
    }

    private inner class Subscription(
        private val mux: DataXConnection,
        private val channel: Int,
        private val precise: Boolean,
        private val display: Boolean,
    ) : LocationListener {
        private val reply = DataXConnection.mirror(channel)
        private val manager = context.getSystemService(LocationManager::class.java)
        private val logId = requests.start(
            "location://${if (precise) "precise" else "approximate"}",
            GlassesRequest.FROM_LOCATION
        )
        private var fixes = 0L
        private var linkWatch: Job? = null

        @Volatile
        private var finished = false

        @SuppressLint("MissingPermission")
        fun start() {
            // Channel ids repeat across links, so a subscription ends with the link it came on.
            linkWatch = scope.launch {
                mux.awaitGone()
                if (listening.remove(channel, this@Subscription)) stop()
            }
            val permission =
                if (precise) Manifest.permission.ACCESS_FINE_LOCATION else Manifest.permission.ACCESS_COARSE_LOCATION
            if (manager == null || !context.allows(permission)) {
                fail(STATUS_NO_PERMISSION, "no location permission")
                return
            }
            val provider = listOf(
                LocationManager.FUSED_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
                .firstOrNull { p ->
                    (p != LocationManager.GPS_PROVIDER || precise) && manager.allProviders.contains(
                        p
                    ) && manager.isProviderEnabled(p)
                }
            if (provider == null) {
                fail(STATUS_OTHER_ERROR, "no location provider enabled")
                return
            }
            try {
                manager.getLastKnownLocation(provider)?.let { onLocationChanged(it) }
                manager.requestLocationUpdates(
                    provider,
                    INTERVAL_MS,
                    0f,
                    this,
                    Looper.getMainLooper()
                )
            } catch (error: RuntimeException) {
                fail(STATUS_OTHER_ERROR, "location updates refused: ${error.message}")
            }
        }

        fun stop() {
            linkWatch?.cancel()
            manager?.removeUpdates(this)
            if (!finished) requests.finish(logId, "stopped after $fixes fixes", failed = false)
        }

        private fun fail(status: Int, why: String) {
            send(locationResult { this.statusValue = status })
            requests.finish(logId, why, failed = true)
            finished = true
        }

        override fun onLocationChanged(location: Location) {
            fixes++
            send(
                locationResult {
                    statusValue = STATUS_OK
                    locations += encode(location, display)
                },
            )
        }

        private fun send(result: LocationResult) {
            scope.launch {
                runSuspendCatching {
                    mux.send(
                        reply,
                        result.toByteArray(),
                        messageType = MT_RESULT
                    )
                }
            }
        }
    }

    private fun encode(l: Location, display: Boolean) = location {
        latitude = l.latitude
        longitude = l.longitude
        accuracy = l.accuracy
        timestampMs = l.time
        if (l.hasAltitude()) altitude = l.altitude
        if (l.hasVerticalAccuracy()) verticalAccuracyMeters = l.verticalAccuracyMeters
        // The Display takes an unknown bearing or speed as -1.
        fun motion(known: Boolean, value: Float): Float? =
            if (known) value else if (display) UNKNOWN else null
        motion(l.hasBearing(), l.bearing)?.let { bearingDegrees = it }
        motion(l.hasBearingAccuracy(), l.bearingAccuracyDegrees)?.let {
            bearingAccuracyDegrees = it
        }
        motion(l.hasSpeed(), l.speed)?.let { speedMetersPerSecond = it }
        motion(
            l.hasSpeedAccuracy(),
            l.speedAccuracyMetersPerSecond
        )?.let { speedAccuracyMetersPerSecond = it }
    }

    companion object {
        const val SVC = 41102
        private const val MT_REQUEST = 3
        private const val MT_RESULT = 4
        private const val MT_STOP = 5
        private const val MT_KEEPALIVE = 18
        private const val MT_REGISTER_PROVIDER = 26
        private const val UNKNOWN = -1f
        private const val ACCURACY_BEST = 0
        private const val STATUS_OK = 0
        private const val STATUS_NO_PERMISSION = 1

        // LocationResult ERROR_OTHER: no provider can answer.
        private const val STATUS_OTHER_ERROR = 2
        private const val INTERVAL_MS = 2_000L
    }
}
