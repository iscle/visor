package com.macedonga.visor.domain.repository.media

import kotlinx.coroutines.flow.StateFlow

/** The albums captures are saved in. */
interface AlbumRepository {
    /** The album photos go in, and with [together] videos too. */
    val photos: StateFlow<String>

    /** The album videos go in while they have their own. */
    val videos: StateFlow<String>

    /** Photos and videos in one album. */
    val together: StateFlow<Boolean>

    /** How many changes are still moving files. */
    val moving: StateFlow<Int>
    fun setPhotos(album: String)
    fun setVideos(album: String)
    fun setTogether(on: Boolean)

    /** Where either lands: [video] picks the folder. */
    fun path(video: Boolean): String
}
