package com.macedonga.visor.domain.model.media

/** A photo or video the app has already brought to this phone. */
data class PhoneShot(val uri: String, val video: Boolean, val takenAt: Long)

/** Newest-first shots cut into moments wherever more than [GAP_MS] passed between two, the newest [max]. */
fun List<PhoneShot>.moments(max: Int = 5): List<List<PhoneShot>> {
    val out = ArrayList<List<PhoneShot>>()
    var start = 0
    for (i in 1..size) {
        if (i == this.size || this[i - 1].takenAt - this[i].takenAt > GAP_MS) {
            out += this.subList(start, i)
            if (out.size == max) break
            start = i
        }
    }
    return out
}

private const val GAP_MS = 2 * 60 * 60 * 1000L
