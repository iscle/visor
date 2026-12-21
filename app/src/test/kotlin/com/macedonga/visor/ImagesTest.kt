package com.macedonga.visor

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.imageLoader
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.CaptureType
import com.macedonga.visor.domain.model.media.GalleryCopy
import com.macedonga.visor.domain.model.media.GalleryItem
import com.macedonga.visor.domain.model.media.PhoneItem
import com.macedonga.visor.presentation.gallery.Images
import com.macedonga.visor.presentation.gallery.cached
import com.macedonga.visor.presentation.gallery.forget
import com.macedonga.visor.presentation.gallery.load
import com.macedonga.visor.presentation.gallery.rememberPicture
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app's image loader: the system's thumbnails, pictures upright and no larger than asked, and what the cache keeps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class ImagesTest {
    @get:Rule val compose = createComposeRule()

    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }
    private val loader by lazy { Images(app).loader() }
    private lateinit var gallery: Gallery

    @Before fun gallery() {
        gallery = Robolectric.buildContentProvider(Gallery::class.java).create("shots").get()
        // A landscape picture that its Exif turns upright, and a square thumbnail.
        gallery.picture = jpeg("picture.jpg", 400, 200, Color.RED)
        ExifInterface(gallery.picture).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "6"); saveAttributes() }
        gallery.thumb = jpeg("thumb.jpg", 40, 40, Color.BLUE)
    }

    private fun jpeg(name: String, w: Int, h: Int, color: Int) = File(app.cacheDir, name).also { f ->
        f.outputStream().use { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    private fun item(video: Boolean = false, size: Long = 1000, id: Int = 1) = "content://shots/$id".let { uri ->
        GalleryItem(uri, if (video) CaptureType.VIDEO else CaptureType.PHOTO, 0, GalleryCopy.OnPhone(PhoneItem(uri, video, 0, size, 0, 0, 0, false, "a")), null)
    }

    private fun thumb(item: GalleryItem) = Images(app).thumb(item, emptyMap())!!
    private fun picture(item: GalleryItem, side: Int) = Images(app).picture(item, side)!!

    @Test fun `thumbnails of photos and videos and a video's picture are the system's`() = runBlocking {
        assertEquals(40, loader.load(thumb(item()))!!.width)
        assertEquals(40, loader.load(thumb(item(video = true, id = 2)))!!.width)
        assertEquals(40, loader.load(picture(item(video = true, id = 2), 900))!!.width)
        assertEquals(listOf(Point(320, 320), Point(320, 320), Point(900, 900)), gallery.thumbs)
        assertEquals(0, gallery.opened)
        // Smaller than asked, and still not fetched again.
        loader.load(picture(item(video = true, id = 2), 900))
        assertEquals(3, gallery.thumbs.size)
    }

    @Test fun `a picture is upright, within the asked side and never enlarged`() = runBlocking {
        assertEquals(50 to 100, loader.load(picture(item(), 100))!!.let { it.width to it.height })
        assertEquals(200 to 400, loader.load(picture(item(), 900))!!.let { it.width to it.height })
        val file = gallery.thumb
        assertEquals(20, loader.load(Images(app).preview(file, 20))!!.width)
        assertEquals(40, loader.load(Images(app).preview(file, 320))!!.width)
    }

    @Test fun `an edited photo and a rewritten preview are decoded again`() = runBlocking {
        loader.load(thumb(item()))
        loader.load(picture(item(), 100))
        assertNotNull(loader.cached(thumb(item())))
        assertNull(loader.cached(thumb(item(size = 1001))))
        assertNull(loader.cached(picture(item(size = 1001), 100)))
        assertNull(loader.cached(picture(item(), 101)))
        loader.load(Images(app).preview(gallery.thumb, 320))
        gallery.thumb.setLastModified(5_000)
        assertNull(loader.cached(Images(app).preview(gallery.thumb, 320)))
    }

    @Test fun `forgetting an item drops its thumbnails and every size of its picture, and no other's`() = runBlocking {
        val uri = Uri.parse(item().key)
        val gone = listOf(thumb(item()), picture(item(), 100), picture(item(), 200), Images(app).thumb(uri, 720))
        val kept = listOf(thumb(item(id = 12)), picture(item(id = 12), 100))
        for (request in gone + kept) loader.load(request)
        assertTrue((gone + kept).all { loader.cached(it) != null })
        loader.forget(item())
        assertTrue(gone.all { loader.cached(it) == null })
        assertTrue(kept.all { loader.cached(it) != null })
    }

    @Test fun `what is missing or broken is no picture`() = runBlocking {
        gallery.picture.writeText("not a picture")
        assertNull(loader.load(picture(item(), 100)))
        assertNull(Images(app).thumb(item().copy(copy = GalleryCopy.OnGlasses(Capture("h", 0, emptyList(), 0))), emptyMap()))
    }

    @Test fun `a cached thumbnail is there in the first frame, then the picture`() {
        runBlocking { app.imageLoader.load(thumb(item())) }
        val seen = ArrayList<Int?>()
        compose.setContent { seen += rememberPicture(item(), emptyMap(), 100).value?.height }
        compose.waitUntil(5_000) { seen.last() == 100 }
        assertEquals(listOf(40, 100), seen)
    }

    @Test fun `a cached thumbnail is drawn at once`() {
        runBlocking { loader.load(thumb(item())) }
        val states = ArrayList<AsyncImagePainter.State>()
        compose.mainClock.autoAdvance = false
        compose.setContent { AsyncImage(thumb(item()), null, loader, onState = { states += it }) }
        assertTrue(states.last() is AsyncImagePainter.State.Success)
    }

    @Test fun `a drawn thumbnail stays while the edited photo's is fetched`() {
        val states = ArrayList<AsyncImagePainter.State>()
        fun done() = states.lastOrNull() is AsyncImagePainter.State.Success
        var size by mutableStateOf(1000L)
        compose.setContent { AsyncImage(thumb(item(size = size)), null, loader, onState = { states += it }) }
        compose.waitUntil(5_000, ::done)
        compose.runOnIdle { states.clear(); size = 1001 }
        compose.waitForIdle()
        compose.waitUntil(5_000, ::done)
        assertEquals(2, gallery.thumbs.size)
        assertTrue(states.all { it.painter != null })
    }

    /** A gallery of one [picture], with the [thumb] the system would make, and what was asked of it. */
    class Gallery : ContentProvider() {
        lateinit var picture: File
        lateinit var thumb: File
        val thumbs = ArrayList<Point>()
        var opened = 0

        private fun open(file: File) = AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH)

        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?): AssetFileDescriptor {
            @Suppress("DEPRECATION")
            val size = opts?.getParcelable<Point>(ContentResolver.EXTRA_SIZE) ?: return openAssetFile(uri, "r")
            thumbs += size
            return open(thumb)
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor = open(picture).also { opened++ }

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
        override fun getType(uri: Uri) = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }
}
