package com.macedonga.visor.domain.usecase

import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.GalleryCopy
import com.macedonga.visor.domain.model.media.GalleryItem
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.PhoneItem
import javax.inject.Inject
import kotlin.math.abs

/** The gallery's one timeline, of the phone's copies and the glasses' captures matched to each other. */
class GalleryTimeline @Inject constructor() {
    /** The timeline, and clip-only copies of live photos to drop. */
    class Merged(val items: List<GalleryItem>, val superseded: List<String>)

    /** Phone copies matched to captures by index, else by time within [MATCH_MS]; then what is only on the glasses, less what was deleted. */
    fun merge(
        phone: List<PhoneItem>,
        leaving: Set<String>,
        kept: Map<String, Kept>,
        dismissed: Set<String>,
        captures: List<Capture>,
    ): Merged {
        val media = captures.filter { it.isMedia }
        val byHandle = media.associateBy { it.handle }
        val timed = media.filter { it.takenAtMillis != null }.sortedBy { it.takenAtMillis }
        val stills = timed.filter { it.type != CaptureType.VIDEO }
        val clips = timed.filter { it.type != CaptureType.PHOTO }
        val keptByUri = kept.values.associateBy { it.uri }
        val shown = HashSet<String>()
        val keys = HashSet<String>()
        val out = ArrayList<GalleryItem>(phone.size + media.size)
        val superseded = ArrayList<String>()
        for (p in phone) {
            val k = keptByUri[p.uri]
            val capture = if (k != null) byHandle[k.handle] else nearest(if (p.video) clips else stills, p.takenAt)
            val handle = k?.handle ?: capture?.handle
            // A live photo's clip saved alone is not a video: it goes.
            if (k == null && p.video && capture?.type == CaptureType.LIVE && p.durationMs in 1L..3_000L) {
                superseded += p.uri
                continue
            }
            handle?.let(shown::add)
            if (p.uri in leaving) continue
            val type = when {
                k != null -> k.type
                p.video -> CaptureType.VIDEO
                else -> CaptureType.PHOTO
            }
            val key = handle?.takeIf { keys.add(it) } ?: p.uri.also(keys::add)
            out += GalleryItem(key, type, p.takenAt, GalleryCopy.OnPhone(p, capture), k)
        }
        for (c in media) {
            if (c.handle in shown || c.handle in dismissed || !keys.add(c.handle)) continue
            out += GalleryItem(c.handle, c.type, c.takenAtMillis ?: 0, GalleryCopy.OnGlasses(c), kept[c.handle])
        }
        return Merged(out.sortedByDescending { it.takenAt }, superseded)
    }

    /** The capture taken nearest [at], within [MATCH_MS]. */
    private fun nearest(timed: List<Capture>, at: Long): Capture? {
        var i = timed.binarySearchBy(at) { it.takenAtMillis }
        if (i < 0) i = -i - 1
        return listOfNotNull(timed.getOrNull(i - 1), timed.getOrNull(i))
            .minByOrNull { abs(it.takenAtMillis!! - at) }
            ?.takeIf { abs(it.takenAtMillis!! - at) <= MATCH_MS }
    }

    private companion object {
        const val MATCH_MS = 3_000L
    }
}
