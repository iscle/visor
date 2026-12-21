package com.macedonga.visor.domain.model.media

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Where an item's copies are: on this phone, maybe still on the glasses too, or only on the glasses. */
sealed interface GalleryCopy {
    val capture: Capture?

    data class OnPhone(val phone: PhoneItem, override val capture: Capture? = null) : GalleryCopy
    data class OnGlasses(override val capture: Capture) : GalleryCopy
}

/** One photo, live photo or video in the timeline, wherever it is: on this phone, on the glasses, or both. */
data class GalleryItem(
    /** The capture's handle when it is known, else the phone copy's uri. */
    val key: String,
    val type: CaptureType,
    val takenAt: Long,
    val copy: GalleryCopy,
    val kept: Kept?,
) {
    /** The phone's copy; null when it is only on the glasses. */
    val phone: PhoneItem? get() = (copy as? GalleryCopy.OnPhone)?.phone

    /** The glasses' capture, when it is known. */
    val capture: Capture? get() = copy.capture

    val onGlassesOnly: Boolean get() = copy is GalleryCopy.OnGlasses
    val date: LocalDate get() = Instant.ofEpochMilli(takenAt).atZone(ZoneId.systemDefault()).toLocalDate()
    val favorite: Boolean get() = phone?.favorite == true

    /** Width over height: the phone copy's own, or the glasses' 3:4 portrait. */
    val aspect: Float
        get() = phone?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height } ?: 0.75f
}

/** The timeline's items taken on [date]. */
data class Day(val date: LocalDate, val items: List<GalleryItem>) {
    companion object {
        /** [items] by the day each was taken, in the order they came. */
        fun of(items: List<GalleryItem>): List<Day> = items.groupBy { it.date }.map { (date, list) -> Day(date, list) }
    }
}
