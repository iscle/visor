package com.macedonga.visor.presentation.settings

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.settings.PhoneApp
import com.macedonga.visor.domain.repository.settings.InstalledAppRepository
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the notify apps screen shows. */
data class NotifyAppsUiState(
    val muted: Set<String>,
    val seen: Map<String, Long>,
)

@HiltViewModel
class NotifyAppsViewModel @Inject constructor(
    private val installedApps: InstalledAppRepository<ImageBitmap>,
    private val apps: NotifyAppRepository,
) : ViewModel() {
    val state: StateFlow<NotifyAppsUiState> = uiState(apps.muted, apps.seen) {
        NotifyAppsUiState(apps.muted.value, apps.seen.value)
    }

    /** The apps to choose from. */
    suspend fun installed(): List<PhoneApp<ImageBitmap>> = installedApps.launchable(apps.seen.value.keys)

    fun setAll(pkgs: Collection<String>, on: Boolean) = apps.setAll(pkgs, on)

    fun set(pkg: String, on: Boolean) = apps.set(pkg, on)
}
