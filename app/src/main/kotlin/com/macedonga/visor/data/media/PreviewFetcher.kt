package com.macedonga.visor.data.media

import android.content.Context
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.domain.model.media.Capture
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The captures' preview JPEGs: asked for over Bluetooth, kept in files/previews by asset id. */
@Singleton
class PreviewFetcher @Inject constructor(
    @ApplicationContext context: Context,
    private val connection: DefaultGlassesRepository,
    private val notes: MediaNotes,
) {
    private val dir = File(context.filesDir, "previews")

    private val _files = MutableStateFlow(dir.listFiles().orEmpty().associateBy { it.nameWithoutExtension })

    /** Preview JPEGs on this phone, by asset id. */
    val files: StateFlow<Map<String, File>> = _files.asStateFlow()

    // Previews asked for on this Bluetooth session, so a second listing does not ask again.
    private val asked = Collections.synchronizedSet(HashSet<String>())

    /** A new Bluetooth session: each preview may be asked for once more. */
    fun newSession() = asked.clear()

    /** Ask over Bluetooth for every preview of [captures] this phone does not have yet. */
    fun fetch(captures: List<Capture>) {
        val missing = captures.mapNotNull { c -> c.preview?.let { c.handle to it.id } }
            .filter { (_, id) -> id !in _files.value && asked.add(id) }
        if (missing.isEmpty()) return
        connection.submit { link -> for ((handle, id) in missing) link.requestAsset(handle, id) }
        notes.say("Asked the glasses for ${missing.size} previews")
    }

    fun keep(received: Received) {
        dir.mkdirs()
        val file = File(dir, received.offer.uuid + ".jpg")
        received.file.copyTo(file, overwrite = true)
        _files.update { it + (received.offer.uuid to file) }
    }

    /** The capture [assetId] belongs to is gone from the glasses: so is its preview from the phone. */
    fun forget(assetId: String) {
        _files.value[assetId]?.delete()
        _files.update { it - assetId }
    }
}
