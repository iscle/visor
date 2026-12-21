package com.macedonga.visor.data.gallery

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.data.media.PlaceLog
import com.macedonga.visor.domain.model.glasses.CAMERA_PHOTO_STARTED
import com.macedonga.visor.domain.model.glasses.CAMERA_VIDEO_STARTED
import com.macedonga.visor.domain.model.media.LocationFix
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Logs the phone's position each time the glasses start a capture. */
class PlaceNotes @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val media: DefaultMediaImportRepository,
) : SessionWatcher {
    private val log: PlaceLog get() = media.places

    override fun start(scope: CoroutineScope) {
    scope.launch {
        connection.state.map { it.deviceState?.camera }.distinctUntilChanged().collect { camera ->
            if (camera != CAMERA_PHOTO_STARTED && camera != CAMERA_VIDEO_STARTED) return@collect
            val at = System.currentTimeMillis()
            here(context)?.let { log.record(LocationFix(at, it.latitude, it.longitude, it.accuracy)) }
        }
    }
    }
}

/** The phone's position: the last known one if it is fresh, otherwise a new fix, within 20 seconds. */
@SuppressLint("MissingPermission")
private suspend fun here(context: Context): Location? {
    if (!context.allows(Manifest.permission.ACCESS_FINE_LOCATION) && !context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val provider = when {
        manager.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
        else -> LocationManager.NETWORK_PROVIDER
    }
    val last = runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
    if (last != null && System.currentTimeMillis() - last.time < FRESH_MS && last.accuracy < 100f) return last
    return withTimeoutOrNull(FIX_TIMEOUT_MS) {
        suspendCancellableCoroutine { done ->
            val cancel = CancellationSignal()
            done.invokeOnCancellation { cancel.cancel() }
            runCatching {
                manager.getCurrentLocation(
                    provider,
                    cancel,
                    context.mainExecutor
                ) { location -> if (done.isActive) done.resume(location) }
            }.onFailure { if (done.isActive) done.resume(null) }
        }
    } ?: last
}

private const val FRESH_MS = 60_000L
private const val FIX_TIMEOUT_MS = 20_000L
