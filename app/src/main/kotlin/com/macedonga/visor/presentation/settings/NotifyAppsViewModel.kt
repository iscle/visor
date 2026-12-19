package com.macedonga.visor.presentation.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.repository.settings.NotifyAppRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** A phone app that can reach the glasses, with its name and icon. */
class PhoneApp(val pkg: String, val name: String, val icon: ImageBitmap?)

/** What the notify apps screen shows. */
data class NotifyAppsUiState(
    val muted: Set<String>,
    val seen: Map<String, Long>,
)

@HiltViewModel
class NotifyAppsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apps: NotifyAppRepository,
) : ViewModel() {
    val state: StateFlow<NotifyAppsUiState> = uiState(apps.muted, apps.seen) {
        NotifyAppsUiState(apps.muted.value, apps.seen.value)
    }

    /** The apps to choose from. */
    suspend fun installed(): List<PhoneApp> = withContext(Dispatchers.IO) { launchable(context, apps.seen.value.keys) }

    fun setAll(pkgs: Collection<String>, on: Boolean) = apps.setAll(pkgs, on)

    fun set(pkg: String, on: Boolean) = apps.set(pkg, on)
}

/** Every app with a launcher entry and every other app that has [sent] something, by name, but Visor itself. */
private fun launchable(context: Context, sent: Set<String>): List<PhoneApp> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val listed = pm.queryIntentActivities(intent, 0).map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }
    val others = (sent - listed.map { it.packageName }.toSet()).map { pkg ->
        runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()?.let { phoneApp(pm, it) } ?: PhoneApp(pkg, pkg, null)
    }
    return (listed.map { phoneApp(pm, it) } + others)
        .filter { it.pkg != context.packageName }
        .sortedBy { it.name.lowercase() }
}

private fun phoneApp(pm: PackageManager, info: ApplicationInfo): PhoneApp {
    val icon = runCatching { pm.getApplicationIcon(info).toBitmap(ICON_PX, ICON_PX).asImageBitmap() }.getOrNull()
    return PhoneApp(info.packageName, pm.getApplicationLabel(info).toString(), icon)
}

private const val ICON_PX = 96
