package com.macedonga.visor.data.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.R
import com.macedonga.visor.data.http.send
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.setup.Place
import com.macedonga.visor.domain.model.update.Release
import com.macedonga.visor.domain.model.update.newerThan
import com.macedonga.visor.domain.repository.update.UpdateRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Asks GitHub for the latest release twice a day while Visor runs, and tells once about each newer one. */
@Singleton
class Updates @Inject constructor(
    @ApplicationContext private val context: Context,
    private val components: AppComponents,
    stores: Stores,
    private val http: HttpClient,
    scopes: CoroutineScopes
) : UpdateRepository {
    private val saved = stores.part(Shelf.SETTINGS, "updates", Checked())
    private val scope = scopes.io("Updates")
    private var loop: Job? = null

    override val enabled: StateFlow<Boolean> = saved.field { it.enabled }

    private val _newer =
        MutableStateFlow(if (BuildConfig.TAGGED && enabled.value) saved.value.latest?.takeIf {
            newerThan(
                it.version,
                BuildConfig.VERSION_NAME
            )
        } else null)
    override val newer: StateFlow<Release?> = _newer.asStateFlow()

    fun start() {
        if (loop != null || !BuildConfig.TAGGED) return
        loop = scope.launch {
            while (true) {
                if (enabled.value && System.currentTimeMillis() - saved.value.at > EVERY_MS) check()
                delay(TICK_MS)
            }
        }
    }

    override fun setEnabled(on: Boolean) {
        saved.update { it.copy(enabled = on) }
        if (on) scope.launch { check() } else _newer.value = null
    }

    // One check at a time; a second asked meanwhile waits for it without holding a thread.
    private val checking = Mutex()

    private suspend fun check() = checking.withLock {
        if (!BuildConfig.TAGGED) return@withLock
        // Offline or rate limited: the next tick tries again.
        val latest = runSuspendCatching { latest() }.getOrNull() ?: return@withLock
        saved.update { it.copy(at = System.currentTimeMillis(), latest = latest) }
        val newer = latest.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) }
        _newer.value = newer
        // Turned off while GitHub was answering.
        if (!enabled.value) {
            _newer.value = null
            return@withLock
        }
        if (newer != null && saved.value.told != newer.version) {
            saved.update { it.copy(told = newer.version) }
            // The settings page shows the release all the same.
            runCatching { notifyRelease(newer) }
        }
    }

    /** [latest] as it was [at] the last check, and [told], the version already notified about. */
    @Serializable
    private data class Checked(
        val enabled: Boolean = true,
        val at: Long = 0,
        val latest: Release? = null,
        val told: String? = null
    )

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

    private suspend fun latest(): Release? {
        val answer = http.send(LATEST, 10_000, 10_000, mapOf("Accept" to "application/vnd.github+json", "User-Agent" to "Visor"))
        if (answer.status.value != 200) return null
        val latest = VisorJson.decodeFromString<Latest>(answer.text())
        val apk = latest.assets.firstOrNull { it.name.endsWith(".apk") }
        return Release(
            checkNotNull(latest.tag).removePrefix("v"),
            apk?.url ?: checkNotNull(latest.page)
        )
    }

    private fun notifyRelease(release: Release) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.update_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val open = components.screen(Place.UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val download = PendingIntent.getActivity(
            context,
            2,
            open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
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
    }
}
