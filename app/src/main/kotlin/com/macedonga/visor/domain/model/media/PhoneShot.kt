package com.macedonga.visor.domain.model.media

import android.net.Uri

/** A photo or video the app has already brought to this phone. */
data class PhoneShot(val uri: Uri, val video: Boolean, val takenAt: Long)

/** Newest-first shots cut into moments wherever more than [GAP_MS] passed between two, the newest [max]. */
fun moments(shots: List<PhoneShot>, max: Int = 5): List<List<PhoneShot>> {
    val out = ArrayList<List<PhoneShot>>()
    var start = 0
    for (i in 1..shots.size) {
        if (i == shots.size || shots[i - 1].takenAt - shots[i].takenAt > GAP_MS) {
            out += shots.subList(start, i)
            if (out.size == max) break
            start = i
        }
    }
    return out
}

private const val GAP_MS = 2 * 60 * 60 * 1000L
