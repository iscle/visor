package com.macedonga.visor.presentation.gallery

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import coil3.BitmapImage
import coil3.Image
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.useExistingImageAsPlaceholder
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.allowPartialImage
import coil3.size.Precision
import coil3.size.Scale
import com.macedonga.visor.util.contentUri
import java.io.File
import coil3.size.Size as CoilSize

/** The app's image loader, and what it is asked for: thumbnails and screen-sized pictures. */
object Images {
    /** The system's own thumbnail of a gallery item, video posters included, about [px] square. */
    data class Thumbnail(val uri: Uri, val px: Int)

    private val thumbnails = Fetcher.Factory<Thumbnail> { data, options, _ ->
        Fetcher {
            val bitmap = options.context.contentResolver.loadThumbnail(
                data.uri,
                Size(data.px, data.px),
                null
            )
            // Not "sampled", though it is small: there is no larger one to ask the system for.
            ImageFetchResult(bitmap.asImage(), isSampled = false, DataSource.DISK)
        }
    }

    /** Everything is a local file: nothing is cached on disk. Half a picture is no picture: it would stay in the cache. */
    fun loader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .components { add(thumbnails) }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(CACHE_BYTES).build() }
        .diskCache(null)
        .allowPartialImage(false)
        .build()

    /** The item's thumbnail: the phone copy's, else the glasses' preview, if it is here. */
    fun thumb(context: Context, item: GalleryItem, previews: Map<String, File>): ImageRequest? {
        val data = item.phone?.let { Thumbnail(it.contentUri, THUMB_PX) }
            ?: item.capture?.preview?.let { previews[it.id] } ?: return null
        return request(context, data, thumbKey(item)).size(CoilSize.ORIGINAL).build()
    }

    /** The phone copy decoded to fit within [maxSide] pixels on its long side, upright. */
    fun picture(context: Context, item: GalleryItem, maxSide: Int): ImageRequest? {
        val phone = item.phone ?: return null
        val data: Any = if (phone.video) Thumbnail(phone.contentUri, maxSide) else phone.contentUri
        return request(context, data, "p:${phone.uri}:${phone.size}:$maxSide").size(maxSide).build()
    }

    /** A gallery thumbnail by its uri, [px] square, video posters included. */
    fun thumb(context: Context, uri: Uri, px: Int): ImageRequest =
        request(context, Thumbnail(uri, px), "t:$uri:${px}px").size(px).build()

    /** A preview file scaled to fit within [px] on its long side. */
    fun preview(context: Context, file: File, px: Int): ImageRequest =
        request(context, file, "f:${file.path}:${file.lastModified()}:$px").size(px).build()

    /** Never enlarged; what is on screen stays until the new picture is decoded. */
    @OptIn(ExperimentalCoilApi::class)
    fun request(context: Context, data: Any, key: String): ImageRequest.Builder =
        ImageRequest.Builder(context)
            .data(data)
            .memoryCacheKey(key)
            .scale(Scale.FIT)
            .precision(Precision.INEXACT)
            .useExistingImageAsPlaceholder(true)

    /** Drops the item's thumbnails and every size of its picture. */
    fun forget(loader: ImageLoader, item: GalleryItem) {
        val uri = item.phone?.uri ?: return
        val cache = loader.memoryCache ?: return
        for (key in cache.keys) if (key.key.startsWith("t:$uri:") || key.key.startsWith("p:$uri:")) cache.remove(
            key
        )
    }

    /** A phone copy's keys carry its size, so an edited photo is decoded again. */
    private fun thumbKey(item: GalleryItem) =
        "t:" + (item.phone?.let { "${it.uri}:${it.size}" } ?: item.key)

    private const val CACHE_BYTES = 96L * 1024 * 1024
    const val THUMB_PX = 320
}

/** The picture of [request] if it is in memory. */
fun ImageLoader.cached(request: ImageRequest): Bitmap? =
    request.memoryCacheKey?.let { memoryCache?.get(MemoryCache.Key(it)) }?.image?.bitmap()

/** The picture of [request], or null when there is none. */
suspend fun ImageLoader.load(request: ImageRequest): Bitmap? = execute(request).image?.bitmap()

private fun Image.bitmap() = (this as? BitmapImage)?.bitmap

/**
 * For a picture whose pixels are needed too (its light, its colour): the sharpest of [requests], roughest first, that is
 * in memory, then the last one once it is decoded. A picture that is only drawn is an AsyncImage.
 */
@Composable
fun rememberBitmap(vararg requests: ImageRequest?): State<Bitmap?> {
    val loader = LocalContext.current.imageLoader
    val wanted = requests.filterNotNull()
    return produceState(
        wanted.asReversed().firstNotNullOfOrNull(loader::cached),
        wanted.map { it.memoryCacheKey }) {
        for (request in wanted) if (value == null || request === wanted.last()) loader.load(request)
            ?.let { value = it }
    }
}

@Composable
fun rememberThumb(item: GalleryItem?, previews: Map<String, File>): State<Bitmap?> {
    val context = LocalContext.current
    return rememberBitmap(item?.let { Images.thumb(context, it, previews) })
}

/** The thumbnail at once, then the picture at [maxSide] when it is decoded. */
@Composable
fun rememberPicture(item: GalleryItem?, previews: Map<String, File>, maxSide: Int): State<Bitmap?> {
    val context = LocalContext.current
    return rememberBitmap(
        item?.let { Images.thumb(context, it, previews) },
        item?.let { Images.picture(context, it, maxSide) })
}
