package com.macedonga.visor.presentation.gallery

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.Edit
import com.macedonga.visor.domain.model.media.ImportFailure
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.PhoneItem
import com.macedonga.visor.domain.model.media.SensorReading
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.domain.repository.media.PhoneLibraryRepository
import com.macedonga.visor.domain.repository.media.PhotoEditRepository
import com.macedonga.visor.domain.repository.media.SensorRepository
import com.macedonga.visor.util.STOP_TIMEOUT_MS
import com.macedonga.visor.util.contentUri
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One photo, live photo or video in the timeline, wherever it is: on this phone, on the glasses, or both. */
@Immutable
data class GalleryItem(
    /** The capture's handle when it is known, else the phone copy's uri. */
    val key: String,
    val type: CaptureType,
    val takenAt: Long,
    val phone: PhoneItem?,
    val capture: Capture?,
    val kept: Kept?,
) {
    val onGlassesOnly: Boolean get() = phone == null
    val date: LocalDate get() = Instant.ofEpochMilli(takenAt).atZone(ZoneId.systemDefault()).toLocalDate()
    val favorite: Boolean get() = phone?.favorite == true

    /** Width over height: the phone copy's own, or the glasses' 3:4 portrait. */
    val aspect: Float
        get() = phone?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height } ?: 0.75f
}

@Immutable
data class Day(val date: LocalDate, val items: List<GalleryItem>)

/** What the gallery screen shows. */
data class GalleryUiState(
    val items: List<GalleryItem>?,
    val previews: Map<String, File>,
    val inFlight: Set<String>,
    val problem: ImportFailure?,
    val overBluetooth: Boolean,
    val ready: Boolean,
    val deleted: Int,
    val progress: Map<String, Float?>,
    /** The person said later to showing where photos were taken. */
    val placesPutOff: Boolean,
)

@HiltViewModel
class GalleryViewModel @Inject constructor(
    private val media: MediaImportRepository,
    private val library: PhoneLibraryRepository,
    private val darkroom: PhotoEditRepository<Bitmap>,
    private val sensors: SensorRepository,
    connection: GlassesRepository,
    /** The names of the places captures were taken at. */
    val places: PlaceNames,
) : ViewModel(), EditorDarkroom {

    private val merged = combine(
        library.listed.filterNotNull(), library.leaving, media.index.entries, media.index.dismissed, media.captures,
    ) { phone, leaving, kept, dismissed, captures -> merge(phone, leaving, kept, dismissed, captures) }
        .stateIn<Merged?>(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** Null until the phone's library is first read. */
    private val items: StateFlow<List<GalleryItem>?> = merged.map { it?.items }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    init {
        // Clip-only copies of live photos go.
        viewModelScope.launch { merged.collect { m -> m?.superseded?.takeIf { it.isNotEmpty() }?.let(library::remove) } }
    }

    private val previews: StateFlow<Map<String, File>> = media.previews
    private val inFlight: StateFlow<Set<String>> = media.inFlight
    private val problem: StateFlow<ImportFailure?> = media.problem
    private val overBluetooth: StateFlow<Boolean> = media.overBluetooth
    private val ready: StateFlow<Boolean> = connection.state.map { it.link == LinkState.READY }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), connection.state.value.link == LinkState.READY)

    fun putPlacesOff() = library.putPlacesOff()

    fun import(items: Collection<GalleryItem>) = media.import(items.filter { it.onGlassesOnly }.mapNotNull { it.capture })

    fun delete(items: Collection<GalleryItem>) {
        val handles = items.mapNotNull { i -> i.phone?.let { it.uri to (i.kept?.handle ?: i.capture?.handle) } }.toMap()
        library.delete(handles.keys) { uri -> handles[uri]?.let(media.index::dismiss) }
    }

    private val undoable: StateFlow<Int> = library.undoable

    val state: StateFlow<GalleryUiState> = uiState(items, previews, inFlight, problem, overBluetooth, ready, undoable, media.progress, library.placesPutOff) {
        GalleryUiState(items.value, previews.value, inFlight.value, problem.value, overBluetooth.value, ready.value, undoable.value, progress = media.progress.value, placesPutOff = library.placesPutOff.value)
    }

    fun undoDelete() = library.undo()

    fun favorite(items: Collection<GalleryItem>, on: Boolean) = library.setFavorite(items.mapNotNull { it.phone?.uri }, on)

    fun reload() = library.reload()

    /** The folder of what [handle]'s capture was made from. */
    fun originals(handle: String): File = media.index.originals(handle)

    override suspend fun readSensors(originals: File, shutterNs: Long): SensorReading? = sensors.read(originals, shutterNs)

    override suspend fun source(kept: Kept, frameUs: Long?): Bitmap? = darkroom.source(kept, frameUs)

    override suspend fun frameTimes(kept: Kept): List<Long> = darkroom.frameTimes(kept)

    override suspend fun strip(kept: Kept): List<Bitmap> = darkroom.strip(kept)

    override suspend fun apply(kept: Kept, edit: Edit): Kept = darkroom.apply(kept, edit)

    /** The system's share sheet for what is on the phone among [items]. */
    fun shareIntent(items: Collection<GalleryItem>): Intent? {
        val phone = items.mapNotNull { it.phone }
        if (phone.isEmpty()) return null
        val type = when {
            phone.all { it.video } -> "video/*"
            phone.none { it.video } -> "image/*"
            else -> "*/*"
        }
        val send = if (phone.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, phone[0].contentUri)
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(phone.map { it.contentUri }))
        }
        send.type = type
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null)
    }

    /** The timeline, and clip-only copies of live photos to drop. */
    class Merged(val items: List<GalleryItem>, val superseded: List<String>)

    companion object {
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
                out += GalleryItem(key, type, p.takenAt, p, capture, k)
            }
            for (c in media) {
                if (c.handle in shown || c.handle in dismissed || !keys.add(c.handle)) continue
                out += GalleryItem(c.handle, c.type, c.takenAtMillis ?: 0, null, c, kept[c.handle])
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

        private const val MATCH_MS = 3_000L

        fun days(items: List<GalleryItem>): List<Day> =
            items.groupBy { it.date }.map { (date, list) -> Day(date, list) }
    }
}

/** What the editor asks of the darkroom. */
interface EditorDarkroom {
    suspend fun readSensors(originals: File, shutterNs: Long): SensorReading?
    suspend fun source(kept: Kept, frameUs: Long?): Bitmap?
    suspend fun frameTimes(kept: Kept): List<Long>
    suspend fun strip(kept: Kept): List<Bitmap>
    suspend fun apply(kept: Kept, edit: Edit): Kept
}
