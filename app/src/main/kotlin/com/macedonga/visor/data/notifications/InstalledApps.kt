package com.macedonga.visor.data.notifications

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.settings.PhoneApp
import com.macedonga.visor.domain.repository.settings.InstalledAppRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

@Singleton
class InstalledApps @Inject constructor(@ApplicationContext private val context: Context, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) :
    InstalledAppRepository<ImageBitmap> {
    override suspend fun launchable(sent: Set<String>): List<PhoneApp<ImageBitmap>> =
        withContext(ioDispatcher) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val listed = pm.queryIntentActivities(intent, 0).map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }
            val others = (sent - listed.map { it.packageName }.toSet()).map { pkg ->
                runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()?.let { phoneApp(pm, it) }
                    ?: PhoneApp<ImageBitmap>(pkg, pkg, null)
            }
            (listed.map { phoneApp(pm, it) } + others)
                .filter { it.pkg != context.packageName }
                .sortedBy { it.name.lowercase() }
        }

    private fun phoneApp(pm: PackageManager, info: ApplicationInfo): PhoneApp<ImageBitmap> {
        val icon = runCatching {
            pm.getApplicationIcon(info).toBitmap(ICON_PX, ICON_PX).asImageBitmap()
        }.getOrNull()
        return PhoneApp(info.packageName, pm.getApplicationLabel(info).toString(), icon)
    }
}

private const val ICON_PX = 96
