package com.macedonga.visor

import com.macedonga.visor.domain.model.media.Asset
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.Day
import com.macedonga.visor.domain.model.media.GalleryCopy
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.PhoneItem
import com.macedonga.visor.domain.usecase.GalleryTimeline
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** The gallery's timeline: phone copies matched to the glasses' captures, by import or by time. */
class GalleryTimelineTest {
    private val timeline = GalleryTimeline()
    private val t0 = 1_800_000_000_000L

    private fun photo(handle: String, at: Long) = Capture(handle, 0, listOf(Asset("$handle-t", 2, 10), Asset("$handle-s", 2, 1000)), at * 1_000_000)
    private fun live(handle: String, at: Long) = Capture(handle, 0, listOf(Asset("$handle-t", 2, 10), Asset("$handle-s", 2, 1000), Asset("$handle-v", 1, 500)), at * 1_000_000)
    private fun video(handle: String, at: Long) = Capture(handle, 3074, listOf(Asset("$handle-p", 2, 10), Asset("$handle-v", 1, 5000)), at * 1_000_000)
    private fun phone(uri: String, at: Long, video: Boolean = false, durationMs: Long = 0) =
        PhoneItem(uri, video, at, 1, 0, 0, durationMs, false, uri)

    private fun merge(
        phone: List<PhoneItem> = emptyList(),
        captures: List<Capture> = emptyList(),
        kept: Map<String, Kept> = emptyMap(),
        leaving: Set<String> = emptySet(),
        dismissed: Set<String> = emptySet(),
    ) = timeline.merge(phone, leaving, kept, dismissed, captures)

    @Test fun `a phone copy taken within three seconds of a capture is that capture`() {
        val m = merge(listOf(phone("p1", t0 + 2_000), phone("p2", t0 + 60_000)), listOf(photo("a", t0)))
        assertEquals(listOf("p2", "a"), m.items.map { it.key })
        assertEquals(GalleryCopy.OnPhone(phone("p1", t0 + 2_000), photo("a", t0)), m.items[1].copy)
        assertEquals(GalleryCopy.OnPhone(phone("p2", t0 + 60_000), null), m.items[0].copy)
    }

    @Test fun `a copy further than three seconds off is its own, and the capture shows as only on the glasses`() {
        val m = merge(listOf(phone("p1", t0 + 3_001)), listOf(photo("a", t0)))
        assertEquals(listOf("p1", "a"), m.items.map { it.key })
        assertEquals(GalleryCopy.OnGlasses(photo("a", t0)), m.items[1].copy)
        assertEquals(listOf(false, true), m.items.map { it.onGlassesOnly })
        assertEquals(listOf("p1", null), m.items.map { it.phone?.uri })
        assertEquals(listOf(null, "a"), m.items.map { it.capture?.handle })
    }

    @Test fun `photos match stills and videos match clips`() {
        val m = merge(listOf(phone("v1", t0 + 500, video = true, durationMs = 20_000)), listOf(photo("a", t0), video("b", t0 + 1_000)))
        assertEquals("b", m.items.single { it.phone != null }.capture?.handle)
        assertEquals(CaptureType.VIDEO, m.items.single { it.phone != null }.type)
    }

    @Test fun `an import is matched by what was kept, whatever the time`() {
        val kept = mapOf("a" to Kept("a", "p1", CaptureType.LIVE, t0))
        val m = merge(listOf(phone("p1", t0 + 600_000)), listOf(live("a", t0)), kept)
        assertEquals(listOf("a"), m.items.map { it.key })
        assertEquals(CaptureType.LIVE, m.items.single().type)
        assertEquals(GalleryCopy.OnPhone(phone("p1", t0 + 600_000), live("a", t0)), m.items.single().copy)
        assertEquals(kept["a"], m.items.single().kept)
    }

    @Test fun `a capture only on the glasses keeps what was kept of it`() {
        val kept = mapOf("a" to Kept("a", "gone", CaptureType.PHOTO, t0))
        val item = merge(captures = listOf(photo("a", t0)), kept = kept).items.single()
        assertEquals(GalleryCopy.OnGlasses(photo("a", t0)), item.copy)
        assertEquals(kept["a"], item.kept)
    }

    @Test fun `a live photo's clip saved alone goes`() {
        val m = merge(listOf(phone("clip", t0 + 100, video = true, durationMs = 2_500)), listOf(live("a", t0)))
        assertEquals(listOf("clip"), m.superseded)
        assertEquals(listOf("a"), m.items.map { it.key })
    }

    @Test fun `what is leaving the phone or was deleted from the glasses is not shown`() {
        val m = merge(listOf(phone("p1", t0)), listOf(photo("a", t0), photo("b", t0 + 60_000)), leaving = setOf("p1"), dismissed = setOf("b"))
        assertEquals(emptyList<String>(), m.items.map { it.key })
    }

    @Test fun `two copies of one capture show once`() {
        val m = merge(listOf(phone("p1", t0), phone("p2", t0 + 1_000)), listOf(photo("a", t0)))
        assertEquals(listOf("p2", "a"), m.items.map { it.key })
    }

    @Test fun `days group the timeline by the date taken`() {
        val m = merge(listOf(phone("p1", t0), phone("p2", t0 + 86_400_000), phone("p3", t0 + 1_000)))
        val date = { at: Long -> Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate() }
        assertEquals(
            listOf(date(t0 + 86_400_000) to listOf("p2"), date(t0) to listOf("p3", "p1")),
            Day.of(m.items).map { it.date to it.items.map { i -> i.key } },
        )
    }
}
