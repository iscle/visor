package com.macedonga.visor.domain.repository.media

import com.macedonga.visor.domain.model.media.Kept
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Which capture each saved photo or video came from. */
interface GalleryIndexRepository {
    /** Captures the person deleted from the phone: their copy on the glasses is not offered again. */
    val dismissed: StateFlow<Set<String>>
    fun dismiss(handle: String)

    /** By capture handle. */
    val entries: StateFlow<Map<String, Kept>>
    fun originals(handle: String): File
}
