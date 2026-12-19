package com.macedonga.visor.domain.model.media

/** A photo or video Visor saved, as MediaStore has it. */
data class PhoneItem(
    val uri: String,
    val video: Boolean,
    val takenAt: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val favorite: Boolean,
    val name: String,
)
