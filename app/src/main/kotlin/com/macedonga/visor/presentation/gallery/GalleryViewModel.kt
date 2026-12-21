package com.macedonga.visor.presentation.gallery

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.Edit
import com.macedonga.visor.domain.model.media.GalleryItem
import com.macedonga.visor.domain.model.media.ImportFailure
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.model.media.SensorReading
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.domain.repository.media.PhoneLibraryRepository
import com.macedonga.visor.domain.repository.media.PhotoEditRepository
import com.macedonga.visor.domain.repository.media.SensorRepository
import com.macedonga.visor.domain.usecase.GalleryTimeline
import com.macedonga.visor.util.STOP_TIMEOUT_MS
import com.macedonga.visor.util.contentUri
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch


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
    private val timeline: GalleryTimeline,
    connection: GlassesRepository,
    /** The names of the places captures were taken at. */
    val places: PlaceNames,
) : ViewModel(), EditorDarkroom {

    private val merged = combine(
        library.listed.filterNotNull(), library.leaving, media.index.entries, media.index.dismissed, media.captures,
    ) { phone, leaving, kept, dismissed, captures -> timeline.merge(phone, leaving, kept, dismissed, captures) }
        .stateIn<GalleryTimeline.Merged?>(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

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
}

/** What the editor asks of the darkroom. */
interface EditorDarkroom {
    suspend fun readSensors(originals: File, shutterNs: Long): SensorReading?
    suspend fun source(kept: Kept, frameUs: Long?): Bitmap?
    suspend fun frameTimes(kept: Kept): List<Long>
    suspend fun strip(kept: Kept): List<Bitmap>
    suspend fun apply(kept: Kept, edit: Edit): Kept
}
