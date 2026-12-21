package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.media.AlbumRepository
import com.macedonga.visor.domain.repository.media.ImportChoiceRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class TopicViewModel @Inject constructor(
    private val settings: GlassesSettingsRepository,
    private val notifyChoice: NotifyChoiceRepository,
    private val apps: NotifyAppRepository,
    private val toggles: ToggleRepository,
    private val lastSeen: LastSeenRepository,
    private val importChoice: ImportChoiceRepository,
    private val albums: AlbumRepository,
) : ViewModel(), PhotosActions {
    val notificationsOn: StateFlow<Boolean> = notifyChoice.enabled
    val mutedApps: StateFlow<Set<String>> = apps.muted
    val importMode: StateFlow<AutoImport> = importChoice.mode
    val photosAlbum: StateFlow<String> = albums.photos
    val videosAlbum: StateFlow<String> = albums.videos
    val albumsMoving: StateFlow<Int> = albums.moving
    val albumsTogether: StateFlow<Boolean> = albums.together

    val product: StateFlow<Int?> = selectedProduct(settings, lastSeen)
    val map: SettingsMap get() = settings.map

    fun toggle(id: String) = toggles.byId(id)

    override fun setImportMode(mode: AutoImport) = importChoice.set(mode)

    override fun setAlbumsTogether(on: Boolean) = albums.setTogether(on)

    override fun setVideosAlbum(album: String) = albums.setVideos(album)

    override fun setPhotosAlbum(album: String) = albums.setPhotos(album)
}

/** What the Photos topic's own part can change. */
interface PhotosActions {
    fun setImportMode(mode: AutoImport)
    fun setAlbumsTogether(on: Boolean)
    fun setVideosAlbum(album: String)
    fun setPhotosAlbum(album: String)
}

/** What the Photos topic's own part shows. */
data class PhotosUi(val mode: AutoImport, val photosAlbum: String, val videosAlbum: String, val moving: Int, val together: Boolean)
