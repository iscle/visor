package com.macedonga.visor.data.media

import android.content.Context
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.Edit
import com.macedonga.visor.domain.model.media.Kept
import com.macedonga.visor.domain.repository.media.GalleryIndexRepository
import com.macedonga.visor.domain.util.DoubleField
import com.macedonga.visor.domain.util.LongField
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.SureDouble
import com.macedonga.visor.domain.util.SureLong
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import java.io.File

/** Every [Kept], in files/gallery.json, and each one's originals (HEIC, sensor logs) under files/captures. */
class GalleryIndex(context: Context) : GalleryIndexRepository {
    private val file = File(context.filesDir, "gallery.json")
    private val root = File(context.filesDir, "captures")

    private val _entries = MutableStateFlow(read())

    private val dismissedFile = File(context.filesDir, "dismissed.json")
    private val _dismissed = MutableStateFlow(readDismissed())

    override val dismissed: StateFlow<Set<String>> = _dismissed.asStateFlow()

    @Synchronized
    override fun dismiss(handle: String) {
        _dismissed.update { it + handle }
        dismissedFile.replaceWith(VisorJson.encodeToString(DISMISSED, _dismissed.value.toList()))
    }

    private fun readDismissed(): Set<String> =
        runCatching {
            VisorJson.decodeFromString(DISMISSED, dismissedFile.readText()).toSet()
        }.getOrDefault(emptySet())

    override val entries: StateFlow<Map<String, Kept>> = _entries.asStateFlow()

    override fun originals(handle: String): File = File(root, handle)

    fun put(kept: Kept) = write { it + (kept.handle to kept) }

    @Synchronized
    private fun write(change: (Map<String, Kept>) -> Map<String, Kept>) {
        _entries.update(change)
        file.replaceWith(VisorJson.encodeToString(KEPT, _entries.value.values.map(::KeptJson)))
    }

    private fun read(): Map<String, Kept> = runCatching {
        VisorJson.decodeFromString(KEPT, file.readText())
            .mapNotNull { runCatching { it.kept() }.getOrNull() }.associateBy { it.handle }
    }.getOrDefault(emptyMap())
}

private val KEPT = LooseList(KeptJson.serializer())
private val DISMISSED = LooseList(String.serializer())

/** Writes [text] beside this file, then renames it over, so a crash never leaves half a file. */
private fun File.replaceWith(text: String) {
    val tmp = File("$path.tmp")
    tmp.writeText(text)
    tmp.renameTo(this)
}

@Serializable
private class KeptJson(
    val handle: String,
    val uri: String,
    val type: CaptureType,
    @Serializable(SureLong::class) val takenAt: Long,
    val clipBytes: LongField = null,
    val keyFrameUs: LongField = null,
    val shutterNs: LongField = null,
    @Serializable(SureDouble::class) val lat: Double? = null,
    @Serializable(SureDouble::class) val lon: Double? = null,
    val edit: EditJson? = null,
) {
    constructor(k: Kept) : this(
        k.handle,
        k.uri,
        k.type,
        k.takenAt,
        k.clipBytes,
        k.keyFrameUs,
        k.shutterNs,
        k.lat,
        k.lon,
        if (k.edit.isOriginal) null else EditJson(k.edit)
    )

    fun kept() = Kept(
        handle,
        uri,
        type,
        takenAt,
        clipBytes ?: 0,
        keyFrameUs ?: -1,
        shutterNs ?: 0,
        lat,
        lon,
        edit?.edit() ?: Edit()
    )
}

@Serializable
private class EditJson(
    @Serializable(SureLong::class) val frameUs: Long? = null,
    val angle: DoubleField = null,
    val crop: List<@Serializable(SureDouble::class) Double>,
) {
    constructor(e: Edit) : this(e.frameUs, e.angle.toDouble(), e.crop.map { it.toDouble() })

    fun edit() = Edit(
        frameUs,
        angle?.toFloat()?.takeIf { it.isFinite() } ?: 0f,
        List(4) { crop[it].toFloat() })
}
