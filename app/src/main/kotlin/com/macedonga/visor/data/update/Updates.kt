package com.macedonga.visor.data.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.setup.Place
import com.macedonga.visor.domain.model.update.Release
import com.macedonga.visor.domain.model.update.newerThan
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Asks GitHub for the latest release twice a day while Visor runs, and tells once about each newer one. */
@Singleton
class Updates @Inject constructor(@ApplicationContext private val context: Context) : UpdateRepository {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _newer = MutableStateFlow(if (BuildConfig.TAGGED && _enabled.value) saved()?.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) } else null)
    override val newer: StateFlow<Release?> = _newer.asStateFlow()

    fun start() {
        if (loop != null || !BuildConfig.TAGGED) return
        loop = scope.launch {
            while (true) {
                if (_enabled.value && System.currentTimeMillis() - prefs.getLong(KEY_CHECKED, 0) > EVERY_MS) check()
                delay(TICK_MS)
            }
        }
    }

    override fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        if (on) scope.launch { check() } else _newer.value = null
    }

    private fun check() {
        if (!BuildConfig.TAGGED) return
        // Offline or rate limited: the next tick tries again.
        val latest = runCatching { latest() }.getOrNull() ?: return
        prefs.edit().putLong(KEY_CHECKED, System.currentTimeMillis())
            .putString(KEY_VERSION, latest.version).putString(KEY_URL, latest.url).apply()
        val newer = latest.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) }
        _newer.value = newer
        if (newer != null && prefs.getString(KEY_TOLD, null) != newer.version) {
            notifyRelease(newer)
            prefs.edit().putString(KEY_TOLD, newer.version).apply()
        }
    }

    private fun saved(): Release? {
        val version = prefs.getString(KEY_VERSION, null) ?: return null
        return Release(version, prefs.getString(KEY_URL, null) ?: return null)
    }

    @Serializable
    private class Latest(
        @SerialName("tag_name") @Serializable(LooseString::class) val tag: String? = null,
        @SerialName("html_url") @Serializable(LooseString::class) val page: String? = null,
        @Serializable(LooseList::class) val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private class Asset(
        @Serializable(LooseString::class) val name: String = "",
        @SerialName("browser_download_url") @Serializable(LooseString::class) val url: String = "",
    )

    private fun latest(): Release? {
        val http = URL(LATEST).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 10_000
            http.readTimeout = 10_000
            http.setRequestProperty("Accept", "application/vnd.github+json")
            http.setRequestProperty("User-Agent", "Visor")
            if (http.responseCode != 200) return null
            val latest = VisorJson.decodeFromString<Latest>(http.inputStream.use { it.readBytes().decodeToString() })
            val apk = latest.assets.firstOrNull { it.name.endsWith(".apk") }
            return Release(checkNotNull(latest.tag).removePrefix("v"), apk?.url ?: checkNotNull(latest.page))
        } finally {
            http.disconnect()
        }
    }

    private fun notifyRelease(release: Release) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW))
        val open = MainActivity.intent(context, Place.UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val download = PendingIntent.getActivity(context, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.update_ready, release.version))
            .setContentText(context.getString(R.string.update_ready_text))
            .setContentIntent(download)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val LATEST = "https://api.github.com/repos/macedonga/visor/releases/latest"
        const val CHANNEL = "updates"
        const val NOTIFICATION_ID = 8
        const val EVERY_MS = 12 * 60 * 60 * 1000L
        const val TICK_MS = 60 * 60 * 1000L
        const val KEY_ENABLED = "enabled"
        const val KEY_CHECKED = "checked"
        const val KEY_VERSION = "version"
        const val KEY_URL = "url"
        const val KEY_TOLD = "told"
    }
}
