package com.macedonga.visor.data.gallery

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.domain.model.media.PhoneShot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The newest shots in the photos and videos albums, which Visor wrote and so reads back without a media permission. */
suspend fun Context.recentShots(albums: DefaultAlbumRepository, limit: Int = 80): List<PhoneShot> = withContext(Dispatchers.IO) {
    val photos = query(this@recentShots, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), albums.photosPattern(), video = false, limit)
    val videos = query(this@recentShots, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), albums.videosPattern(), video = true, limit)
    (photos + videos).sortedByDescending { it.takenAt }.take(limit)
}

private fun query(context: Context, collection: Uri, path: String, video: Boolean, limit: Int): List<PhoneShot> {
    val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED)
    val out = ArrayList<PhoneShot>()
    runCatching {
        context.contentResolver.query(
            collection, columns, DefaultAlbumRepository.MATCH, arrayOf(path),
            "${MediaStore.MediaColumns.DATE_TAKEN} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                val taken = c.getLong(1).takeIf { it > 0 } ?: (c.getLong(2) * 1000)
                out += PhoneShot(ContentUris.withAppendedId(collection, c.getLong(0)).toString(), video, taken)
            }
        }
    }
    return out
}
