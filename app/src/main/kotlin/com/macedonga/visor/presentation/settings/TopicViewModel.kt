package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.settings.SettingsMap
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.media.AlbumRepository
import com.macedonga.visor.domain.repository.media.ImportChoiceRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyChoiceRepository
import com.macedonga.visor.domain.repository.settings.SettingsRepository
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class TopicViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val notifyChoice: NotifyChoiceRepository,
    private val apps: NotifyAppRepository,
    private val toggles: ToggleRepository,
    private val lastSeen: LastSeenRepository,
    private val importChoice: ImportChoiceRepository,
    private val albums: AlbumRepository,
) : ViewModel() {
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

    fun setImportMode(mode: AutoImport) = importChoice.set(mode)

    fun setAlbumsTogether(on: Boolean) = albums.setTogether(on)

    fun setVideosAlbum(album: String) = albums.setVideos(album)

    fun setPhotosAlbum(album: String) = albums.setPhotos(album)
}
