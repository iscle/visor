package com.macedonga.visor.data.media

import com.macedonga.visor.domain.model.media.Capture
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The glasses' capture list as heard on svc18, newest first, and the pair it came from. */
@Singleton
class CaptureList @Inject constructor() {
    private val _all = MutableStateFlow<List<Capture>>(emptyList())
    val all: StateFlow<List<Capture>> = _all.asStateFlow()

    // The pair the list came from.
    private var listedFor: String? = null

    /** Empties the list when it came from another pair than [serial]: true when it did. */
    fun listFor(serial: String?): Boolean {
        if (serial == listedFor) return false
        listedFor = serial
        _all.value = emptyList()
        return true
    }

    /** Adds [capture], or replaces the one with its handle. */
    fun put(capture: Capture) = _all.update { list ->
        (list.filter { it.handle != capture.handle } + capture).sortedByDescending { it.timestampNs }
    }

    /** Takes [handle] out of the list; returns what it was, or null when it was not there. */
    fun remove(handle: String): Capture? {
        val capture = _all.value.firstOrNull { it.handle == handle } ?: return null
        _all.update { list -> list.filter { it.handle != handle } }
        return capture
    }

    /** The capture [assetId] is part of. */
    fun owning(assetId: String): Capture? = _all.value.firstOrNull { c -> c.assets.any { it.id == assetId } }

    fun markDelivered(handle: String, assetId: String) = _all.update { list ->
        list.map { c ->
            if (c.handle != handle) c
            else c.copy(assets = c.assets.map { if (it.id == assetId) it.asDelivered() else it })
        }
    }

    /** What [assetId] is, for airship's lines in the event log. */
    fun describe(assetId: String): String {
        val capture = owning(assetId) ?: return " (${assetId.take(8)}, not in the capture list)"
        val asset = capture.assets.first { it.id == assetId }
        val what = when (assetId) {
            capture.main?.id -> if (capture.isVideo) "video" else "photo"
            capture.motion?.id -> "live photo's clip"
            capture.preview?.id -> "preview"
            capture.imu?.id -> "motion log"
            capture.frames?.id -> "frame log"
            else -> "kind ${asset.kind}"
        }
        return " ($what of ${capture.handle.take(8)}, listed as ${asset.size.sizeWords()})"
    }
}
